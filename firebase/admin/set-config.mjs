#!/usr/bin/env node
// config/heycam (design §2.3 step 14, §5.9): create it, flip the sync kill switch, or raise the minimum app version.
// Phones honour it within 6 hours (they cache it). For an immediate stop, deploy the kill-switch rules
// (README "Kill switch").
//
//   node admin/set-config.mjs --project prod --init
//   node admin/set-config.mjs --project prod --sync off          (on to resume)
//   node admin/set-config.mjs --project prod --min-version 300
import { args, confirm, connect, exit, run } from './lib.mjs';

const USAGE = `Usage: node admin/set-config.mjs --project <prod|dev|id> [--init] [--sync on|off] [--min-version <versionCode>] [--yes]
With no change, prints config/heycam.`;

run(async () => {
  const values = args({ init: { type: 'boolean' }, sync: { type: 'string' }, 'min-version': { type: 'string' } }, USAGE);
  if (values.sync !== undefined && !['on', 'off'].includes(values.sync)) exit(USAGE);
  const minVersion = values['min-version'] === undefined ? undefined : Number(values['min-version']);
  if (minVersion !== undefined && !(Number.isInteger(minVersion) && minVersion >= 1)) exit('--min-version must be a versionCode (an integer ≥ 1).');
  const ctx = connect(values);
  const ref = ctx.db.doc('config/heycam');

  if (values.init) {
    const created = await ctx.db.runTransaction(async (tx) => {
      if ((await tx.get(ref)).exists) return false;
      tx.create(ref, { syncEnabled: true, minVersionCode: 1, serverEpoch: 1 });
      return true;
    });
    console.log(created ? 'Created config/heycam.' : 'config/heycam already exists; left as it is.');
  }
  const change = {};
  if (values.sync !== undefined) change.syncEnabled = values.sync === 'on';
  if (minVersion !== undefined) change.minVersionCode = minVersion;
  if (Object.keys(change).length) {
    if (!(await ref.get()).exists) exit('config/heycam does not exist. Run with --init first.');
    await confirm(`Set ${JSON.stringify(change)}?`, values);
    await ref.update(change);
  }
  console.log(`config/heycam: ${JSON.stringify((await ref.get()).data() ?? null)}`);
});
