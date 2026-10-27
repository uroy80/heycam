// Shared by the rules matrix and the server tests. Everything runs against the Local Emulator Suite started by
// `firebase emulators:exec` (see package.json and ../README.md), never against a real project.
import { createHash, randomBytes, randomUUID } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { initializeTestEnvironment } from '@firebase/rules-unit-testing';
import { Bytes, Timestamp, doc, serverTimestamp, setLogLevel, writeBatch } from 'firebase/firestore';

export const PROJECT = 'demo-heycam';
// The functions emulator gives the Admin SDK `<project>.appspot.com` as the default bucket; the tests use the same.
export const BUCKET = `${PROJECT}.appspot.com`;

// The matrix expects hundreds of denials; the SDK would log each one as a warning.
setLogLevel('silent');

export const rules = (file) => readFileSync(new URL(`../${file}`, import.meta.url), 'utf8');

export function hex32() { return randomBytes(16).toString('hex'); }
export function bid() { return randomUUID(); }
export function md5(bytes) { return createHash('md5').update(bytes).digest('base64'); }
export function bytes(n, fill = 7) { return Bytes.fromUint8Array(new Uint8Array(n).fill(fill)); }
export function ago(ms) { return Timestamp.fromMillis(Date.now() - ms); }

/** A rules test environment with the given rules files loaded into the Firestore and Storage emulators. */
export function rulesEnv({ firestore = 'firestore.rules', storage = 'storage.rules' } = {}) {
  return initializeTestEnvironment({
    projectId: PROJECT,
    firestore: { rules: rules(firestore) },
    storage: { rules: rules(storage) },
  });
}

/**
 * Claims for a mock ID token. The emulators accept unsigned tokens. rules-unit-testing defaults iat and auth_time
 * to 0 (1970), so every context here states its sign-in time.
 */
export function claims({ verified = true, signedInSecondsAgo = 0 } = {}) {
  const at = Math.floor(Date.now() / 1000) - signedInSecondsAgo;
  return { email_verified: verified, iat: at, auth_time: at, firebase: { sign_in_provider: 'password', identities: {} } };
}

export function client(env, uid, options) { return env.authenticatedContext(uid, claims(options)).firestore(); }
export function clientStorage(env, uid, options) {
  return env.authenticatedContext(uid, claims(options)).storage(`gs://${BUCKET}`);
}

/** Writes with the rules switched off, in one batch. `docs` maps a path to its data. */
export async function seed(env, docs) {
  await env.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    const batch = writeBatch(db);
    for (const [path, data] of Object.entries(docs)) batch.set(doc(db, path), data);
    await batch.commit();
  });
}

export async function seedConfig(env, { serverEpoch = 1, syncEnabled = true, minVersionCode = 1 } = {}) {
  await seed(env, { 'config/heycam': { syncEnabled, minVersionCode, serverEpoch } });
}

/**
 * A backup as the create transaction leaves it, plus whatever the test adds. Returns the ids used.
 * `user` overrides fields of the user doc (for example `{ purging: true }`).
 */
export async function seedBackup(env, uid, {
  backupId = hex32(), seq = 0, deviceIds = [hex32()], usedBytes = 0, user = {}, epoch = 1, extra = {},
} = {}) {
  const now = Timestamp.now();
  const docs = {
    [`heycam_users/${uid}`]: {
      v: 1, seq, compactedBelow: 0, deviceCount: deviceIds.length, createdAt: now, backupId, ...user,
    },
    [`heycam_users/${uid}/meta/usage`]: { usedBytes },
    [`heycam_users/${uid}/keys/recovery`]: {
      wrapped: bytes(600), epoch: 1, kdf: 'hkdf-sha256-v1', createdAt: now, backupId, commit: bytes(32),
    },
    ...extra,
  };
  for (const id of deviceIds) {
    docs[`heycam_users/${uid}/devices/${id}`] = {
      createdAt: now, seenAt: now, ackedSeq: 0, epoch, ac: true, ct: bytes(80),
    };
  }
  await seed(env, docs);
  return { backupId, deviceIds };
}

/** The writes of the create transaction (§5.10 step 3), on a client Firestore. */
export function createBackupWrites(db, uid, { backupId = hex32(), deviceId = hex32(), serverEpoch = 1 } = {}) {
  return {
    backupId,
    deviceId,
    user: [doc(db, `heycam_users/${uid}`), {
      v: 1, seq: 0, compactedBelow: 0, deviceCount: 1, createdAt: serverTimestamp(), backupId,
    }],
    usage: [doc(db, `heycam_users/${uid}/meta/usage`), { usedBytes: 0 }],
    device: [doc(db, `heycam_users/${uid}/devices/${deviceId}`), {
      createdAt: serverTimestamp(), seenAt: serverTimestamp(), ackedSeq: 0, epoch: serverEpoch, ac: true, ct: bytes(80),
    }],
    keys: [doc(db, `heycam_users/${uid}/keys/recovery`), {
      wrapped: bytes(600), epoch: 1, kdf: 'hkdf-sha256-v1', createdAt: serverTimestamp(), backupId, commit: bytes(32),
    }],
  };
}

/** A live record as a push writes it. */
export function record(seq, { b, ct = 400 } = {}) {
  const data = { seq, del: false, kv: 1, t: serverTimestamp(), ct: bytes(ct) };
  if (b !== undefined) data.b = b;
  return data;
}

export function tombstone(seq, { ct = 120 } = {}) {
  return { seq, del: true, kv: 1, t: serverTimestamp(), ct: bytes(ct) };
}

export function newBlob(size, md5Value = md5(Buffer.alloc(size, 7))) {
  return {
    size, state: 'up', createdAt: serverTimestamp(), unrefSince: serverTimestamp(), refAt: null, md5: md5Value,
  };
}

/** Polls `check` until it returns a truthy value, or fails after `timeoutMs`. */
export async function eventually(check, { timeoutMs = 20000, intervalMs = 200, what = 'condition' } = {}) {
  const until = Date.now() + timeoutMs;
  let last;
  for (;;) {
    try {
      last = await check();
      if (last) return last;
    } catch (e) {
      last = e;
    }
    if (Date.now() > until) throw new Error(`timed out waiting for ${what} (last: ${last})`);
    await new Promise((r) => setTimeout(r, intervalMs));
  }
}

/** The emulators running now, from the hub that `firebase emulators:exec` starts. */
export async function runningEmulators() {
  const hub = process.env.FIREBASE_EMULATOR_HUB;
  if (!hub) throw new Error('FIREBASE_EMULATOR_HUB is not set: run the tests through `firebase emulators:exec`');
  const res = await fetch(`http://${hub}/emulators`);
  return Object.keys(await res.json());
}
