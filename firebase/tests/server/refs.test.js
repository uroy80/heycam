// recomputeRef (design §5.5 step 3): what onRecordWritten does for each bid of a written record.
import assert from 'node:assert/strict';
import { beforeEach, describe, it } from 'node:test';
import { recordBids } from '../../functions/src/ids.js';
import { recomputeRef } from '../../functions/src/refs.js';
import { DAY, clearAll, data, docExists, hex, seedTree, serverContext, uuid } from './admin-env.js';

const { ctx } = serverContext();
const ALICE = 'alice0000000000000000000001';
const ago = (ms) => ctx.Timestamp.fromMillis(Date.now() - ms);
const blob = (bid) => data(ctx, `heycam_users/${ALICE}/blobs/${bid}`);

beforeEach(async () => { await clearAll(ctx); });

describe('recomputeRef', () => {
  it('sets unrefSince when no live record lists the bid, and clears it when one does', async () => {
    const bid = uuid();
    await seedTree(ctx, ALICE, { blobs: [{ bid, unrefSince: null }], objects: false });
    await recomputeRef(ctx, ALICE, bid, { recordDeleted: false });
    const since = (await blob(bid)).unrefSince;
    assert.ok(since && Date.now() - since.toMillis() < 60_000);

    await ctx.db.doc(`heycam_users/${ALICE}/records/${hex()}`).set({ seq: 1, del: false, kv: 1, t: ctx.Timestamp.now(), ct: Buffer.alloc(9), b: [bid] });
    await recomputeRef(ctx, ALICE, bid, { recordDeleted: false });
    assert.equal((await blob(bid)).unrefSince, null);
  });

  it('keeps an earlier unrefSince when the blob stays unreferenced (duplicate deliveries are harmless)', async () => {
    const bid = uuid();
    const since = ago(3 * DAY);
    await seedTree(ctx, ALICE, { blobs: [{ bid, unrefSince: since }], objects: false });
    await recomputeRef(ctx, ALICE, bid, { recordDeleted: false });
    await recomputeRef(ctx, ALICE, bid, { recordDeleted: false });
    assert.equal((await blob(bid)).unrefSince.toMillis(), since.toMillis());
  });

  it('restarts unrefSince when a record used the blob after it (a late or reordered delivery)', async () => {
    const bid = uuid();
    await seedTree(ctx, ALICE, { blobs: [{ bid, unrefSince: ago(10 * DAY), refAt: ago(2 * DAY) }], objects: false });
    await recomputeRef(ctx, ALICE, bid, { recordDeleted: false });
    assert.ok(Date.now() - (await blob(bid)).unrefSince.toMillis() < 60_000);
  });

  it('never re-creates a deleted blob doc', async () => {
    await seedTree(ctx, ALICE, { objects: false });
    const bid = uuid();
    await recomputeRef(ctx, ALICE, bid, { recordDeleted: false });
    assert.equal(await docExists(ctx, `heycam_users/${ALICE}/blobs/${bid}`), false);
  });

  it('does nothing for a deleted record while the backup is purging or gone', async () => {
    const bid = uuid();
    await seedTree(ctx, ALICE, { user: { purging: true }, blobs: [{ bid, unrefSince: null }], objects: false });
    await recomputeRef(ctx, ALICE, bid, { recordDeleted: true });
    assert.equal((await blob(bid)).unrefSince, null);
    await ctx.db.doc(`heycam_users/${ALICE}`).delete();
    await recomputeRef(ctx, ALICE, bid, { recordDeleted: true });
    assert.equal((await blob(bid)).unrefSince, null);
  });
});

describe('recordBids', () => {
  it('keeps only well-formed, distinct bids', () => {
    const bid = uuid();
    assert.deepEqual(recordBids({ b: [bid, bid, 'nope', 7, bid.toUpperCase(), '../x'] }), [bid]);
    assert.deepEqual(recordBids({ del: true }), []);
    assert.deepEqual(recordBids(undefined), []);
    assert.deepEqual(recordBids({ b: 'not-a-list' }), []);
  });
});
