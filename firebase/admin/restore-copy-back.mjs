#!/usr/bin/env node
// Step 3 of the restore runbook (design §5.7, README "Restore"): copies users from a restored database
// (restore-YYYYMMDD) back into (default). Deploy the kill-switch rules first, so no phone writes meanwhile.
//
// Per user, heycam_users/{uid} with its subcollections and entitlements/{uid}. It never deletes anything. It skips
// users whose account is gone, whose backup was deleted since the snapshot (a purge is recorded or under way), and
// whose live backup has another backupId (a newer backup). A user with no live backup at all was either lost or
// deleted their backup more than a day ago, which nothing records: --all skips them unless --include-missing, and
// --uid copies them (the owner named them). Documents already in (default) are kept unless --overwrite. Then it
// raises seq to the highest record seq and reconciles usage and devices. Afterwards: bump-epoch.mjs, then the
// normal rules.
//
//   node admin/restore-copy-back.mjs --project prod --from restore-20261101 --all [--include-missing]
//   node admin/restore-copy-back.mjs --project prod --from restore-20261101 --uid <uid> [--uid <uid>…] [--overwrite]
import { missingAuthUsers, reconcileDevices, reconcileUsage } from '../functions/src/maintenance.js';
import { args, confirm, connect, exit, run } from './lib.mjs';

const USAGE = `Usage: node admin/restore-copy-back.mjs --project <prod|dev|id> --from <database> (--all [--include-missing] | --uid <uid>…) [--overwrite] [--yes]`;

/** Copies `docs` into `target`; returns how many were written. Existing docs are kept unless `overwrite`. */
async function copy(target, docs, overwrite) {
  const writer = target.bulkWriter();
  writer.onWriteError((e) => e.code !== 6 /* ALREADY_EXISTS */ && e.failedAttempts < 5);
  const results = docs.map((d) => {
    const ref = target.doc(d.ref.path);
    return (overwrite ? writer.set(ref, d.data()) : writer.create(ref, d.data())).then(() => 1, (e) => {
      if (e.code === 6) return 0;
      throw e;
    });
  });
  const settled = Promise.all(results);
  await writer.close();
  return (await settled).reduce((a, b) => a + b, 0);
}

run(async () => {
  const values = args({
    from: { type: 'string' }, all: { type: 'boolean' }, uid: { type: 'string', multiple: true }, overwrite: { type: 'boolean' },
    'include-missing': { type: 'boolean' },
  }, USAGE);
  if (!values.from || values.from === '(default)' || !values.all === !values.uid) exit(USAGE);
  if (values['include-missing'] && !values.all) exit(USAGE);
  const ctx = connect(values);
  const source = ctx.firestore(values.from);
  const target = ctx.db;

  const uids = values.all
    ? (await source.collection('heycam_users').listDocuments()).map((r) => r.id).sort()
    : [...new Set(values.uid)].sort();
  const gone = await missingAuthUsers(ctx, uids);
  const plan = [];
  const copyMissing = Boolean(values.uid || values['include-missing']);
  for (const uid of uids) {
    const src = await source.doc(`heycam_users/${uid}`).get();
    const live = await target.doc(`heycam_users/${uid}`).get();
    const purges = (await target.collection('purges').where('uid', '==', uid).get()).docs.map((d) => d.data());
    const purged = src.exists && purges.some((p) => p.account || p.backupId === src.get('backupId'));
    if (gone.has(uid)) plan.push({ uid, skip: 'account deleted since the backup' });
    else if (!src.exists) plan.push({ uid, skip: 'no backup in the restored database' });
    else if (purged) plan.push({ uid, skip: 'backup deleted since the snapshot (a purge is recorded)' });
    else if (live.exists && live.get('purging')) plan.push({ uid, skip: 'backup being deleted' });
    else if (live.exists && live.get('backupId') !== src.get('backupId')) plan.push({ uid, skip: 'a newer backup is live' });
    else if (!live.exists && !copyMissing) {
      plan.push({ uid, skip: 'no live backup (lost, or deleted by its user): --uid or --include-missing copies it' });
    } else plan.push({ uid });
  }
  for (const p of plan) console.log(`  ${p.uid}  ${p.skip ? `skip: ${p.skip}` : 'copy'}`);
  const todo = plan.filter((p) => !p.skip);
  if (todo.length === 0) {
    console.log('Nothing to copy.');
    return;
  }
  await confirm(`Copy ${todo.length} user${todo.length === 1 ? '' : 's'} from ${values.from} into (default)` +
    `${values.overwrite ? ', overwriting what is there' : ''}?`, values);

  for (const { uid } of todo) {
    const userRef = source.doc(`heycam_users/${uid}`);
    const docs = [await userRef.get()];
    for (const col of await userRef.listCollections()) docs.push(...(await col.get()).docs);
    const ent = await source.doc(`entitlements/${uid}`).get();
    if (ent.exists) docs.push(ent);
    const written = await copy(target, docs, values.overwrite);
    // The feed stays gap-free only if seq is at least every record's seq: phones set their cursor to the highest
    // seq they see (§5.7 step 8) and stop when user.seq is below it (§5.6 step 2).
    const liveRef = target.doc(`heycam_users/${uid}`);
    const top = await liveRef.collection('records').orderBy('seq', 'desc').limit(1).get();
    const maxSeq = top.empty ? 0 : Number(top.docs[0].get('seq')) || 0;
    const compacted = Number((docs[0].get('compactedBelow'))) || 0;
    await ctx.db.runTransaction(async (tx) => {
      const live = await tx.get(liveRef);
      const update = {};
      if (maxSeq > (Number(live.get('seq')) || 0)) update.seq = maxSeq;
      if (compacted > (Number(live.get('compactedBelow')) || 0)) update.compactedBelow = compacted;
      if (Object.keys(update).length) tx.update(liveRef, update);
    });
    await reconcileUsage(ctx, liveRef);
    await reconcileDevices(ctx, liveRef);
    console.log(`  ${uid}  ${written} of ${docs.length} documents written`);
  }
  console.log('Next: node admin/bump-epoch.mjs, then redeploy the normal rules (README "Restore").');
});
