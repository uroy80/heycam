#!/usr/bin/env node
// config/heycam.serverEpoch += 1 (design §5.7, step 5 of the restore runbook). Every phone then runs a DATA_LOSS
// reconcile and re-pushes what the server lost. Run it only after a restore has been copied back.
//
//   node admin/bump-epoch.mjs --project prod
import { args, confirm, connect, exit, run } from './lib.mjs';

const USAGE = 'Usage: node admin/bump-epoch.mjs --project <prod|dev|id> [--yes]';

run(async () => {
  const values = args({}, USAGE);
  const ctx = connect(values);
  const ref = ctx.db.doc('config/heycam');
  const current = (await ref.get()).get('serverEpoch');
  if (!Number.isInteger(current)) exit('config/heycam has no serverEpoch. Create it first (set-config.mjs --init).');
  await confirm(`Raise serverEpoch from ${current} to ${current + 1}? Every phone will re-check its whole backup.`, values);
  const next = await ctx.db.runTransaction(async (tx) => {
    const epoch = (await tx.get(ref)).get('serverEpoch');
    tx.update(ref, { serverEpoch: epoch + 1 });
    return epoch + 1;
  });
  console.log(`serverEpoch is now ${next}.`);
});
