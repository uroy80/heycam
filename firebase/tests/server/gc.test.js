// Blob GC (design §5.5 step 4, §7.3): two phases, the refAt race, crashed runs, "bad" blobs, the backlog.
import assert from 'node:assert/strict';
import { after, before, beforeEach, describe, it } from 'node:test';
import { assertFails, assertSucceeds } from '@firebase/rules-unit-testing';
import { doc, runTransaction, serverTimestamp, updateDoc } from 'firebase/firestore';
import { ref, uploadBytes } from 'firebase/storage';
import { GC_GRACE_MS, collectBlob, markForGc, runGc } from '../../functions/src/gc.js';
import { client, clientStorage, hex32, record, rulesEnv } from '../helpers.js';
import { DAY, clearAll, data, docExists, exists, seedTree, serverContext, uuid } from './admin-env.js';

const { ctx, logs } = serverContext();
const ALICE = 'alice0000000000000000000001';
const BOB = 'bob00000000000000000000000002';
const ago = (ms) => ctx.Timestamp.fromMillis(Date.now() - ms);
const object = (uid, backupId, bid) => `heycam/u/${uid}/${backupId}/b/${bid}`;

let env;
before(async () => { env = await rulesEnv(); });
after(async () => { await env.cleanup(); });
beforeEach(async () => {
  await clearAll(ctx);
  logs.length = 0;
});

describe('collecting unreferenced blobs', () => {
  it('deletes the object and the doc after 14 days unreferenced, and lowers usage by its size', async () => {
    const { backupId, bids } = await seedTree(ctx, ALICE, {
      usedBytes: 1000,
      blobs: [
        { size: 300, unrefSince: ago(15 * DAY) },                       // collected
        { size: 200, unrefSince: ago(13 * DAY) },                       // still in its grace period
        { size: 100, unrefSince: null },                                // referenced
      ],
    });
    const result = await runGc(ctx);
    assert.equal(result.collected.done, 1);
    assert.equal(await exists(ctx, object(ALICE, backupId, bids[0])), false);
    assert.equal(await docExists(ctx, `heycam_users/${ALICE}/blobs/${bids[0]}`), false);
    assert.equal(await exists(ctx, object(ALICE, backupId, bids[1])), true);
    assert.equal(await exists(ctx, object(ALICE, backupId, bids[2])), true);
    assert.equal((await data(ctx, `heycam_users/${ALICE}/meta/usage`)).usedBytes, 700);
  });

  it('never deletes a blob a live record references, and heals its unrefSince', async () => {
    const bid = uuid();
    const { backupId } = await seedTree(ctx, ALICE, {
      blobs: [{ bid, size: 100, unrefSince: ago(30 * DAY) }],
      records: [{ seq: 1, b: [bid] }],
    });
    await runGc(ctx);
    assert.equal(await exists(ctx, object(ALICE, backupId, bid)), true);
    const blob = await data(ctx, `heycam_users/${ALICE}/blobs/${bid}`);
    assert.equal(blob.state, 'ok');
    assert.equal(blob.unrefSince, null);
  });

  it('a tombstone (no b) does not keep a blob alive', async () => {
    const bid = uuid();
    const { backupId } = await seedTree(ctx, ALICE, {
      blobs: [{ bid, size: 100, unrefSince: ago(15 * DAY) }],
      records: [{ seq: 1, del: true }],
    });
    await runGc(ctx);
    assert.equal(await exists(ctx, object(ALICE, backupId, bid)), false);
  });

  it('keeps a blob a record used after unrefSince, and restarts its grace period', async () => {
    const bid = uuid();
    const { backupId } = await seedTree(ctx, ALICE, {
      blobs: [{ bid, size: 100, unrefSince: ago(20 * DAY), refAt: ago(16 * DAY) }],
    });
    await runGc(ctx);
    assert.equal(await exists(ctx, object(ALICE, backupId, bid)), true);
    const blob = await data(ctx, `heycam_users/${ALICE}/blobs/${bid}`);
    assert.ok(Date.now() - blob.unrefSince.toMillis() < 60_000);
  });

  it('never takes usage below 0', async () => {
    const { bids } = await seedTree(ctx, ALICE, { usedBytes: 50, blobs: [{ size: 300, unrefSince: ago(15 * DAY) }] });
    await runGc(ctx);
    assert.equal(await docExists(ctx, `heycam_users/${ALICE}/blobs/${bids[0]}`), false);
    assert.equal((await data(ctx, `heycam_users/${ALICE}/meta/usage`)).usedBytes, 0);
  });

  it('leaves users that are purging, or whose user doc is gone, to the purge', async () => {
    const a = await seedTree(ctx, ALICE, { user: { purging: true }, blobs: [{ unrefSince: ago(15 * DAY) }] });
    const b = await seedTree(ctx, BOB, { blobs: [{ unrefSince: ago(15 * DAY) }] });
    await ctx.db.doc(`heycam_users/${BOB}`).delete();
    const result = await runGc(ctx);
    assert.equal(result.collected.skipped, 2);
    assert.equal(await exists(ctx, object(ALICE, a.backupId, a.bids[0])), true);
    assert.equal(await exists(ctx, object(BOB, b.backupId, b.bids[0])), true);
  });

  it('ignores "blobs" collections that are not heycam\'s', async () => {
    await ctx.db.doc(`other_app/${ALICE}/blobs/${uuid()}`).set({ size: 1, state: 'gc', unrefSince: ago(30 * DAY) });
    const result = await runGc(ctx);
    assert.equal(result.finished.done + result.finished.skipped, 0);
    assert.equal((await ctx.db.collection(`other_app/${ALICE}/blobs`).get()).size, 1);
  });
});

describe('the refAt race (§5.5 step 2)', () => {
  async function pushReferencing(db, bid, { onRead } = {}) {
    let attempts = 0;
    await runTransaction(db, async (tx) => {
      attempts += 1;
      const u = await tx.get(doc(db, `heycam_users/${ALICE}`));
      const blob = await tx.get(doc(db, `heycam_users/${ALICE}/blobs/${bid}`));
      if (onRead) await onRead(attempts);
      if (!['up', 'ok'].includes(blob.data().state)) throw new Error(`blob is ${blob.data().state}`);
      const seq = u.data().seq + 1;
      tx.set(doc(db, `heycam_users/${ALICE}/records/${hex32()}`), record(seq, { b: [bid] }));
      tx.update(doc(db, `heycam_users/${ALICE}/blobs/${bid}`), { refAt: serverTimestamp() });
      tx.update(doc(db, `heycam_users/${ALICE}`), { seq });
    });
    return attempts;
  }

  it('a push that commits first keeps the blob', async () => {
    const bid = uuid();
    const { backupId } = await seedTree(ctx, ALICE, { blobs: [{ bid, unrefSince: ago(15 * DAY) }] });
    await pushReferencing(client(env, ALICE), bid);
    assert.equal(await collectBlob(ctx, ctx.db.doc(`heycam_users/${ALICE}/blobs/${bid}`), backupId, Date.now() - GC_GRACE_MS), false);
    assert.equal(await exists(ctx, object(ALICE, backupId, bid)), true);
  });

  it('a GC that marks first wins: the rules deny refAt on a "gc" blob', async () => {
    const bid = uuid();
    const { backupId } = await seedTree(ctx, ALICE, { blobs: [{ bid, unrefSince: ago(15 * DAY) }] });
    assert.equal(await markForGc(ctx, ctx.db.doc(`heycam_users/${ALICE}/blobs/${bid}`), Date.now() - GC_GRACE_MS), true);
    await assertFails(updateDoc(doc(client(env, ALICE), `heycam_users/${ALICE}/blobs/${bid}`), { refAt: serverTimestamp() }));
    await runGc(ctx);                                   // a crash after phase 1: the next run finishes it
    assert.equal(await exists(ctx, object(ALICE, backupId, bid)), false);
    assert.equal(await docExists(ctx, `heycam_users/${ALICE}/blobs/${bid}`), false);
  });

  it('a GC that commits between a push\'s read and its commit stops the push', async () => {
    const bid = uuid();
    await seedTree(ctx, ALICE, { blobs: [{ bid, unrefSince: ago(15 * DAY) }] });
    const blobRef = ctx.db.doc(`heycam_users/${ALICE}/blobs/${bid}`);
    const error = await pushReferencing(client(env, ALICE), bid, {
      onRead: async (n) => {
        if (n === 1) assert.equal(await markForGc(ctx, blobRef, Date.now() - GC_GRACE_MS), true);
      },
    }).then(() => null, (e) => e);
    // The commit is judged against the blob as it is now ("gc"), so the rules deny it outright; a retry would see
    // "gc" and stop too. Either way nothing is written, and the phone must re-read its blobs (M7, §5.12).
    assert.ok(error, 'the push committed');
    assert.ok(error.code === 'permission-denied' || /blob is gc/.test(error.message), String(error));
    assert.equal((await ctx.db.collection(`heycam_users/${ALICE}/records`).get()).size, 0);
    assert.equal((await data(ctx, `heycam_users/${ALICE}`)).seq, 0);
    assert.equal((await data(ctx, `heycam_users/${ALICE}/blobs/${bid}`)).refAt, null);
  });
});

describe('crashed and bad blobs', () => {
  it('finishes a blob left in state "gc"', async () => {
    const { backupId, bids } = await seedTree(ctx, ALICE, { usedBytes: 500, blobs: [{ size: 200, state: 'gc', unrefSince: ago(15 * DAY) }] });
    const result = await runGc(ctx);
    assert.equal(result.finished.done, 1);
    assert.equal(await exists(ctx, object(ALICE, backupId, bids[0])), false);
    assert.equal(await docExists(ctx, `heycam_users/${ALICE}/blobs/${bids[0]}`), false);
    assert.equal((await data(ctx, `heycam_users/${ALICE}/meta/usage`)).usedBytes, 300);
  });

  it('finishes a "gc" blob whose object is already gone', async () => {
    const { bids } = await seedTree(ctx, ALICE, { blobs: [{ size: 200, state: 'gc', object: false }] });
    await runGc(ctx);
    assert.equal(await docExists(ctx, `heycam_users/${ALICE}/blobs/${bids[0]}`), false);
  });

  it('a "bad" blob loses its object and returns to "up"; size, usage and references stay', async () => {
    const bid = uuid();
    const { backupId } = await seedTree(ctx, ALICE, {
      usedBytes: 400, blobs: [{ bid, size: 400, state: 'bad' }], records: [{ seq: 1, b: [bid] }],
    });
    const result = await runGc(ctx);
    assert.equal(result.reset.done, 1);
    assert.equal(await exists(ctx, object(ALICE, backupId, bid)), false);
    const blob = await data(ctx, `heycam_users/${ALICE}/blobs/${bid}`);
    assert.equal(blob.state, 'up');
    assert.equal(blob.size, 400);
    assert.equal((await data(ctx, `heycam_users/${ALICE}/meta/usage`)).usedBytes, 400);
    // Any phone holding the file heals it with a new encryption: same size, other bytes, other md5 (§5.8).
    const healed = await assertSucceeds(uploadBytes(ref(clientStorage(env, ALICE), object(ALICE, backupId, bid)),
      new Uint8Array(400).fill(9), { contentType: 'application/octet-stream' }));
    assert.notEqual(healed.metadata.md5Hash, blob.md5);
    assert.equal(await exists(ctx, object(ALICE, backupId, bid)), true);
  });
});

describe('each run', () => {
  it('records the backlog and logs it', async () => {
    await seedTree(ctx, ALICE, { user: { purging: true }, blobs: [{ unrefSince: ago(15 * DAY) }, { unrefSince: ago(16 * DAY) }] });
    await runGc(ctx);
    const ops = await data(ctx, 'ops/maintenance');
    assert.equal(ops.gcBacklog, 2);
    assert.ok(ops.gcLastRun);
    assert.ok(logs.some((l) => l.message === 'gcBacklog' && l.data.n === 2));
  });

  it('starts no work past its time budget', async () => {
    const { backupId, bids } = await seedTree(ctx, ALICE, { blobs: [{ unrefSince: ago(15 * DAY) }] });
    const result = await runGc(ctx, { budgetMs: 0 });
    assert.equal(result.complete, false);
    assert.equal(await exists(ctx, object(ALICE, backupId, bids[0])), true);
  });

  it('pages through more than one page of candidates', async () => {
    const blobs = Array.from({ length: 520 }, () => ({ size: 1, unrefSince: ago(15 * DAY), object: false }));
    await seedTree(ctx, ALICE, { usedBytes: 520, blobs, objects: false });
    const result = await runGc(ctx);
    assert.equal(result.collected.done, 520);
    assert.equal((await data(ctx, `heycam_users/${ALICE}/meta/usage`)).usedBytes, 0);
  });
});
