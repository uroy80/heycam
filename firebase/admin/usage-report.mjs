#!/usr/bin/env node
// Counts and bytes only (design §7.3, §7.4): totals, the top accounts by records, bytes and today's record writes,
// and backups whose every phone lacks an App Check token (ac == false), who would lose sync when App Check is
// enforced. Reads about 5 documents' worth per account. Prints full uids, for freeze-user.mjs.
//
//   node admin/usage-report.mjs --project prod [--top 10]
import { args, connect, run } from './lib.mjs';

const USAGE = 'Usage: node admin/usage-report.mjs --project <prod|dev|id> [--top <n>]';

const mb = (n) => `${(n / 1048576).toFixed(1)} MB`;

run(async () => {
  const values = args({ top: { type: 'string', default: '10' } }, USAGE);
  const top = Math.max(1, Number(values.top) || 10);
  const ctx = connect(values);
  const today = new Date();
  today.setUTCHours(0, 0, 0, 0);
  const since = ctx.Timestamp.fromDate(today);

  const rows = [];
  for (const ref of await ctx.db.collection('heycam_users').listDocuments()) {
    const user = await ref.get();
    if (!user.exists) continue;
    const [records, writes, usage, devices] = await Promise.all([
      ref.collection('records').count().get(),
      ref.collection('records').where('t', '>=', since).count().get(),
      ref.collection('meta').doc('usage').get(),
      ref.collection('devices').get(),
    ]);
    rows.push({
      uid: ref.id,
      records: records.data().count,
      today: writes.data().count,
      bytes: Number(usage.get('usedBytes')) || 0,
      devices: devices.size,
      noAppCheck: devices.size > 0 && devices.docs.every((d) => d.get('ac') === false),
      flags: [user.get('frozen') && 'frozen', user.get('purging') && 'purging'].filter(Boolean).join(' '),
    });
  }

  const sum = (key) => rows.reduce((n, r) => n + r[key], 0);
  console.log(`\nBackups ${rows.length} · records ${sum('records')} · written today (UTC) ${sum('today')} · ` +
    `${mb(sum('bytes'))} · phones ${sum('devices')}`);
  const table = (title, key, format = (v) => v) => {
    console.log(`\nTop ${top} by ${title}`);
    for (const r of [...rows].sort((a, b) => b[key] - a[key]).slice(0, top).filter((r) => r[key] > 0)) {
      console.log(`  ${r.uid}  ${format(r[key])}${r.flags ? `  (${r.flags})` : ''}`);
    }
  };
  table('records', 'records');
  table('bytes', 'bytes', mb);
  table('records written today', 'today');
  const blocked = rows.filter((r) => r.noAppCheck);
  console.log(`\nBackups whose every phone has ac == false: ${blocked.length}`);
  for (const r of blocked) console.log(`  ${r.uid}  ${r.devices} phone${r.devices === 1 ? '' : 's'}`);
});
