#!/usr/bin/env node
// Deletes one heycam account by email (design §8.3, the email-request runbook). A single Admin deleteUser, which
// fires onAuthUserDeleted; that function purges the backup. Never use a bulk delete: it fires no trigger.
//
//   node admin/delete-by-email.mjs --project prod --email someone@example.com
import { args, confirm, connect, run, short, waitFor } from './lib.mjs';

const USAGE = `Usage: node admin/delete-by-email.mjs --project <prod|dev|id> --email <address> [--yes] [--no-wait]
Deletes the account, then waits up to 2 minutes for onAuthUserDeleted to purge its backup.`;

run(async () => {
  const values = args({ email: { type: 'string' }, 'no-wait': { type: 'boolean' } }, USAGE);
  if (!values.email) throw new Error('--email is required');
  const ctx = connect(values);
  let user;
  try {
    user = await ctx.auth.getUserByEmail(values.email);
  } catch (e) {
    if (e.code === 'auth/user-not-found') {
      console.log(`No account for ${values.email}. Nothing to delete.`);
      return;
    }
    throw e;
  }
  const providers = user.providerData.map((p) => p.providerId).join(', ') || 'none';
  console.log(`Account ${user.uid} (${providers}), created ${user.metadata.creationTime}`);
  await confirm(`Delete this account and its backup for good?`, values, 'delete');
  await ctx.auth.deleteUser(user.uid);
  console.log(`Deleted the account ${user.uid}.`);
  if (values['no-wait']) return;
  const purged = await waitFor(async () => (await ctx.db.doc(`purges/${user.uid}-all`).get()).exists
    && !(await ctx.db.doc(`heycam_users/${user.uid}`).get()).exists, 120);
  if (purged) {
    console.log(`onAuthUserDeleted purged the backup (log line "purged", uid ${short(user.uid)}).`);
  } else {
    console.log('onAuthUserDeleted has not run yet. Check its log; if it never appears, run:');
    console.log(`  node admin/purge-backup.mjs --project ${values.project} --uid ${user.uid} --account`);
  }
});
