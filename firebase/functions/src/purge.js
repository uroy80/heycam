// Deleting a backup or a whole account's data (design §7.3, §8.3). Used by onAuthUserDeleted,
// onBackupPurgeRequested, the maintenance re-runs and orphan sweep, and the owner's admin scripts.
//
// ctx: { db, bucket, FieldValue, log } (see context.js).
import { HEX32, backupPrefix, isUid, short, userPrefix } from './ids.js';
import { deletePrefix } from './storage.js';

/**
 * Deletes everything under heycam_users/{uid}, then the doc itself. Callers hold the doc at `purging` (or no account
 * is left to write): the rules then deny every client write, and the create rule needs the doc absent, so no backup
 * can start there meanwhile. A failed delete throws before the doc goes, so the doc stays `purging` for the re-run
 * instead of leaving parentless leftovers.
 */
async function deleteTree(db, userRef) {
  for (const col of await userRef.listCollections()) await db.recursiveDelete(col);
  await userRef.delete();
}

/**
 * Deletes what a failed purge left under a missing heycam_users/{uid}: 400 documents per transaction, each of which
 * first checks that the doc is still missing. No phone can write under a missing user doc (and none deeper than one
 * level anywhere), so all of it is left over; but a phone may start a new backup at any moment, and the docs there
 * are then its own. Returns false if that happened.
 */
async function deleteUnderMissing(db, userRef) {
  const refs = [];
  for (const col of await userRef.listCollections()) refs.push(...(await col.listDocuments()));
  for (let i = 0; i < refs.length; i += 400) {
    const chunk = refs.slice(i, i + 400);
    const missing = await db.runTransaction(async (tx) => {
      if ((await tx.get(userRef)).exists) return false;
      for (const ref of chunk) tx.delete(ref);
      return true;
    });
    if (!missing) return false;
  }
  return true;
}

/**
 * The Firestore part of a purge, for the maintenance re-runs and the orphan sweep, which find the user doc as it is
 * now. A present doc is deleted only if `accept(user)` agrees, read in the transaction that sets `purging`; a missing
 * doc loses only what is under it, and only while it stays missing. Returns whether anything was deleted.
 */
export async function purgeTree(ctx, uid, accept) {
  const { db } = ctx;
  if (!isUid(uid)) throw new Error(`not a uid: ${JSON.stringify(short(uid))}`);
  const userRef = db.doc(`heycam_users/${uid}`);
  const state = await db.runTransaction(async (tx) => {
    const user = await tx.get(userRef);
    if (!user.exists) return 'missing';
    if (!accept(user)) return 'kept';
    if (!user.get('purging')) tx.update(userRef, { purging: true });
    return 'locked';
  });
  if (state === 'kept') return false;
  if (state === 'missing') return deleteUnderMissing(db, userRef);
  await deleteTree(db, userRef);
  return true;
}

/**
 * Purges `uid`'s heycam data.
 *
 * account: true   the Auth user is gone: delete heycam_users/{uid} (also a missing parent with subcollections),
 *                 every object under heycam/u/{uid}/, and entitlements/{uid}.
 * account: false  "Delete backup": delete the backup that meta/purge asked about, and only its Storage prefix,
 *                 so a newer backup of the same account is never touched. `requestedAt` must equal the request's
 *                 own field, so a late duplicate delivery (retry: true) cannot purge a backup created after it.
 *                 The owner's scripts pass requestedAt: null to purge whatever backup is there now.
 *
 * Returns { backupId } when something was purged, or null when there was nothing to do.
 */
export async function purgeUser(ctx, uid, { account, requestedAt = null }) {
  const { db, bucket, FieldValue, log } = ctx;
  if (!isUid(uid)) throw new Error(`not a uid: ${JSON.stringify(short(uid))}`);
  const userRef = db.doc(`heycam_users/${uid}`);
  // 1. Stop every client write first: the rules deny writes while `purging` is set (§7.1, §7.2).
  // 2. In the same commit, record the purge, so maintenance repeats the deletes at least 2 h later (uploads that
  //    started before step 1, writes made with an ID token that was still valid), and finishes a purge that stops
  //    anywhere after this point.
  const found = await db.runTransaction(async (tx) => {
    if (!account && requestedAt !== null) {
      const req = await tx.get(userRef.collection('meta').doc('purge'));
      const at = req.exists ? req.get('requestedAt') : undefined;
      if (!at || typeof at.isEqual !== 'function' || !at.isEqual(requestedAt)) return null;
    }
    const user = await tx.get(userRef);
    if (!user.exists && !account) return null;
    const backupId = user.exists ? user.get('backupId') ?? null : null;
    if (user.exists) tx.update(userRef, { purging: true });
    if (account || HEX32.test(backupId ?? '')) {
      tx.set(db.doc(`purges/${uid}-${account ? 'all' : backupId}`),
        { uid, backupId, account, at: FieldValue.serverTimestamp() });
    }
    return { backupId };
  });
  if (found === null) {
    log.info('purge skipped', { uid: short(uid), account });
    return null;
  }
  const { backupId } = found;
  const validBackup = typeof backupId === 'string' && HEX32.test(backupId);
  // 3. Firestore, then Storage. Every Storage object lives under its backupId, so a later backup is untouched.
  await deleteTree(db, userRef);
  let objects = 0;
  if (account) objects = await deletePrefix(bucket, userPrefix(uid));
  else if (validBackup) objects = await deletePrefix(bucket, backupPrefix(uid, backupId));
  else log.error('purge: user doc had no valid backupId; Storage left to the orphan sweep', { uid: short(uid) });
  if (account) await db.doc(`entitlements/${uid}`).delete();
  log.info('purged', { uid: short(uid), account, objects });
  return { backupId };
}
