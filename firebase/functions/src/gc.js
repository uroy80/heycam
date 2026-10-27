// Blob GC, hourly (design §5.5 step 4, §7.3). Only blobs that no live record has referenced for 14 days are
// deleted, in two phases, so a crash between them leaves state "gc" for the next run to finish. Clients never
// delete blobs or lower usage; this is the only place that does both.
//
// ctx: { db, bucket, FieldValue, Timestamp, log }.
import { DAY, HEX32, blobObject, heycamUidOf, inParallel, redact, short } from './ids.js';
import { deleteObject } from './storage.js';

export const GC_GRACE_MS = 14 * DAY;
const PAGE = 500;

/** heycam_users/{uid} as GC needs it, read once per run. */
export function userCache(ctx) {
  const cache = new Map();
  return async (uid) => {
    if (!cache.has(uid)) {
      const snap = await ctx.db.doc(`heycam_users/${uid}`).get();
      const backupId = snap.exists ? snap.get('backupId') : null;
      cache.set(uid, snap.exists && !snap.get('purging') && HEX32.test(backupId ?? '') ? { backupId } : null);
    }
    return cache.get(uid);
  };
}

/** Phase 2 of GC: deletes the blob doc in state "gc" and lowers usage by its size, never below 0. */
export async function finishGc(ctx, blobRef) {
  const usageRef = blobRef.parent.parent.collection('meta').doc('usage');
  return ctx.db.runTransaction(async (tx) => {
    const blob = await tx.get(blobRef);
    if (!blob.exists || blob.get('state') !== 'gc') return false;
    const usage = await tx.get(usageRef);
    tx.delete(blobRef);
    // update, never set: a purged account's usage doc must not come back. Maintenance reconciles the rest.
    if (usage.exists) {
      const size = Number(blob.get('size')) || 0;
      tx.update(usageRef, { usedBytes: Math.max(0, (Number(usage.get('usedBytes')) || 0) - size) });
    }
    return true;
  });
}

/**
 * Phase 1 of GC: re-checks the blob inside a transaction and sets state "gc" only if it is still unreferenced
 * since before `cutoffMs` and no record stamped refAt after that. A client push that stamps refAt conflicts with
 * this transaction, and the rules deny refAt on a "gc" blob, so a blob can never be collected as it starts being
 * used. Returns true when the blob is now (or already was) in state "gc".
 */
export async function markForGc(ctx, blobRef, cutoffMs) {
  const { db, FieldValue } = ctx;
  const records = blobRef.parent.parent.collection('records');
  return db.runTransaction(async (tx) => {
    const blob = await tx.get(blobRef);
    if (!blob.exists) return false;
    if (blob.get('state') === 'gc') return true;
    const unrefSince = blob.get('unrefSince') ?? null;
    if (unrefSince === null || unrefSince.toMillis() >= cutoffMs) return false;
    if (!(await tx.get(records.where('b', 'array-contains', blobRef.id).limit(1))).empty) {
      tx.update(blobRef, { unrefSince: null });                           // a trigger was missed: heal it
      return false;
    }
    const refAt = blob.get('refAt') ?? null;
    if (refAt !== null && refAt.toMillis() >= unrefSince.toMillis()) {
      tx.update(blobRef, { unrefSince: FieldValue.serverTimestamp() });  // used after unrefSince: restart grace
      return false;
    }
    tx.update(blobRef, { state: 'gc' });
    return true;
  });
}

/** Deletes a "bad" blob's object and returns the doc to "up", so any phone holding the file re-uploads it (§5.8). */
export async function resetBadBlob(ctx, blobRef, backupId) {
  const uid = heycamUidOf(blobRef);
  await deleteObject(ctx.bucket, blobObject(uid, backupId, blobRef.id));
  return ctx.db.runTransaction(async (tx) => {
    const blob = await tx.get(blobRef);
    if (!blob.exists || blob.get('state') !== 'bad') return false;
    tx.update(blobRef, { state: 'up' });
    return true;
  });
}

/** Both phases for one candidate. */
export async function collectBlob(ctx, blobRef, backupId, cutoffMs) {
  if (!(await markForGc(ctx, blobRef, cutoffMs))) return false;
  await deleteObject(ctx.bucket, blobObject(heycamUidOf(blobRef), backupId, blobRef.id));
  return finishGc(ctx, blobRef);
}

/**
 * Pages through `query` (≤ 500 docs a page) until it is exhausted or the deadline passes. Docs of one user are
 * handled one after another (they share the usage doc); different users in parallel.
 */
async function eachBlob(ctx, query, deadline, users, fn, stats) {
  let last = null;
  while (Date.now() < deadline) {
    const page = await (last ? query.startAfter(last) : query).limit(PAGE).get();
    const byUser = new Map();
    for (const doc of page.docs) {
      const uid = heycamUidOf(doc.ref);
      if (uid === null) continue;                     // another app's "blobs" collection
      if (!byUser.has(uid)) byUser.set(uid, []);
      byUser.get(uid).push(doc);
    }
    await inParallel([...byUser.entries()], 8, async ([uid, docs]) => {
      const user = await users(uid);
      for (const doc of docs) {
        if (Date.now() >= deadline) return;
        if (user === null) {                          // missing, purging or broken: the purge and maintenance own it
          stats.skipped += 1;
          continue;
        }
        try {
          if (await fn(doc, user)) stats.done += 1;
          else stats.kept += 1;
        } catch (e) {
          stats.errors += 1;
          ctx.log.warn('gc: blob failed', { uid: short(uid), error: redact(e?.message ?? e) });
        }
      }
    });
    if (Date.now() >= deadline) return false;
    if (page.size < PAGE) return true;
    last = page.docs[page.docs.length - 1];
  }
  return false;
}

/**
 * One scheduled run: finish crashed collections, reset "bad" blobs, collect unreferenced ones, then record the
 * backlog. Stops starting new work at `budgetMs` (400 s of the function's 540 s).
 */
export async function runGc(ctx, { now = Date.now(), budgetMs = 400_000 } = {}) {
  const { db, Timestamp, FieldValue, log } = ctx;
  const deadline = Date.now() + budgetMs;
  const cutoffMs = now - GC_GRACE_MS;
  const users = userCache(ctx);
  const blobs = db.collectionGroup('blobs');
  const result = {};

  // 1. Finish GC left in state "gc" by a crash between the phases.
  let stats = { done: 0, kept: 0, skipped: 0, errors: 0 };
  await eachBlob(ctx, blobs.where('state', '==', 'gc'), deadline, users, async (doc, user) => {
    await deleteObject(ctx.bucket, blobObject(heycamUidOf(doc.ref), user.backupId, doc.id));
    return finishGc(ctx, doc.ref);
  }, stats);
  result.finished = stats;

  // 2. Objects a phone could not decrypt: delete the object, back to "up".
  stats = { done: 0, kept: 0, skipped: 0, errors: 0 };
  await eachBlob(ctx, blobs.where('state', '==', 'bad'), deadline, users,
    (doc, user) => resetBadBlob(ctx, doc.ref, user.backupId), stats);
  result.reset = stats;

  // 3. Unreferenced for 14 days.
  stats = { done: 0, kept: 0, skipped: 0, errors: 0 };
  const complete = await eachBlob(ctx, blobs.where('unrefSince', '<', Timestamp.fromMillis(cutoffMs)), deadline, users,
    (doc, user) => collectBlob(ctx, doc.ref, user.backupId, cutoffMs), stats);
  result.collected = stats;

  // 4. Backlog: an alert on this log line catches a GC that falls behind (§7.3).
  const backlog = (await blobs.where('unrefSince', '<', Timestamp.fromMillis(cutoffMs)).count().get()).data().count;
  await db.doc('ops/maintenance').set({ gcBacklog: backlog, gcLastRun: FieldValue.serverTimestamp() }, { merge: true });
  log.info('gcBacklog', { n: backlog });
  log.info('gc', { ...result, complete });
  return { ...result, backlog, complete };
}
