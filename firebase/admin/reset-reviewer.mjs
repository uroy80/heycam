#!/usr/bin/env node
// The Play reviewer's account (design §2.3 step 15, §10.1): creates or updates play-review@edgr.in with the password
// typed at the prompt, marks the email verified, and purges that account's heycam backup so every review starts
// from an empty account. The password is never printed or stored; put it in Play Console only.
//
//   node admin/reset-reviewer.mjs --project prod
import { purgeUser } from '../functions/src/purge.js';
import { deletePrefix } from '../functions/src/storage.js';
import { userPrefix } from '../functions/src/ids.js';
import { args, confirm, connect, exit, run, secret, short } from './lib.mjs';

const USAGE = 'Usage: node admin/reset-reviewer.mjs --project <prod|dev|id> [--email play-review@edgr.in] [--yes]';
const MIN_LENGTH = 10;                                // the project's password policy (design §2.2 step 5)

run(async () => {
  const values = args({ email: { type: 'string', default: 'play-review@edgr.in' } }, USAGE);
  const ctx = connect(values);
  const password = await secret(`New password for ${values.email}: `);
  if (password.length < MIN_LENGTH) exit(`The password needs at least ${MIN_LENGTH} characters. Nothing was changed.`);
  if (process.stdin.isTTY && (await secret('Again: ')) !== password) exit('The passwords differ. Nothing was changed.');

  let user = await ctx.auth.getUserByEmail(values.email).catch((e) => {
    if (e.code === 'auth/user-not-found') return null;
    throw e;
  });
  await confirm(`${user ? 'Reset' : 'Create'} ${values.email} and delete its backup?`, values);
  user = user
    ? await ctx.auth.updateUser(user.uid, { password, emailVerified: true, disabled: false })
    : await ctx.auth.createUser({ email: values.email, password, emailVerified: true });
  console.log(`${values.email} is ready: uid ${short(user.uid)}…, email verified.`);

  // The backup: the user tree (also a missing parent with subcollections) and every object under the uid.
  const purged = await purgeUser(ctx, user.uid, { account: false, requestedAt: null });
  if (!purged) await ctx.db.recursiveDelete(ctx.db.doc(`heycam_users/${user.uid}`));
  const objects = await deletePrefix(ctx.bucket, userPrefix(user.uid));
  console.log(purged ? `Deleted its backup (${String(purged.backupId).slice(0, 6)}…).` : 'It had no backup.');
  if (objects) console.log(`Deleted ${objects} leftover files.`);
});
