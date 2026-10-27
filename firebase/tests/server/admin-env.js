// The server code under test (../../functions/src), wired to the emulators with the functions' own firebase-admin.
import { randomBytes, randomUUID } from 'node:crypto';
import { adminContext } from '../../functions/src/context.js';
import { BUCKET, PROJECT } from '../helpers.js';

// Without credentials, the Google client libraries probe for a GCE metadata server (seconds of timeouts).
process.env.METADATA_SERVER_DETECTION ??= 'none';

const FIRESTORE = process.env.FIRESTORE_EMULATOR_HOST;
const AUTH = process.env.FIREBASE_AUTH_EMULATOR_HOST;

/** ctx for purge.js, gc.js, maintenance.js and refs.js, with every log line kept in `logs`. */
export function serverContext() {
  const logs = [];
  const log = {
    info: (message, data) => logs.push({ level: 'info', message, data }),
    warn: (message, data) => logs.push({ level: 'warn', message, data }),
    error: (message, data) => logs.push({ level: 'error', message, data }),
  };
  return { ctx: adminContext(log, { projectId: PROJECT, storageBucket: BUCKET }), logs };
}

/** Empties Firestore, Storage and Auth. */
export async function clearAll(ctx) {
  const res = await fetch(`http://${FIRESTORE}/emulator/v1/projects/${PROJECT}/databases/(default)/documents`, { method: 'DELETE' });
  if (!res.ok) throw new Error(await res.text());
  const [files] = await ctx.bucket.getFiles();
  await Promise.all(files.map((f) => f.delete()));
  await fetch(`http://${AUTH}/emulator/v1/projects/${PROJECT}/accounts`, { method: 'DELETE' });
}

export const hex = () => randomBytes(16).toString('hex');
export const uuid = () => randomUUID();
export const DAY = 24 * 60 * 60 * 1000;

export async function putObject(ctx, name, size = 10) {
  await ctx.bucket.file(name).save(Buffer.alloc(size, 5), { contentType: 'application/octet-stream', resumable: false });
}
export async function exists(ctx, name) { return (await ctx.bucket.file(name).exists())[0]; }
export async function objectsUnder(ctx, prefix) {
  const [files] = await ctx.bucket.getFiles({ prefix });
  return files.map((f) => f.name).sort();
}
export async function docExists(ctx, path) { return (await ctx.db.doc(path).get()).exists; }
export async function data(ctx, path) { return (await ctx.db.doc(path).get()).data(); }

/**
 * A complete backup written with the Admin SDK: user doc, usage, keys, devices, and the given blobs (with their
 * objects) and records. Times default to now; pass Timestamps to age them.
 */
export async function seedTree(ctx, uid, {
  backupId = hex(), seq = 0, user = {}, usedBytes, devices = [{}], blobs = [], records = [], objects = true,
} = {}) {
  const { db, Timestamp } = ctx;
  const now = Timestamp.now();
  const batch = db.bulkWriter();
  const base = `heycam_users/${uid}`;
  batch.set(db.doc(base), {
    v: 1, seq, compactedBelow: 0, deviceCount: devices.length, createdAt: now, backupId, ...user,
  });
  const total = blobs.reduce((n, b) => n + (b.size ?? 100), 0);
  batch.set(db.doc(`${base}/meta/usage`), { usedBytes: usedBytes ?? total });
  batch.set(db.doc(`${base}/keys/recovery`), {
    wrapped: Buffer.alloc(600, 1), epoch: 1, kdf: 'hkdf-sha256-v1', createdAt: now, backupId, commit: Buffer.alloc(32, 2),
  });
  const deviceIds = [];
  for (const d of devices) {
    const id = d.id ?? hex();
    deviceIds.push(id);
    batch.set(db.doc(`${base}/devices/${id}`), {
      createdAt: now, seenAt: d.seenAt ?? now, ackedSeq: 0, epoch: 1, ac: d.ac ?? true, ct: Buffer.alloc(40, 3),
    });
  }
  const bids = [];
  for (const b of blobs) {
    const bid = b.bid ?? uuid();
    bids.push(bid);
    batch.set(db.doc(`${base}/blobs/${bid}`), {
      size: b.size ?? 100, state: b.state ?? 'ok', createdAt: b.createdAt ?? now,
      unrefSince: b.unrefSince === undefined ? null : b.unrefSince, refAt: b.refAt ?? null, md5: b.md5 ?? 'A'.repeat(22) + '==',
    });
  }
  const rids = [];
  for (const r of records) {
    const rid = r.rid ?? hex();
    rids.push(rid);
    const rec = { seq: r.seq ?? 1, del: r.del ?? false, kv: 1, t: r.t ?? now, ct: Buffer.alloc(r.del ? 50 : 200, 4) };
    if (r.b) rec.b = r.b;
    batch.set(db.doc(`${base}/records/${rid}`), rec);
  }
  await batch.close();
  if (objects) {
    for (const [i, bid] of bids.entries()) {
      if (blobs[i].object !== false) await putObject(ctx, `heycam/u/${uid}/${backupId}/b/${bid}`, blobs[i].size ?? 100);
    }
  }
  return { backupId, bids, rids, deviceIds };
}
