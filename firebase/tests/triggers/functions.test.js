// The deployed wiring of functions/index.js, on the functions emulator (design §11.2): the Auth deletion trigger,
// the purge request trigger and onRecordWritten, fed by real client writes through the rules.
// Run with `--only auth,firestore,storage,functions`; without the functions emulator every test is skipped.
import assert from 'node:assert/strict';
import { after, before, beforeEach, describe, it } from 'node:test';
import { assertSucceeds } from '@firebase/rules-unit-testing';
import { doc, runTransaction, serverTimestamp, setDoc } from 'firebase/firestore';
import { PROJECT, client, eventually, hex32, record, rulesEnv, runningEmulators, tombstone } from '../helpers.js';
import { clearAll, data, docExists, objectsUnder, seedTree, serverContext, uuid } from '../server/admin-env.js';

const withFunctions = (await runningEmulators().catch(() => [])).includes('functions');
const AUTH = process.env.FIREBASE_AUTH_EMULATOR_HOST;
const { ctx } = withFunctions ? serverContext() : { ctx: null };

let env;
before(async () => { if (withFunctions) env = await rulesEnv(); });
after(async () => { await env?.cleanup(); });
beforeEach(async () => {
  if (!withFunctions) return;
  await clearAll(ctx);
  await ctx.db.doc('config/heycam').set({ syncEnabled: true, minVersionCode: 1, serverEpoch: 1 });
});

const t = withFunctions ? it : it.skip;

/** A push transaction (§5.6 step 6) writing one record. */
async function push(db, uid, rid, makeRecord, bids = []) {
  await runTransaction(db, async (tx) => {
    const u = await tx.get(doc(db, `heycam_users/${uid}`));
    const seq = u.data().seq + 1;
    tx.set(doc(db, `heycam_users/${uid}/records/${rid}`), makeRecord(seq));
    for (const bid of bids) tx.update(doc(db, `heycam_users/${uid}/blobs/${bid}`), { refAt: serverTimestamp() });
    tx.update(doc(db, `heycam_users/${uid}`), { seq });
  });
}

describe('onAuthUserDeleted (1st gen) on the emulator', () => {
  t('deleting a user through the Auth emulator purges the backup, its files and its entitlement', async () => {
    const { uid } = await ctx.auth.createUser({ email: 'leaving@example.com', password: 'a long test password' });
    const bid = uuid();
    const tree = await seedTree(ctx, uid, { blobs: [{ bid }, {}], records: [{ seq: 1, b: [bid] }] });
    await ctx.db.doc(`entitlements/${uid}`).set({ plan: 'free', quotaBytes: 1, maxDevices: 10, until: null, source: 'promo' });
    // The REST call the client SDK's user.delete() makes, authorised as the emulator's admin.
    const res = await fetch(`http://${AUTH}/identitytoolkit.googleapis.com/v1/projects/${PROJECT}/accounts:delete`, {
      method: 'POST', headers: { 'Content-Type': 'application/json', Authorization: 'Bearer owner' },
      body: JSON.stringify({ localId: uid }),
    });
    assert.equal(res.status, 200, await res.text());
    await eventually(async () => (await docExists(ctx, `purges/${uid}-all`)) && !(await docExists(ctx, `heycam_users/${uid}`)),
      { what: 'onAuthUserDeleted', timeoutMs: 30000 });
    await eventually(async () => (await objectsUnder(ctx, `heycam/u/${uid}/`)).length === 0, { what: 'Storage purge' });
    // The entitlement goes last, after deletePrefix's final listing, so an empty listing here can come before it.
    await eventually(async () => !(await docExists(ctx, `entitlements/${uid}`)), { what: 'entitlement deleted' });
    assert.equal((await data(ctx, `purges/${uid}-all`)).backupId, tree.backupId);
    // recursiveDelete fired onRecordWritten for the deleted record, which listed a blob; nothing may come back.
    await new Promise((r) => setTimeout(r, 1500));
    assert.equal((await ctx.db.collection(`heycam_users/${uid}/blobs`).get()).size, 0);
    assert.equal(await docExists(ctx, `heycam_users/${uid}/meta/usage`), false);
  });
});

describe('onBackupPurgeRequested on the emulator', () => {
  t('a phone\'s purge request deletes that backup and then the request itself', async () => {
    const uid = 'alice0000000000000000000001';
    const tree = await seedTree(ctx, uid, { blobs: [{}], records: [{ seq: 1 }] });
    await assertSucceeds(setDoc(doc(client(env, uid), `heycam_users/${uid}/meta/purge`), { requestedAt: serverTimestamp() }));
    // The phone waits until both docs are gone (§5.10).
    await eventually(async () => !(await docExists(ctx, `heycam_users/${uid}`))
      && !(await docExists(ctx, `heycam_users/${uid}/meta/purge`)), { what: 'onBackupPurgeRequested', timeoutMs: 30000 });
    await eventually(async () => (await objectsUnder(ctx, `heycam/u/${uid}/${tree.backupId}/`)).length === 0, { what: 'Storage purge' });
    assert.equal((await data(ctx, `purges/${uid}-${tree.backupId}`)).account, false);
  });
});

describe('onRecordWritten on the emulator', () => {
  t('keeps unrefSince in step with the live records that list each blob', async () => {
    const uid = 'alice0000000000000000000001';
    const [b1, b2] = [uuid(), uuid()];
    const since = ctx.Timestamp.fromMillis(Date.now() - 60_000);
    await seedTree(ctx, uid, { blobs: [{ bid: b1, unrefSince: since }, { bid: b2, unrefSince: since }], objects: false });
    const db = client(env, uid);
    const blob = (bid) => data(ctx, `heycam_users/${uid}/blobs/${bid}`);
    const rid = hex32();

    await push(db, uid, rid, (seq) => record(seq, { b: [b1] }), [b1]);
    await eventually(async () => (await blob(b1)).unrefSince === null, { what: 'b1 referenced' });

    await push(db, uid, rid, (seq) => record(seq, { b: [b2] }), [b2]);              // a retake: new source blob
    await eventually(async () => (await blob(b2)).unrefSince === null && (await blob(b1)).unrefSince !== null,
      { what: 'b2 referenced, b1 released' });
    assert.ok(Date.now() - (await blob(b1)).unrefSince.toMillis() < 60_000);

    await push(db, uid, rid, (seq) => tombstone(seq));                              // page deleted
    await eventually(async () => (await blob(b2)).unrefSince !== null, { what: 'b2 released by the tombstone' });
  });
});
