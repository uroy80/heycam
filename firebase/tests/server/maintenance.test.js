// Daily maintenance (design §5.7, §7.3): compaction, purge re-runs, reconcile, orphan sweeps, the user cursor.
import assert from 'node:assert/strict';
import { after, before, beforeEach, describe, it } from 'node:test';
import { doc, increment, writeBatch } from 'firebase/firestore';
import {
  compactTombstones, reconcileDevices, reconcileSlice, reconcileUsage, reconcileUser, rerunPurges, runMaintenance,
} from '../../functions/src/maintenance.js';
import { client, newBlob, rulesEnv } from '../helpers.js';
import { DAY, clearAll, data, docExists, exists, hex, objectsUnder, putObject, seedTree, serverContext, uuid } from './admin-env.js';

const { ctx, logs } = serverContext();
const HOUR = 60 * 60 * 1000;
const ago = (ms) => ctx.Timestamp.fromMillis(Date.now() - ms);
const account = (uid) => ctx.auth.createUser({ uid, email: `${uid}@example.com` });
const uidN = (n) => `user${String(n).padStart(24, '0')}`;

/** ctx, except that a phone acts (`then`) right after the first transaction commits. */
function phoneActsAfterFirstTransaction(then) {
  let first = true;
  const db = new Proxy(ctx.db, {
    get(target, prop) {
      if (prop === 'runTransaction') {
        return async (...args) => {
          const result = await target.runTransaction(...args);
          if (first) {
            first = false;
            await then();
          }
          return result;
        };
      }
      const v = Reflect.get(target, prop);
      return typeof v === 'function' ? v.bind(target) : v;
    },
  });
  return { ...ctx, db };
}

/** A bucket whose deletes fail for the object names `deleteFails` picks, and whose listings fail where `listFails` says. */
function brokenBucket({ deleteFails = () => false, listFails = () => false }) {
  const unavailable = (what) => Object.assign(new Error(`503 Service Unavailable: ${what}`), { code: 503 });
  return new Proxy(ctx.bucket, {
    get(target, prop) {
      if (prop === 'file') {
        return (name, ...rest) => {
          const file = target.file(name, ...rest);
          if (deleteFails(name)) file.delete = async () => { throw unavailable(name); };
          return file;
        };
      }
      if (prop === 'getFiles') {
        return async (query, ...rest) => {
          if (listFails(query)) throw unavailable(query.prefix);
          return target.getFiles(query, ...rest);
        };
      }
      const v = Reflect.get(target, prop);
      return typeof v === 'function' ? v.bind(target) : v;
    },
  });
}

/** The new backup a phone creates in one transaction (§5.10), with one blob and its object. */
async function newBackup(uid) {
  return seedTree(ctx, uid, { blobs: [{}], devices: [{}] });
}

async function assertIntact(uid, backup) {
  const user = await data(ctx, `heycam_users/${uid}`);
  assert.equal(user?.backupId, backup.backupId);
  assert.equal(user.purging, undefined);
  for (const path of ['keys/recovery', 'meta/usage', `devices/${backup.deviceIds[0]}`, `blobs/${backup.bids[0]}`]) {
    assert.equal(await docExists(ctx, `heycam_users/${uid}/${path}`), true, path);
  }
  assert.equal(await exists(ctx, `heycam/u/${uid}/${backup.backupId}/b/${backup.bids[0]}`), true);
}

let env;
before(async () => { env = await rulesEnv(); });
after(async () => { await env.cleanup(); });
beforeEach(async () => {
  await clearAll(ctx);
  logs.length = 0;
});

describe('tombstone compaction', () => {
  it('deletes tombstones older than 180 days and raises compactedBelow to the highest deleted seq', async () => {
    const { rids } = await seedTree(ctx, uidN(1), {
      seq: 9,
      records: [
        { seq: 3, del: true, t: ago(181 * DAY) },
        { seq: 7, del: true, t: ago(200 * DAY) },
        { seq: 9, del: true, t: ago(10 * DAY) },
        { seq: 2, del: false, t: ago(300 * DAY) },
      ],
    });
    const result = await compactTombstones(ctx);
    assert.deepEqual(result, { users: 1, deleted: 2 });
    const left = (await ctx.db.collection(`heycam_users/${uidN(1)}/records`).get()).docs.map((d) => d.id).sort();
    assert.deepEqual(left, [rids[2], rids[3]].sort());
    assert.equal((await data(ctx, `heycam_users/${uidN(1)}`)).compactedBelow, 7);
  });

  it('never lowers compactedBelow, and leaves purging users alone', async () => {
    await seedTree(ctx, uidN(1), { user: { compactedBelow: 50 }, records: [{ seq: 3, del: true, t: ago(181 * DAY) }] });
    await seedTree(ctx, uidN(2), { user: { purging: true }, records: [{ seq: 4, del: true, t: ago(181 * DAY) }] });
    await compactTombstones(ctx);
    assert.equal((await data(ctx, `heycam_users/${uidN(1)}`)).compactedBelow, 50);
    assert.equal((await ctx.db.collection(`heycam_users/${uidN(1)}/records`).get()).size, 0);
    assert.equal((await ctx.db.collection(`heycam_users/${uidN(2)}/records`).get()).size, 1);
  });
});

describe('purge re-runs', () => {
  const rerun = (uid, fields) => ctx.db.doc(`purges/${uid}-${fields.account ? 'all' : fields.backupId}`)
    .set({ uid, backupId: null, account: false, at: ago(3 * HOUR), ...fields });

  it('account: removes a late Storage object and a stale-token recreation, then forgets the uid', async () => {
    const uid = uidN(1);
    const late = `heycam/u/${uid}/${hex()}/b/${uuid()}`;
    await putObject(ctx, late);
    await seedTree(ctx, uid, { blobs: [{}] });                       // written with a token still valid
    await ctx.db.doc(`entitlements/${uid}`).set({ plan: 'free', quotaBytes: 1, maxDevices: 10, until: null, source: 'promo' });
    await rerun(uid, { account: true });
    assert.deepEqual(await rerunPurges(ctx), { done: 1, failed: 0 });
    assert.equal(await exists(ctx, late), false);
    assert.deepEqual(await objectsUnder(ctx, `heycam/u/${uid}/`), []);
    assert.equal(await docExists(ctx, `heycam_users/${uid}`), false);
    assert.equal((await ctx.db.collection(`heycam_users/${uid}/devices`).get()).size, 0);
    assert.equal(await docExists(ctx, `entitlements/${uid}`), false);
    assert.equal(await docExists(ctx, `purges/${uid}-all`), false);
  });

  it('account: leaves data alone if the Auth account exists', async () => {
    const uid = uidN(1);
    await account(uid);
    await seedTree(ctx, uid, { blobs: [{}] });
    await rerun(uid, { account: true });
    await rerunPurges(ctx);
    assert.equal(await docExists(ctx, `heycam_users/${uid}`), true);
    assert.equal((await objectsUnder(ctx, `heycam/u/${uid}/`)).length, 1);
    assert.equal(await docExists(ctx, `purges/${uid}-all`), false);
    assert.ok(logs.some((l) => l.level === 'warn' && /exists again/.test(l.message)));
  });

  it('backup: deletes the old backup\'s late objects but never a newer backup', async () => {
    const uid = uidN(1);
    const old = hex();
    const late = `heycam/u/${uid}/${old}/b/${uuid()}`;
    await putObject(ctx, late);
    const fresh = await seedTree(ctx, uid, { blobs: [{}, {}] });
    await rerun(uid, { backupId: old });
    await rerunPurges(ctx);
    assert.equal(await exists(ctx, late), false);
    assert.equal((await objectsUnder(ctx, `heycam/u/${uid}/${fresh.backupId}/`)).length, 2);
    assert.equal((await data(ctx, `heycam_users/${uid}`)).backupId, fresh.backupId);
    assert.equal(await docExists(ctx, `purges/${uid}-${old}`), false);
  });

  it('backup: deletes what is left of the purged backup itself', async () => {
    const uid = uidN(1);
    const left = await seedTree(ctx, uid, { user: { purging: true }, blobs: [{}] });  // a purge that died halfway
    await rerun(uid, { backupId: left.backupId });
    await rerunPurges(ctx);
    assert.equal(await docExists(ctx, `heycam_users/${uid}`), false);
    assert.equal((await ctx.db.collection(`heycam_users/${uid}/blobs`).get()).size, 0);
    assert.deepEqual(await objectsUnder(ctx, `heycam/u/${uid}/`), []);
  });

  it('backup: a user doc still holding the purged backupId is locked ("purging") before its tree goes', async () => {
    const uid = uidN(1);
    const restored = await seedTree(ctx, uid, { blobs: [{}] });       // e.g. copied back by a restore
    await rerun(uid, { backupId: restored.backupId });
    let seen;
    const watching = phoneActsAfterFirstTransaction(async () => { seen = await data(ctx, `heycam_users/${uid}`); });
    assert.deepEqual(await rerunPurges(watching), { done: 1, failed: 0 });
    assert.equal(seen.purging, true);
    assert.equal(await docExists(ctx, `heycam_users/${uid}`), false);
  });

  it('backup: never deletes a backup created while the re-run is under way', async () => {
    const uid = uidN(1);
    const old = hex();
    // What a purge that failed halfway left: docs under a missing user doc, and a late object.
    await ctx.db.doc(`heycam_users/${uid}/records/${hex()}`).set({ seq: 4, del: false, kv: 1, t: ago(DAY), ct: Buffer.alloc(9) });
    const late = `heycam/u/${uid}/${old}/b/${uuid()}`;
    await putObject(ctx, late);
    await rerun(uid, { backupId: old });
    let fresh;
    const racing = phoneActsAfterFirstTransaction(async () => { fresh = await newBackup(uid); });
    assert.deepEqual(await rerunPurges(racing), { done: 1, failed: 0 });
    assert.ok(fresh, 'the phone acted');
    await assertIntact(uid, fresh);
    assert.equal(await exists(ctx, late), false);
    assert.equal(await docExists(ctx, `purges/${uid}-${old}`), false);
  });

  it('backup: deletes what a failed purge left under a missing user doc', async () => {
    const uid = uidN(1);
    const old = hex();
    await ctx.db.doc(`heycam_users/${uid}/records/${hex()}`).set({ seq: 4, del: false, kv: 1, t: ago(DAY), ct: Buffer.alloc(9) });
    await ctx.db.doc(`heycam_users/${uid}/meta/usage`).set({ usedBytes: 5 });
    await rerun(uid, { backupId: old });
    await rerunPurges(ctx);
    assert.deepEqual(await ctx.db.doc(`heycam_users/${uid}`).listCollections(), []);
    assert.equal(await docExists(ctx, `heycam_users/${uid}`), false);
  });

  it('waits 2 hours after the purge', async () => {
    const uid = uidN(1);
    await seedTree(ctx, uid);
    await ctx.db.doc(`purges/${uid}-all`).set({ uid, backupId: null, account: true, at: ago(HOUR) });
    assert.deepEqual(await rerunPurges(ctx), { done: 0, failed: 0 });
    assert.equal(await docExists(ctx, `heycam_users/${uid}`), true);
    assert.equal(await docExists(ctx, `purges/${uid}-all`), true);
  });
});

describe('reconciling a user', () => {
  it('sets usedBytes to the sum over every blob doc, whatever its state', async () => {
    const uid = uidN(1);
    await seedTree(ctx, uid, {
      usedBytes: 5, objects: false,
      blobs: [{ size: 100, state: 'up' }, { size: 200, state: 'ok' }, { size: 300, state: 'bad' }, { size: 400, state: 'gc' }],
    });
    assert.equal(await reconcileUsage(ctx, ctx.db.doc(`heycam_users/${uid}`)), 1000);
    assert.equal((await data(ctx, `heycam_users/${uid}/meta/usage`)).usedBytes, 1000);
  });

  it('sets usedBytes to 0 without blobs, and never re-creates a missing usage doc', async () => {
    const uid = uidN(1);
    await seedTree(ctx, uid, { usedBytes: 777 });
    assert.equal(await reconcileUsage(ctx, ctx.db.doc(`heycam_users/${uid}`)), 0);
    await ctx.db.doc(`heycam_users/${uid}/meta/usage`).delete();
    assert.equal(await reconcileUsage(ctx, ctx.db.doc(`heycam_users/${uid}`)), null);
    assert.equal(await docExists(ctx, `heycam_users/${uid}/meta/usage`), false);
  });

  it('a reconcile racing client blob creates (aggregation inside a transaction) loses no increment', async () => {
    const uid = 'alice0000000000000000000001';
    await seedTree(ctx, uid, { usedBytes: 0, objects: false });
    const userRef = ctx.db.doc(`heycam_users/${uid}`);
    const db = client(env, uid);
    const sizes = Array.from({ length: 24 }, (_, i) => 1000 + i);
    const creates = sizes.map(async (size) => {
      for (let attempt = 1; ; attempt++) {
        const batch = writeBatch(db);
        batch.set(doc(db, `heycam_users/${uid}/blobs/${uuid()}`), newBlob(size));
        batch.update(doc(db, `heycam_users/${uid}/meta/usage`), { usedBytes: increment(size) });
        try {
          await batch.commit();
          return;
        } catch (e) {
          if (attempt === 10) throw e;
        }
      }
    });
    const reconciles = (async () => {
      for (let i = 0; i < 12; i++) await reconcileUsage(ctx, userRef);
    })();
    await Promise.all([...creates, reconciles]);
    const total = sizes.reduce((a, b) => a + b, 0);
    assert.equal((await ctx.db.collection(`heycam_users/${uid}/blobs`).get()).size, sizes.length);
    assert.equal((await data(ctx, `heycam_users/${uid}/meta/usage`)).usedBytes, total);
    assert.equal(await reconcileUsage(ctx, userRef), total);
  });

  it('sets deviceCount to the device docs, after removing phones not seen for 180 days', async () => {
    const uid = uidN(1);
    const { deviceIds } = await seedTree(ctx, uid, { devices: [{}, {}, { seenAt: ago(181 * DAY) }] });
    await ctx.db.doc(`heycam_users/${uid}`).update({ deviceCount: 9 });
    assert.deepEqual(await reconcileDevices(ctx, ctx.db.doc(`heycam_users/${uid}`)), { deviceCount: 2, removed: 1 });
    assert.equal((await data(ctx, `heycam_users/${uid}`)).deviceCount, 2);
    assert.equal(await docExists(ctx, `heycam_users/${uid}/devices/${deviceIds[2]}`), false);
  });

  it('freezes an account above the record cap, once', async () => {
    const uid = uidN(1);
    await seedTree(ctx, uid, { records: Array.from({ length: 6 }, (_, i) => ({ seq: i + 1 })) });
    assert.equal((await reconcileUser(ctx, uid, { maxRecords: 5 })).frozen, true);
    assert.equal((await data(ctx, `heycam_users/${uid}`)).frozen, true);
    assert.equal((await reconcileUser(ctx, uid, { maxRecords: 5 })).frozen, false);
    assert.equal((await reconcileUser(ctx, uidN(1), { maxRecords: 6 })).records, 6);
    assert.ok(logs.some((l) => l.message === 'frozen: too many records' && l.data.uid === uid.slice(0, 6)));
  });

  it('deletes subcollections under a missing user doc, unless a recorded purge owns them', async () => {
    await seedTree(ctx, uidN(1), { blobs: [{}], objects: false });
    await seedTree(ctx, uidN(2), { blobs: [{}], objects: false });
    await ctx.db.doc(`heycam_users/${uidN(1)}`).delete();
    await ctx.db.doc(`heycam_users/${uidN(2)}`).delete();
    await ctx.db.doc(`purges/${uidN(2)}-all`).set({ uid: uidN(2), backupId: null, account: true, at: ago(HOUR) });
    assert.deepEqual(await reconcileUser(ctx, uidN(1)), { orphan: true, deleted: true });
    assert.deepEqual(await reconcileUser(ctx, uidN(2)), { orphan: true, deleted: false });
    assert.equal((await ctx.db.collection(`heycam_users/${uidN(1)}/blobs`).get()).size, 0);
    assert.equal((await ctx.db.collection(`heycam_users/${uidN(2)}/blobs`).get()).size, 1);
    assert.equal(await docExists(ctx, `heycam_users/${uidN(1)}`), false);
  });

  it('keeps everything under a user doc created while the orphans are deleted', async () => {
    const uid = uidN(1);
    await account(uid);
    await ctx.db.doc(`heycam_users/${uid}/records/${hex()}`).set({ seq: 4, del: false, kv: 1, t: ago(DAY), ct: Buffer.alloc(9) });
    let fresh;
    const racing = phoneActsAfterFirstTransaction(async () => { fresh = await newBackup(uid); });
    assert.deepEqual(await reconcileUser(racing, uid), { orphan: true, deleted: false });
    assert.ok(fresh, 'the phone acted');
    await assertIntact(uid, fresh);
  });
});

describe('orphan sweeps', () => {
  it('purges users without an Auth account, and Storage prefixes without an account or a user doc', async () => {
    const [kept, gone, noDoc, noData] = [uidN(1), uidN(2), uidN(3), uidN(4)];
    await account(kept);
    await account(noDoc);
    const k = await seedTree(ctx, kept, { blobs: [{}] });
    const oldBackup = `heycam/u/${kept}/${hex()}/b/${uuid()}`;
    await putObject(ctx, oldBackup);
    await seedTree(ctx, gone, { blobs: [{}] });
    await putObject(ctx, `heycam/u/${noDoc}/${hex()}/b/${uuid()}`);
    await putObject(ctx, `heycam/u/${noData}/${hex()}/b/${uuid()}`);

    const result = await reconcileSlice(ctx);
    assert.equal(result.purged, 1);
    assert.equal(result.nextCursor, '');
    assert.equal(await docExists(ctx, `heycam_users/${gone}`), false);
    assert.deepEqual(await objectsUnder(ctx, `heycam/u/${gone}/`), []);
    assert.equal(await docExists(ctx, `purges/${gone}-all`), true);
    assert.deepEqual(await objectsUnder(ctx, `heycam/u/${noDoc}/`), []);
    assert.deepEqual(await objectsUnder(ctx, `heycam/u/${noData}/`), []);
    assert.equal(await exists(ctx, oldBackup), false);
    assert.equal((await objectsUnder(ctx, `heycam/u/${kept}/${k.backupId}/`)).length, 1);
    assert.equal(await docExists(ctx, `heycam_users/${kept}`), true);
  });

  it('deletes nothing when implausibly many accounts look missing (a broken lookup, not deletions)', async () => {
    const uids = Array.from({ length: 30 }, (_, i) => uidN(100 + i));
    for (const uid of uids) await seedTree(ctx, uid, { blobs: [{}] });
    const result = await reconcileSlice(ctx);
    assert.equal(result.purged, 0);
    for (const uid of uids) {
      assert.equal(await docExists(ctx, `heycam_users/${uid}`), true);
      assert.equal((await objectsUnder(ctx, `heycam/u/${uid}/`)).length, 1);
    }
    assert.equal(logs.filter((l) => l.level === 'error' && /deleting none of them/.test(l.message)).length, 2);
  });

  it('leaves a purging user\'s objects to the purge', async () => {
    const uid = uidN(1);
    await account(uid);
    const t = await seedTree(ctx, uid, { user: { purging: true }, blobs: [{}] });
    await reconcileSlice(ctx);
    assert.equal((await objectsUnder(ctx, `heycam/u/${uid}/${t.backupId}/`)).length, 1);
  });
});

describe('a Storage sweep that fails', () => {
  it('for one uid goes on with the next; the cursor still advances and the logs carry 6 characters', async () => {
    const [a, b, c] = [uidN(1), uidN(2), uidN(3)];
    for (const uid of [a, b, c]) {
      await account(uid);
      await seedTree(ctx, uid, { usedBytes: 99, objects: false });
    }
    const strays = [a, b, c].map((uid) => `heycam/u/${uid}/${hex()}/b/${uuid()}`);
    for (const s of strays) await putObject(ctx, s);
    const broken = { ...ctx, bucket: brokenBucket({ deleteFails: (name) => name.startsWith(`heycam/u/${a}/`) }) };
    const result = await runMaintenance(broken, { minSlice: 2 });          // a and b
    assert.deepEqual(result.slice.storage, { users: 0, backups: 1, failed: 1 });
    assert.equal((await data(ctx, 'ops/maintenance')).usersCursor, b);
    assert.deepEqual(await Promise.all(strays.map((s) => exists(ctx, s))), [true, false, true]);
    assert.equal((await data(ctx, `heycam_users/${a}/meta/usage`)).usedBytes, 0);
    const warning = logs.find((l) => l.message === 'storage sweep failed; retried next cycle');
    assert.equal(warning.data.uid, a.slice(0, 6));
    assert.match(warning.data.error, /503/);
    for (const uid of [a, b, c]) assert.doesNotMatch(JSON.stringify(logs), new RegExp(uid));
  });

  it('as a whole still saves the cursor, and the run reports the failure', async () => {
    const [a, b, c] = [uidN(1), uidN(2), uidN(3)];
    for (const uid of [a, b, c]) {
      await account(uid);
      await seedTree(ctx, uid, { usedBytes: 99, objects: false });
    }
    const broken = { ...ctx, bucket: brokenBucket({ listFails: (q) => q.prefix === 'heycam/u/' }) };
    await assert.rejects(runMaintenance(broken, { minSlice: 2 }), /maintenance steps failed: storage sweep/);
    assert.equal((await data(ctx, 'ops/maintenance')).usersCursor, b);
    assert.equal((await data(ctx, `heycam_users/${b}/meta/usage`)).usedBytes, 0);
    assert.ok(logs.some((l) => l.level === 'error' && l.message === 'storage sweep failed'));
  });
});

describe('the user cursor', () => {
  it('walks the users in slices and starts again after the last one', async () => {
    const uids = [1, 2, 3, 4, 5].map(uidN);
    for (const uid of uids) {
      await account(uid);
      await seedTree(ctx, uid, { usedBytes: 99, objects: false });
    }
    const fixed = async () => {
      const out = [];
      for (const uid of uids) if ((await data(ctx, `heycam_users/${uid}/meta/usage`)).usedBytes === 0) out.push(uid);
      return out;
    };
    await runMaintenance(ctx, { minSlice: 2 });
    assert.equal((await data(ctx, 'ops/maintenance')).usersCursor, uids[1]);
    assert.deepEqual(await fixed(), uids.slice(0, 2));
    await runMaintenance(ctx, { minSlice: 2 });
    assert.equal((await data(ctx, 'ops/maintenance')).usersCursor, uids[3]);
    assert.deepEqual(await fixed(), uids.slice(0, 4));
    await runMaintenance(ctx, { minSlice: 2 });
    const ops = await data(ctx, 'ops/maintenance');
    assert.equal(ops.usersCursor, '');
    assert.ok(ops.lastRun);
    assert.deepEqual(await fixed(), uids);
  });

  it('sweeps Storage only over the slice\'s uid range', async () => {
    const [a, b, c] = [uidN(1), uidN(2), uidN(3)];
    for (const uid of [a, b, c]) {
      await account(uid);
      await seedTree(ctx, uid, { objects: false });
    }
    const strays = [a, b, c].map((uid) => `heycam/u/${uid}/${hex()}/b/${uuid()}`);
    for (const s of strays) await putObject(ctx, s);
    const first = await reconcileSlice(ctx, { minSlice: 2 });
    assert.deepEqual([first.lower, first.upper, first.nextCursor], ['', b, b]);
    assert.deepEqual(await Promise.all(strays.map((s) => exists(ctx, s))), [false, false, true]);
    const second = await reconcileSlice(ctx, { minSlice: 2, cursor: first.nextCursor });
    assert.deepEqual([second.lower, second.upper, second.nextCursor], [b, null, '']);
    assert.equal(await exists(ctx, strays[2]), false);
  });
});
