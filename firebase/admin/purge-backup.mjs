#!/usr/bin/env node
// Deletes a backup without deleting the account, or finishes the purge of an account that is already gone
// (design §7.3, §8.3).
//
//   --email <address>       creates heycam_users/{uid}/meta/purge as Admin, as "Delete backup" in the app does;
//                           onBackupPurgeRequested deletes the backup. Waits up to 3 minutes for it.
//   --uid <uid> --account   for an Auth user that no longer exists: runs the same purge as onAuthUserDeleted, here.
import { purgeUser } from '../functions/src/purge.js';
import { args, confirm, connect, exit, resolveUid, run, short, waitFor } from './lib.mjs';

const USAGE = `Usage: node admin/purge-backup.mjs --project <prod|dev|id> --email <address> [--yes] [--no-wait]
       node admin/purge-backup.mjs --project <prod|dev|id> --uid <uid> --account [--yes]`;

run(async () => {
  const values = args({
    email: { type: 'string' }, uid: { type: 'string' }, account: { type: 'boolean' }, 'no-wait': { type: 'boolean' },
  }, USAGE);
  const ctx = connect(values);

  if (values.account) {
    if (!values.uid || values.email) exit(USAGE);
    const { user } = await resolveUid(ctx, values, { allowMissing: true });
    if (user) exit(`${values.uid} still has an account. Delete the account instead (delete-by-email.mjs).`);
    await confirm(`Purge every heycam file and record of ${values.uid}?`, values, 'purge');
    await purgeUser(ctx, values.uid, { account: true });
    console.log(`Purged ${short(values.uid)}. Maintenance repeats the deletes in 2 to 26 hours.`);
    return;
  }

  if (!values.email || values.uid) exit(USAGE);
  const { uid } = await resolveUid(ctx, values);
  const userRef = ctx.db.doc(`heycam_users/${uid}`);
  const requestRef = userRef.collection('meta').doc('purge');
  const state = await ctx.db.runTransaction(async (tx) => {
    const user = await tx.get(userRef);
    const request = await tx.get(requestRef);
    if (!user.exists) return 'none';
    if (user.get('purging') || request.exists) return 'running';
    return 'ok';
  });
  if (state === 'none') {
    console.log(`${values.email} has no backup. Nothing to delete.`);
    return;
  }
  if (state === 'ok') {
    await confirm(`Delete the backup of ${values.email} (the account stays)?`, values, 'delete');
    await ctx.db.runTransaction(async (tx) => {
      const request = await tx.get(requestRef);
      if (!request.exists) tx.create(requestRef, { requestedAt: ctx.FieldValue.serverTimestamp() });
    });
    console.log('Requested. onBackupPurgeRequested deletes the backup.');
  } else {
    console.log('A purge is already under way.');
  }
  if (values['no-wait']) return;
  const gone = await waitFor(async () => !(await userRef.get()).exists && !(await requestRef.get()).exists, 180);
  console.log(gone ? 'The backup is deleted.' : 'Still there after 3 minutes: check the onBackupPurgeRequested log.');
});
