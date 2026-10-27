// The kill-switch rules (design §12.1): only a signed-in read of config/heycam survives; Storage is closed.
import { after, before, beforeEach, describe, it } from 'node:test';
import { assertFails, assertSucceeds } from '@firebase/rules-unit-testing';
import { collection, doc, getDoc, getDocs, runTransaction, serverTimestamp, setDoc, updateDoc } from 'firebase/firestore';
import { getBytes, ref, uploadBytes } from 'firebase/storage';
import { client, clientStorage, hex32, record, rulesEnv, seed, seedBackup, seedConfig } from '../helpers.js';

const ALICE = 'alice0000000000000000000001';

let env;
before(async () => {
  env = await rulesEnv({ firestore: 'firestore.rules.killswitch', storage: 'storage.rules.killswitch' });
});
after(async () => { await env.cleanup(); });
beforeEach(async () => {
  await env.clearFirestore();
  await seedConfig(env);
});

describe('kill-switch rules', () => {
  it('signed-in users still read config/heycam, so phones show "Paused" and not "unavailable"', async () => {
    await assertSucceeds(getDoc(doc(client(env, ALICE), 'config/heycam')));
    await assertSucceeds(getDoc(doc(client(env, ALICE, { verified: false }), 'config/heycam')));
    await assertFails(getDoc(doc(env.unauthenticatedContext().firestore(), 'config/heycam')));
    await assertFails(setDoc(doc(client(env, ALICE), 'config/heycam'), { syncEnabled: true }));
  });

  it('every other read and write is denied', async () => {
    const { deviceIds } = await seedBackup(env, ALICE, { seq: 3 });
    await seed(env, { [`entitlements/${ALICE}`]: { plan: 'free', quotaBytes: 1, maxDevices: 10, until: null, source: 'promo' } });
    const db = client(env, ALICE);
    await assertFails(getDoc(doc(db, `heycam_users/${ALICE}`)));
    await assertFails(getDoc(doc(db, `entitlements/${ALICE}`)));
    await assertFails(getDocs(collection(db, `heycam_users/${ALICE}/records`)));
    await assertFails(updateDoc(doc(db, `heycam_users/${ALICE}/devices/${deviceIds[0]}`), { seenAt: serverTimestamp() }));
    await assertFails(setDoc(doc(db, `heycam_users/${ALICE}/meta/purge`), { requestedAt: serverTimestamp() }));
    await assertFails(runTransaction(db, async (tx) => {
      tx.set(doc(db, `heycam_users/${ALICE}/records/${hex32()}`), record(4));
      tx.update(doc(db, `heycam_users/${ALICE}`), { seq: 4 });
    }));
  });

  it('Storage is closed', async () => {
    const s = clientStorage(env, ALICE);
    const bytes = new Uint8Array(100);
    const { backupId } = await seedBackup(env, ALICE);
    const path = `heycam/u/${ALICE}/${backupId}/b/${crypto.randomUUID()}`;
    await assertFails(uploadBytes(ref(s, path), bytes, { contentType: 'application/octet-stream' }));
    await assertFails(getBytes(ref(s, path)));
  });
});
