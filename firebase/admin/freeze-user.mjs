#!/usr/bin/env node
// Freezes or unfreezes one backup (design §7.3, §2.3 step 16): while `frozen` is set the rules deny every write
// from that account's phones, and the app shows "Backup paused. Email support@edgr.in."
//
//   node admin/freeze-user.mjs --project prod --uid <uid>          (or --email)
//   node admin/freeze-user.mjs --project prod --uid <uid> --off
import { args, connect, exit, resolveUid, run, short } from './lib.mjs';

const USAGE = 'Usage: node admin/freeze-user.mjs --project <prod|dev|id> (--uid <uid> | --email <address>) [--off]';

run(async () => {
  const values = args({ uid: { type: 'string' }, email: { type: 'string' }, off: { type: 'boolean' } }, USAGE);
  const ctx = connect(values);
  const { uid } = await resolveUid(ctx, values, { allowMissing: true });
  const userRef = ctx.db.doc(`heycam_users/${uid}`);
  const done = await ctx.db.runTransaction(async (tx) => {
    const user = await tx.get(userRef);
    if (!user.exists) return false;
    tx.update(userRef, { frozen: values.off ? ctx.FieldValue.delete() : true });
    return true;
  });
  if (!done) exit(`${short(uid)} has no backup.`);
  console.log(values.off ? `Unfroze ${short(uid)}.` : `Froze ${short(uid)}. Undo with --off.`);
});
