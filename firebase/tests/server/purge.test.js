// purgeUser (design §7.3, §8.3): account deletion, "Delete backup", duplicate and late deliveries, racing writes.
import assert from 'node:assert/strict';
import { after, before, beforeEach, describe, it } from 'node:test';
import { assertFails } from '@firebase/rules-unit-testing';
import { doc, runTransaction, serverTimestamp, setDoc, writeBatch } from 'firebase/firestore';
import { ref, uploadBytes } from 'firebase/storage';
import { rerunPurges } from '../../functions/src/maintenance.js';
import { purgeUser } from '../../functions/src/purge.js';
import { client, clientStorage, hex32, md5, newBlob, record, rulesEnv } from '../helpers.js';
import { clearAll, data, docExists, exists, hex, objectsUnder, putObject, seedTree, serverContext } from './admin-env.js';

const { ctx } = serverContext();
const ALICE = 'alice0000000000000000000001';
const BOB = 'bob00000000000000000000000002';
const HOUR = 60 * 60 * 1000;

let env;
before(async () => { env = await rulesEnv(); });
after(async () => { await env.cleanup(); });
beforeEach(async () => {
  await clearAll(ctx);
  await ctx.db.doc('config/heycam').set({ syncEnabled: true, minVersionCode: 1, serverEpoch: 1 });
});

async function tree(uid, options = {}) {
  return seedTree(ctx, uid, {
    seq: 3,
    blobs: [{ size: 100 }, { size: 200 }],
    records: [{ seq: 1 }, { seq: 2, del: true }],
    devices: [{}, {}],
    ...options,
  });
}

async function request(uid) {
  const ref = ctx.db.doc(`heycam_users/${uid}/meta/purge`);
  await ref.set({ requestedAt: ctx.FieldValue.serverTimestamp() });
  return (await ref.get()).get('requestedAt');
}

describe('account purge (onAuthUserDeleted)', () => {
  it('deletes the user tree, every object under the uid and the entitlement, and records a re-run', async () => {
    const a = await tree(ALICE);
    await putObject(ctx, `heycam/u/${ALICE}/${hex()}/b/${crypto.randomUUID()}`);   // an older backup's leftover
    await ctx.db.doc(`entitlements/${ALICE}`).set({ plan: 'pro', quotaBytes: 5, maxDevices: 10, until: null, source: 'promo' });
    const b = await tree(BOB);

    const result = await purgeUser(ctx, ALICE, { account: true });
    assert.deepEqual(result, { backupId: a.backupId });
    assert.equal(await docExists(ctx, `heycam_users/${ALICE}`), false);
    for (const sub of ['meta', 'keys', 'devices', 'records', 'blobs']) {
      assert.equal((await ctx.db.collection(`heycam_users/${ALICE}/${sub}`).get()).size, 0, sub);
    }
    assert.deepEqual(await objectsUnder(ctx, `heycam/u/${ALICE}/`), []);
    assert.equal(await docExists(ctx, `entitlements/${ALICE}`), false);
    const rerun = await data(ctx, `purges/${ALICE}-all`);
    assert.equal(rerun.uid, ALICE);
    assert.equal(rerun.account, true);
    assert.equal(rerun.backupId, a.backupId);
    // Bob is untouched.
    assert.equal(await docExists(ctx, `heycam_users/${BOB}`), true);
    assert.equal((await objectsUnder(ctx, `heycam/u/${BOB}/`)).length, b.bids.length);
  });

  it('also cleans subcollections and objects when the user doc itself is missing', async () => {
    const a = await tree(ALICE);
    await ctx.db.doc(`heycam_users/${ALICE}`).delete();
    const result = await purgeUser(ctx, ALICE, { account: true });
    assert.deepEqual(result, { backupId: null });
    assert.equal((await ctx.db.collection(`heycam_users/${ALICE}/records`).get()).size, 0);
    assert.equal((await ctx.db.collection(`heycam_users/${ALICE}/blobs`).get()).size, 0);
    assert.deepEqual(await objectsUnder(ctx, `heycam/u/${ALICE}/${a.backupId}/`), []);
    assert.equal((await data(ctx, `purges/${ALICE}-all`)).backupId, null);
  });

  it('is safe to run twice (a retried delivery)', async () => {
    await tree(ALICE);
    await purgeUser(ctx, ALICE, { account: true });
    assert.deepEqual(await purgeUser(ctx, ALICE, { account: true }), { backupId: null });
  });

  it('refuses a uid that could widen a Storage prefix', async () => {
    await assert.rejects(purgeUser(ctx, 'a/b', { account: true }), /not a uid/);
    await assert.rejects(purgeUser(ctx, '', { account: true }), /not a uid/);
  });
});

describe('backup purge (onBackupPurgeRequested)', () => {
  it('deletes exactly the requested backup and keeps the account\'s entitlement', async () => {
    const a = await tree(ALICE);
    const other = `heycam/u/${ALICE}/${hex()}/b/${crypto.randomUUID()}`;
    await putObject(ctx, other);
    await ctx.db.doc(`entitlements/${ALICE}`).set({ plan: 'free', quotaBytes: 5, maxDevices: 10, until: null, source: 'promo' });
    const requestedAt = await request(ALICE);

    assert.deepEqual(await purgeUser(ctx, ALICE, { account: false, requestedAt }), { backupId: a.backupId });
    assert.equal(await docExists(ctx, `heycam_users/${ALICE}`), false);
    assert.equal(await docExists(ctx, `heycam_users/${ALICE}/meta/purge`), false);   // the phone waits for this
    assert.deepEqual(await objectsUnder(ctx, `heycam/u/${ALICE}/${a.backupId}/`), []);
    assert.equal(await exists(ctx, other), true);           // not this backup's: the orphan sweep's job
    assert.equal(await docExists(ctx, `entitlements/${ALICE}`), true);
    const rerun = await data(ctx, `purges/${ALICE}-${a.backupId}`);
    assert.equal(rerun.account, false);
    assert.equal(rerun.backupId, a.backupId);
  });

  it('does nothing for a duplicate delivery after the purge', async () => {
    await tree(ALICE);
    const requestedAt = await request(ALICE);
    await purgeUser(ctx, ALICE, { account: false, requestedAt });
    assert.equal(await purgeUser(ctx, ALICE, { account: false, requestedAt }), null);
  });

  it('does nothing for a late duplicate after a new backup and a new request exist', async () => {
    await tree(ALICE);
    const old = await request(ALICE);
    await purgeUser(ctx, ALICE, { account: false, requestedAt: old });
    const fresh = await tree(ALICE);
    await new Promise((r) => setTimeout(r, 5));
    const newer = await request(ALICE);
    assert.notEqual(newer.toMillis(), old.toMillis());

    assert.equal(await purgeUser(ctx, ALICE, { account: false, requestedAt: old }), null);
    const user = await data(ctx, `heycam_users/${ALICE}`);
    assert.equal(user.backupId, fresh.backupId);
    assert.equal(user.purging, undefined);
    assert.equal(await docExists(ctx, `heycam_users/${ALICE}/meta/purge`), true);
    assert.equal((await objectsUnder(ctx, `heycam/u/${ALICE}/${fresh.backupId}/`)).length, 2);
  });

  it('does nothing without a matching request, or without a user doc', async () => {
    await tree(ALICE);
    const someTime = ctx.Timestamp.fromMillis(1_700_000_000_000);
    assert.equal(await purgeUser(ctx, ALICE, { account: false, requestedAt: someTime }), null);
    await ctx.db.doc(`heycam_users/${ALICE}/meta/purge`).set({ note: 'no requestedAt' });
    assert.equal(await purgeUser(ctx, ALICE, { account: false, requestedAt: someTime }), null);
    assert.equal(await docExists(ctx, `heycam_users/${ALICE}`), true);
    assert.equal(await purgeUser(ctx, BOB, { account: false, requestedAt: null }), null);
  });

  it('with requestedAt null (an owner script) purges whatever backup is there', async () => {
    const a = await tree(ALICE);
    assert.deepEqual(await purgeUser(ctx, ALICE, { account: false, requestedAt: null }), { backupId: a.backupId });
    assert.equal(await docExists(ctx, `heycam_users/${ALICE}`), false);
  });
});

describe('a purge that stops', () => {
  /** ctx.db, except that the first transaction commits and then the process "dies". */
  const dyingAfterFirstTransaction = () => new Proxy(ctx.db, {
    get(target, prop) {
      if (prop === 'runTransaction') {
        return async (...args) => {
          await target.runTransaction(...args);
          throw new Error('process killed');
        };
      }
      const v = Reflect.get(target, prop);
      return typeof v === 'function' ? v.bind(target) : v;
    },
  });

  for (const account of [false, true]) {
    it(`right after setting purging (${account ? 'account' : 'backup'}) is recorded and finished by the re-run`, async () => {
      const a = await tree(ALICE, { blobs: [{ size: 100 }], records: [{ seq: 1 }] });
      const requestedAt = account ? null : await request(ALICE);
      await assert.rejects(purgeUser({ ...ctx, db: dyingAfterFirstTransaction() }, ALICE, { account, requestedAt }), /process killed/);
      // Phones see "purging" and wait (§5.10); the re-run record was written in the same commit.
      assert.equal((await data(ctx, `heycam_users/${ALICE}`)).purging, true);
      const id = `purges/${ALICE}-${account ? 'all' : a.backupId}`;
      assert.equal((await data(ctx, id)).backupId, a.backupId);

      assert.deepEqual(await rerunPurges(ctx, { now: Date.now() + 3 * HOUR }), { done: 1, failed: 0 });
      assert.equal(await docExists(ctx, `heycam_users/${ALICE}`), false);
      for (const sub of ['meta', 'keys', 'devices', 'records', 'blobs']) {
        assert.equal((await ctx.db.collection(`heycam_users/${ALICE}/${sub}`).get()).size, 0, sub);
      }
      assert.deepEqual(await objectsUnder(ctx, `heycam/u/${ALICE}/`), []);
      assert.equal(await docExists(ctx, id), false);
    });
  }

  it('halfway through its deletes keeps the user doc "purging" for the re-run, never a parentless tree', async () => {
    const a = await tree(ALICE);
    const requestedAt = await request(ALICE);
    let calls = 0;
    const failing = new Proxy(ctx.db, {
      get(target, prop) {
        if (prop === 'recursiveDelete') {
          return async (ref) => {
            if (++calls === 2) throw Object.assign(new Error(`delete failed under ${ref.path}`), { code: 14 });
            return target.recursiveDelete(ref);
          };
        }
        const v = Reflect.get(target, prop);
        return typeof v === 'function' ? v.bind(target) : v;
      },
    });
    await assert.rejects(purgeUser({ ...ctx, db: failing }, ALICE, { account: false, requestedAt }), /delete failed/);
    assert.equal((await data(ctx, `heycam_users/${ALICE}`)).purging, true);
    assert.equal(await docExists(ctx, `purges/${ALICE}-${a.backupId}`), true);
    await rerunPurges(ctx, { now: Date.now() + 3 * HOUR });
    assert.equal(await docExists(ctx, `heycam_users/${ALICE}`), false);
    assert.deepEqual(await ctx.db.doc(`heycam_users/${ALICE}`).listCollections(), []);
  });
});

describe('writes racing a purge', () => {
  it('are denied from the moment purging is set, in Firestore and Storage', async () => {
    const bytes = new Uint8Array(100).fill(5);
    const a = await tree(ALICE, { records: [], blobs: [{ size: 100, state: 'up', object: false, md5: md5(bytes) }] });
    const db = client(env, ALICE);

    // Hold the purge after its first transaction (purging set) and before it deletes anything.
    let release;
    const gate = new Promise((r) => { release = r; });
    let reached;
    const held = new Promise((r) => { reached = r; });
    const slowDb = new Proxy(ctx.db, {
      get(target, prop) {
        if (prop === 'recursiveDelete') return async (...args) => { reached(); await gate; return target.recursiveDelete(...args); };
        const v = Reflect.get(target, prop);
        return typeof v === 'function' ? v.bind(target) : v;
      },
    });
    const purging = purgeUser({ ...ctx, db: slowDb }, ALICE, { account: true });
    await held;
    assert.equal((await data(ctx, `heycam_users/${ALICE}`)).purging, true);

    await assertFails(runTransaction(db, async (tx) => {
      const u = await tx.get(doc(db, `heycam_users/${ALICE}`));
      tx.set(doc(db, `heycam_users/${ALICE}/records/${hex32()}`), record(u.data().seq + 1));
      tx.update(doc(db, `heycam_users/${ALICE}`), { seq: u.data().seq + 1 });
    }));
    const batch = writeBatch(db);
    batch.set(doc(db, `heycam_users/${ALICE}/blobs/${crypto.randomUUID()}`), newBlob(10));
    batch.update(doc(db, `heycam_users/${ALICE}/meta/usage`), { usedBytes: 110 });
    await assertFails(batch.commit());
    await assertFails(setDoc(doc(db, `heycam_users/${ALICE}/meta/purge`), { requestedAt: serverTimestamp() }));
    await assertFails(uploadBytes(ref(clientStorage(env, ALICE), `heycam/u/${ALICE}/${a.backupId}/b/${a.bids[0]}`),
      bytes, { contentType: 'application/octet-stream' }));

    release();
    await purging;
    assert.equal(await docExists(ctx, `heycam_users/${ALICE}`), false);
    assert.equal(await docExists(ctx, `purges/${ALICE}-all`), true);
  });
});
