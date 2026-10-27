// Daily maintenance (design §5.7, §7.3): tombstone compaction, purge re-runs, and a slice of users reconciled
// (usage, devices, the record cap) and swept for orphans in Firestore and Storage. Each step is capped, and the
// slice continues from ops/maintenance.usersCursor, so a full cycle over every user takes at most 6 days.
//
// ctx: { db, bucket, auth, FieldValue, Timestamp, AggregateField, log }.
import { DAY, HEX32, HOUR, backupPrefix, heycamUidOf, inParallel, isUid, redact, short, userPrefix } from './ids.js';
import { purgeTree, purgeUser } from './purge.js';
import { deletePrefix, listPrefixes } from './storage.js';

export const COMPACT_AFTER_MS = 180 * DAY;
export const PURGE_RERUN_AFTER_MS = 2 * HOUR;
export const DEVICE_STALE_MS = 180 * DAY;
export const MAX_RECORDS = 60_000;

/** Whether `uid` still has an Auth account. */
export async function authUserExists(ctx, uid) {
  try {
    await ctx.auth.getUser(uid);
    return true;
  } catch (e) {
    if (e.code === 'auth/user-not-found') return false;
    throw e;
  }
}

/** The uids among `uids` with no Auth account, looked up 100 at a time. */
export async function missingAuthUsers(ctx, uids) {
  const missing = new Set();
  const valid = uids.filter(isUid);
  for (let i = 0; i < valid.length; i += 100) {
    const { notFound } = await ctx.auth.getUsers(valid.slice(i, i + 100).map((uid) => ({ uid })));
    for (const id of notFound) missing.add(id.uid);
  }
  return missing;
}

/**
 * The orphan sweeps only catch the rare deletion whose trigger failed. Many "missing" accounts at once point to a
 * broken lookup (wrong project, an Auth outage), so the sweep deletes nothing for missing accounts that run.
 */
export function plausiblyMissing(ctx, missing, total, what) {
  if (missing.size <= Math.max(25, total / 10)) return missing;
  ctx.log.error(`${what}: ${missing.size} of ${total} uids have no Auth account; deleting none of them this run`);
  return new Set();
}

/**
 * 1. Deletes tombstones older than 180 days (at most `limit` a run). compactedBelow is raised first, so a phone
 * behind it runs a full reconcile (§5.7) and never misses a delete, even if this run stops halfway.
 */
export async function compactTombstones(ctx, { now = Date.now(), limit = 5000 } = {}) {
  const { db, Timestamp, log } = ctx;
  const snap = await db.collectionGroup('records')
    .where('del', '==', true).where('t', '<', Timestamp.fromMillis(now - COMPACT_AFTER_MS)).limit(limit).get();
  const byUser = new Map();
  for (const doc of snap.docs) {
    const uid = heycamUidOf(doc.ref);
    if (uid === null) continue;
    if (!byUser.has(uid)) byUser.set(uid, []);
    byUser.get(uid).push(doc);
  }
  let deleted = 0;
  for (const [uid, docs] of byUser) {
    const userRef = db.doc(`heycam_users/${uid}`);
    const maxSeq = Math.max(...docs.map((d) => Number(d.get('seq')) || 0));
    const live = await db.runTransaction(async (tx) => {
      const user = await tx.get(userRef);
      if (!user.exists || user.get('purging')) return false;
      if (maxSeq > (Number(user.get('compactedBelow')) || 0)) tx.update(userRef, { compactedBelow: maxSeq });
      return true;
    });
    if (!live) continue;
    const writer = db.bulkWriter();
    // A tombstone never changes (the rules deny it); the precondition only guards against an owner's restore.
    const settled = Promise.allSettled(docs.map((d) => writer.delete(d.ref, { lastUpdateTime: d.updateTime })));
    await writer.close();
    const results = await settled;
    const ok = results.filter((r) => r.status === 'fulfilled').length;
    deleted += ok;
    if (ok < docs.length) log.warn('compaction: some tombstones changed and were kept', { uid: short(uid), kept: docs.length - ok });
  }
  return { users: byUser.size, deleted };
}

/**
 * 2. Repeats every purge recorded at least 2 hours ago, then forgets it. Catches Storage uploads that finished
 * after the purge and writes made with an ID token that was still valid (design §7.3).
 */
export async function rerunPurges(ctx, { now = Date.now(), deadline = Infinity, limit = 200 } = {}) {
  const { db, bucket, Timestamp, log } = ctx;
  const snap = await db.collection('purges').where('at', '<', Timestamp.fromMillis(now - PURGE_RERUN_AFTER_MS)).limit(limit).get();
  let done = 0;
  let failed = 0;
  for (const doc of snap.docs) {
    if (Date.now() >= deadline) break;
    const { uid, backupId, account } = doc.data();
    try {
      if (!isUid(uid)) {
        log.error('purge re-run: bad uid, record dropped', { id: doc.id.slice(0, 6) });
      } else if (account) {
        if (await authUserExists(ctx, uid)) {
          log.warn('purge re-run: the account exists again; data left alone', { uid: short(uid) });
        } else {
          await purgeTree(ctx, uid, () => true);
          await deletePrefix(bucket, userPrefix(uid));
          await db.doc(`entitlements/${uid}`).delete();
        }
      } else if (HEX32.test(backupId ?? '')) {
        // A user doc with a different backupId is a new backup, and so is one created while this runs: both stay.
        await purgeTree(ctx, uid, (user) => user.get('backupId') === backupId);
        await deletePrefix(bucket, backupPrefix(uid, backupId));
      }
      await doc.ref.delete();
      done += 1;
    } catch (e) {
      failed += 1;
      log.warn('purge re-run failed; retried tomorrow', { uid: short(uid), error: redact(e?.message ?? e) });
    }
  }
  return { done, failed };
}

/** usedBytes = the sum of every blob doc's size (up, ok, bad, and gc until GC's own decrement), in one transaction. */
export async function reconcileUsage(ctx, userRef) {
  const { db, AggregateField } = ctx;
  const usageRef = userRef.collection('meta').doc('usage');
  const sum = userRef.collection('blobs').aggregate({ used: AggregateField.sum('size') });
  return db.runTransaction(async (tx) => {
    const usage = await tx.get(usageRef);
    const used = Math.max(0, Number((await tx.get(sum)).data().used) || 0);
    if (!usage.exists) return null;                       // never re-create it (a purge may be under way)
    if (usage.get('usedBytes') !== used) tx.update(usageRef, { usedBytes: used });
    return used;
  });
}

/** deviceCount = the number of device docs, after deleting phones not seen for 180 days. */
export async function reconcileDevices(ctx, userRef, { now = Date.now() } = {}) {
  const { db, Timestamp } = ctx;
  const devices = userRef.collection('devices');
  const stale = devices.where('seenAt', '<', Timestamp.fromMillis(now - DEVICE_STALE_MS)).limit(100);
  return db.runTransaction(async (tx) => {
    const user = await tx.get(userRef);
    const count = (await tx.get(devices.count())).data().count;
    const old = await tx.get(stale);
    if (!user.exists || user.get('purging')) return null;
    for (const d of old.docs) tx.delete(d.ref);
    const deviceCount = Math.max(0, count - old.size);
    if (user.get('deviceCount') !== deviceCount) tx.update(userRef, { deviceCount });
    return { deviceCount, removed: old.size };
  });
}

/** Usage, devices and the record cap for one user whose Auth account exists. */
export async function reconcileUser(ctx, uid, { now = Date.now(), maxRecords = MAX_RECORDS } = {}) {
  const { db, log } = ctx;
  const userRef = db.doc(`heycam_users/${uid}`);
  const user = await userRef.get();
  if (!user.exists) {
    // Subcollections under a missing parent doc. A recorded purge owns them until its re-run; else delete them, but
    // only while the doc stays missing (a backup started meanwhile keeps everything).
    const covered = !(await db.collection('purges').where('uid', '==', uid).limit(1).get()).empty;
    if (covered) return { orphan: true, deleted: false };
    const deleted = await purgeTree(ctx, uid, () => false);
    if (deleted) log.info('orphan subcollections deleted', { uid: short(uid) });
    return { orphan: true, deleted };
  }
  if (user.get('purging')) return { purging: true };
  const usedBytes = await reconcileUsage(ctx, userRef);
  const devices = await reconcileDevices(ctx, userRef, { now });
  const records = (await userRef.collection('records').count().get()).data().count;
  let frozen = false;
  if (records > maxRecords) {
    frozen = await db.runTransaction(async (tx) => {
      const u = await tx.get(userRef);
      if (!u.exists || u.get('purging') || u.get('frozen')) return false;
      tx.update(userRef, { frozen: true });
      return true;
    });
    if (frozen) log.warn('frozen: too many records', { uid: short(uid), records });
  }
  return { usedBytes, devices, records, frozen };
}

/**
 * 5. Storage objects of uids in (lower, upper] (upper null = no end): a uid with no Auth account or no user doc
 * loses its whole prefix (a backup's user doc is always created before its files); otherwise every backupId
 * prefix but the live one is deleted. A uid that fails is counted and retried in the next cycle.
 */
export async function sweepStorage(ctx, { lower = '', upper = null, deadline = Infinity } = {}) {
  const { db, bucket, log } = ctx;
  const root = 'heycam/u/';
  const uids = (await listPrefixes(bucket, root)).map((p) => p.slice(root.length, -1))
    .filter((uid) => isUid(uid) && uid > lower && (upper === null || uid <= upper));
  const noAccount = plausiblyMissing(ctx, await missingAuthUsers(ctx, uids), uids.length, 'storage sweep');
  let users = 0;
  let backups = 0;
  let failed = 0;
  for (const uid of uids) {
    if (Date.now() >= deadline) break;
    try {
      const user = await db.doc(`heycam_users/${uid}`).get();
      if (noAccount.has(uid) || !user.exists) {
        await deletePrefix(bucket, userPrefix(uid));
        users += 1;
        continue;
      }
      if (user.get('purging')) continue;
      const live = user.get('backupId');
      for (const p of await listPrefixes(bucket, userPrefix(uid))) {
        const backupId = p.slice(userPrefix(uid).length, -1);
        if (backupId === live) continue;
        if (!HEX32.test(backupId)) {
          log.warn('storage sweep: unexpected folder left alone', { uid: short(uid) });
          continue;
        }
        await deletePrefix(bucket, backupPrefix(uid, backupId));
        backups += 1;
      }
    } catch (e) {
      failed += 1;
      log.warn('storage sweep failed; retried next cycle', { uid: short(uid), error: redact(e?.message ?? e) });
    }
  }
  return { users, backups, failed };
}

/**
 * 3–5. One slice of users after `cursor`: max(minSlice, ceil(n / 6)) of them, in uid order, including missing
 * parent docs that still hold subcollections (listDocuments returns those). Users without an Auth account are
 * purged (the orphan sweep); the rest are reconciled. Then Storage is swept over the same uid range.
 * Returns the cursor for the next run ('' after the last user).
 */
export async function reconcileSlice(ctx, {
  now = Date.now(), cursor = '', minSlice = 1500, deadline = Infinity, maxRecords = MAX_RECORDS,
} = {}) {
  const { db, log } = ctx;
  const ids = (await db.collection('heycam_users').listDocuments()).map((r) => r.id).sort();
  const size = Math.max(minSlice, Math.ceil(ids.length / 6));
  let start = ids.findIndex((id) => id > cursor);
  const lower = start === -1 ? '' : cursor;               // past the last uid: start again from the beginning
  if (start === -1) start = 0;
  const slice = ids.slice(start, start + size);
  const missing = plausiblyMissing(ctx, await missingAuthUsers(ctx, slice), slice.length, 'orphan sweep');
  const stats = { users: 0, orphans: 0, purged: 0, frozen: 0, failed: 0 };
  let reached = lower;                                    // every uid up to here is done
  let complete = true;
  for (let i = 0; i < slice.length; i += 8) {
    if (Date.now() >= deadline) {
      complete = false;
      break;
    }
    const chunk = slice.slice(i, i + 8);
    await inParallel(chunk, 8, async (uid) => {
      try {
        if (!isUid(uid)) return;
        if (missing.has(uid)) {
          await purgeUser(ctx, uid, { account: true });     // 4. orphan sweep
          stats.purged += 1;
          return;
        }
        const r = await reconcileUser(ctx, uid, { now, maxRecords });
        stats.users += 1;
        if (r.orphan) stats.orphans += 1;
        if (r.frozen) stats.frozen += 1;
      } catch (e) {
        stats.failed += 1;
        log.warn('reconcile failed; retried next cycle', { uid: short(uid), error: redact(e?.message ?? e) });
      }
    });
    reached = chunk[chunk.length - 1];
  }
  const atEnd = complete && start + size >= ids.length;
  const upper = atEnd ? null : reached;
  let storage = null;
  if (Date.now() < deadline) {
    try {
      storage = await sweepStorage(ctx, { lower, upper, deadline });
    } catch (e) {
      // The Firestore part is done, so the cursor still moves on; runMaintenance reports the failed sweep.
      log.error('storage sweep failed', { error: redact(e?.stack ?? e) });
      storage = { error: true };
    }
  }
  return { nextCursor: atEnd ? '' : reached, lower, upper, ...stats, storage };
}

/** One scheduled run. `budgetMs` keeps it inside the 540 s timeout. */
export async function runMaintenance(ctx, {
  now = Date.now(), budgetMs = 450_000, minSlice = 1500, maxRecords = MAX_RECORDS,
} = {}) {
  const { db, FieldValue, log } = ctx;
  const deadline = Date.now() + budgetMs;
  const opsRef = db.doc('ops/maintenance');
  const ops = (await opsRef.get()).data() ?? {};
  const result = {};
  const errors = [];
  const step = async (name, fn) => {
    try {
      result[name] = await fn();
    } catch (e) {
      errors.push(name);
      log.error(`maintenance: ${name} failed`, { error: redact(e?.stack ?? e) });
    }
  };
  await step('compaction', () => compactTombstones(ctx, { now }));
  await step('purges', () => rerunPurges(ctx, { now, deadline }));
  await step('slice', () => reconcileSlice(ctx, { now, cursor: ops.usersCursor ?? '', minSlice, deadline, maxRecords }));
  if (result.slice?.storage?.error) errors.push('storage sweep');
  const update = { lastRun: FieldValue.serverTimestamp() };
  if (result.slice) update.usersCursor = result.slice.nextCursor;
  await opsRef.set(update, { merge: true });
  // The slice bounds are uids: the log gets 6 characters of each, like every other line.
  const slice = result.slice && {
    ...result.slice, nextCursor: short(result.slice.nextCursor), lower: short(result.slice.lower),
    upper: result.slice.upper === null ? null : short(result.slice.upper),
  };
  log.info('maintenance', { ...result, slice, errors });
  if (errors.length) throw new Error(`maintenance steps failed: ${errors.join(', ')}`);
  return result;
}
