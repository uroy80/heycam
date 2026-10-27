// Deleting a backup or a whole account's data (design §7.3, §8.3). Used by onAuthUserDeleted,
// onBackupPurgeRequested, the maintenance re-runs and orphan sweep, and the owner's admin scripts.
//
// ctx: { db, bucket, FieldValue, log } (see context.js).
import { HEX32, backupPrefix, isUid, short, userPrefix } from './ids.js';
import { deletePrefix } from './storage.js';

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
  if (!isUid(uid)) throw new Error(`not a uid: ${JSON.stringify(uid)}`);
  const userRef = db.doc(`heycam_users/${uid}`);
  // 1. Stop every client write first: the rules deny writes while `purging` is set (§7.1, §7.2).
  const found = await db.runTransaction(async (tx) => {
    if (!account && requestedAt !== null) {
      const req = await tx.get(userRef.collection('meta').doc('purge'));
      const at = req.exists ? req.get('requestedAt') : undefined;
      if (!at || typeof at.isEqual !== 'function' || !at.isEqual(requestedAt)) return null;
    }
    const user = await tx.get(userRef);
    if (!user.exists) return account ? { backupId: null } : null;
    tx.update(userRef, { purging: true });
    return { backupId: user.get('backupId') ?? null };
  });
  if (found === null) {
    log.info('purge skipped', { uid: short(uid), account });
    return null;
  }
  const { backupId } = found;
  const validBackup = typeof backupId === 'string' && HEX32.test(backupId);
  // 2. Record it, so maintenance repeats the deletes at least 2 h later (uploads that started before step 1,
  //    writes made with an ID token that was still valid).
  if (account || validBackup) {
    await db.doc(`purges/${uid}-${account ? 'all' : backupId}`)
      .set({ uid, backupId, account, at: FieldValue.serverTimestamp() });
  }
  // 3. Firestore, then Storage. Every Storage object lives under its backupId, so a later backup is untouched.
  await db.recursiveDelete(userRef);
  let objects = 0;
  if (account) objects = await deletePrefix(bucket, userPrefix(uid));
  else if (validBackup) objects = await deletePrefix(bucket, backupPrefix(uid, backupId));
  else log.error('purge: user doc had no valid backupId; Storage left to the orphan sweep', { uid: short(uid) });
  if (account) await db.doc(`entitlements/${uid}`).delete();
  log.info('purged', { uid: short(uid), account, objects });
  return { backupId };
}
