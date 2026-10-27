// §7.1 / §13.3: request.auth.token.auth_time is visible to Firestore rules. Proven with a real ID token from the
// Auth emulator (not a hand-made mock token), signed in with email and password like a heycam email user.
import assert from 'node:assert/strict';
import { after, before, describe, it } from 'node:test';
import { assertFails, assertSucceeds } from '@firebase/rules-unit-testing';
import { deleteApp, initializeApp } from 'firebase/app';
import { connectAuthEmulator, createUserWithEmailAndPassword, getAuth, signOut } from 'firebase/auth';
import { connectFirestoreEmulator, doc, getFirestore, serverTimestamp, setDoc } from 'firebase/firestore';
import { PROJECT, bytes, rulesEnv, seedBackup, seedConfig } from '../helpers.js';

const AUTH = process.env.FIREBASE_AUTH_EMULATOR_HOST;
const [FS_HOST, FS_PORT] = (process.env.FIRESTORE_EMULATOR_HOST ?? ':').split(':');

let env;
let app;
before(async () => {
  env = await rulesEnv();
  await env.clearFirestore();
  await seedConfig(env);
  await fetch(`http://${AUTH}/emulator/v1/projects/${PROJECT}/accounts`, { method: 'DELETE' });
  app = initializeApp({ apiKey: 'demo-api-key', projectId: PROJECT }, 'auth-time');
  connectAuthEmulator(getAuth(app), `http://${AUTH}`, { disableWarnings: true });
  connectFirestoreEmulator(getFirestore(app), FS_HOST, Number(FS_PORT));
});
after(async () => {
  await signOut(getAuth(app));
  await deleteApp(app);
  await env.cleanup();
});

async function markVerified(uid) {
  const res = await fetch(`http://${AUTH}/identitytoolkit.googleapis.com/v1/projects/${PROJECT}/accounts:update`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Authorization: 'Bearer owner' },
    body: JSON.stringify({ localId: uid, emailVerified: true }),
  });
  assert.equal(res.status, 200, await res.text());
}

describe('auth_time in rules, with an Auth emulator token', () => {
  it('a fresh sign-in may request a purge and rotate the key', async () => {
    const auth = getAuth(app);
    const { user } = await createUserWithEmailAndPassword(auth, 'reviewer@example.com', 'a long test password 1');
    await markVerified(user.uid);
    const token = await user.getIdTokenResult(true);
    assert.equal(token.claims.email_verified, true);
    assert.equal(typeof token.claims.auth_time, 'number', `claims: ${JSON.stringify(token.claims)}`);
    assert.ok(Math.abs(token.claims.auth_time * 1000 - Date.now()) < 60_000);

    const { backupId } = await seedBackup(env, user.uid);
    const db = getFirestore(app);
    await assertSucceeds(setDoc(doc(db, `heycam_users/${user.uid}/keys/recovery`), {
      wrapped: bytes(600, 2), epoch: 2, kdf: 'hkdf-sha256-v1', createdAt: serverTimestamp(), backupId, commit: bytes(32, 2),
    }));
    await assertSucceeds(setDoc(doc(db, `heycam_users/${user.uid}/meta/purge`), { requestedAt: serverTimestamp() }));
  });

  it('the same requests with a token signed in 6 minutes ago are denied', async () => {
    const uid = 'stale00000000000000000000003';
    const { backupId } = await seedBackup(env, uid);
    const db = env.authenticatedContext(uid, {
      email_verified: true, auth_time: Math.floor(Date.now() / 1000) - 360, iat: Math.floor(Date.now() / 1000) - 10,
    }).firestore();
    await assertFails(setDoc(doc(db, `heycam_users/${uid}/keys/recovery`), {
      wrapped: bytes(600, 2), epoch: 2, kdf: 'hkdf-sha256-v1', createdAt: serverTimestamp(), backupId, commit: bytes(32, 2),
    }));
    await assertFails(setDoc(doc(db, `heycam_users/${uid}/meta/purge`), { requestedAt: serverTimestamp() }));
  });
});
