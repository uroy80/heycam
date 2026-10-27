// The owner scripts in ../../admin, run as the owner runs them (node admin/<script>.mjs), against the emulators.
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { beforeEach, describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';
import { clearAll, data, docExists, hex, objectsUnder, putObject, seedTree, serverContext, uuid } from './admin-env.js';

const { ctx } = serverContext();
const ROOT = fileURLToPath(new URL('../../', import.meta.url));

/** Runs an admin script; resolves with { code, out } (stdout and stderr together). */
function script(name, argv, { input = '' } = {}) {
  return new Promise((resolve, reject) => {
    const child = spawn(process.execPath, [`admin/${name}.mjs`, '--project', 'demo', ...argv], { cwd: ROOT, env: process.env });
    let out = '';
    child.stdout.on('data', (d) => { out += d; });
    child.stderr.on('data', (d) => { out += d; });
    child.on('error', reject);
    child.on('close', (code) => resolve({ code, out }));
    child.stdin.end(input);
  });
}

async function ok(name, argv, options) {
  const r = await script(name, argv, options);
  assert.equal(r.code, 0, r.out);
  return r.out;
}

beforeEach(async () => { await clearAll(ctx); });

describe('safety checks', () => {
  it('refuses a live project while emulator variables are set, and needs --project', async () => {
    const live = await new Promise((resolve) => {
      const child = spawn(process.execPath, ['admin/bump-epoch.mjs', '--project', 'prod', '--yes'], { cwd: ROOT, env: process.env });
      let out = '';
      child.stderr.on('data', (d) => { out += d; });
      child.on('close', (code) => resolve({ code, out }));
    });
    assert.equal(live.code, 1);
    assert.match(live.out, /Unset them to work on edgr-accounts/);
    const none = await new Promise((resolve) => {
      const child = spawn(process.execPath, ['admin/bump-epoch.mjs'], { cwd: ROOT, env: process.env });
      let out = '';
      child.stderr.on('data', (d) => { out += d; });
      child.on('close', (code) => resolve({ code, out }));
    });
    assert.equal(none.code, 1);
    assert.match(none.out, /--project is required/);
  });

  it('changes nothing unless the confirmation word is typed', async () => {
    await ctx.db.doc('config/heycam').set({ syncEnabled: true, minVersionCode: 1, serverEpoch: 4 });
    const r = await script('bump-epoch', [], { input: 'no\n' });
    assert.equal(r.code, 1);
    assert.match(r.out, /Nothing was changed/);
    assert.equal((await data(ctx, 'config/heycam')).serverEpoch, 4);
  });
});

describe('config and the epoch', () => {
  it('set-config creates config/heycam, flips the kill switch and sets the minimum version', async () => {
    await ok('set-config', ['--init']);
    assert.deepEqual(await data(ctx, 'config/heycam'), { syncEnabled: true, minVersionCode: 1, serverEpoch: 1 });
    await ok('set-config', ['--sync', 'off', '--min-version', '300'], { input: 'yes\n' });
    assert.deepEqual(await data(ctx, 'config/heycam'), { syncEnabled: false, minVersionCode: 300, serverEpoch: 1 });
    await ok('set-config', ['--init']);
    assert.equal((await data(ctx, 'config/heycam')).syncEnabled, false);
    assert.equal((await script('set-config', ['--sync', 'maybe'])).code, 1);
  });

  it('bump-epoch raises serverEpoch by one', async () => {
    await ctx.db.doc('config/heycam').set({ syncEnabled: true, minVersionCode: 1, serverEpoch: 4 });
    assert.match(await ok('bump-epoch', ['--yes']), /serverEpoch is now 5/);
    assert.equal((await data(ctx, 'config/heycam')).serverEpoch, 5);
  });
});

describe('accounts and backups', () => {
  it('freeze-user sets and clears frozen, by uid or email', async () => {
    const { uid } = await ctx.auth.createUser({ email: 'f@example.com' });
    await seedTree(ctx, uid, { objects: false });
    await ok('freeze-user', ['--email', 'f@example.com']);
    assert.equal((await data(ctx, `heycam_users/${uid}`)).frozen, true);
    await ok('freeze-user', ['--uid', uid, '--off']);
    assert.equal((await data(ctx, `heycam_users/${uid}`)).frozen, undefined);
    assert.equal((await script('freeze-user', ['--uid', 'nobody00000000000000000000'])).code, 1);
  });

  it('delete-by-email deletes exactly that account', async () => {
    const { uid } = await ctx.auth.createUser({ email: 'gone@example.com' });
    const { uid: other } = await ctx.auth.createUser({ email: 'stays@example.com' });
    await ok('delete-by-email', ['--email', 'gone@example.com', '--no-wait'], { input: 'delete\n' });
    await assert.rejects(ctx.auth.getUser(uid), (e) => e.code === 'auth/user-not-found');
    assert.equal((await ctx.auth.getUser(other)).email, 'stays@example.com');
    assert.match(await ok('delete-by-email', ['--email', 'gone@example.com']), /Nothing to delete/);
  });

  it('purge-backup --email requests the purge the way the app does', async () => {
    const { uid } = await ctx.auth.createUser({ email: 'p@example.com' });
    await seedTree(ctx, uid, { objects: false });
    await ok('purge-backup', ['--email', 'p@example.com', '--no-wait', '--yes']);
    const request = await data(ctx, `heycam_users/${uid}/meta/purge`);
    assert.ok(request.requestedAt);
    assert.match(await ok('purge-backup', ['--email', 'p@example.com', '--no-wait']), /already under way/);
  });

  it('purge-backup --uid --account purges a deleted account, and refuses a live one', async () => {
    const { uid } = await ctx.auth.createUser({ email: 'a@example.com' });
    const t = await seedTree(ctx, uid, { blobs: [{}] });
    const refused = await script('purge-backup', ['--uid', uid, '--account', '--yes']);
    assert.equal(refused.code, 1);
    assert.match(refused.out, /still has an account/);
    await ctx.auth.deleteUser(uid);
    await ok('purge-backup', ['--uid', uid, '--account'], { input: 'purge\n' });
    assert.equal(await docExists(ctx, `heycam_users/${uid}`), false);
    assert.deepEqual(await objectsUnder(ctx, `heycam/u/${uid}/`), []);
    assert.equal((await data(ctx, `purges/${uid}-all`)).backupId, t.backupId);
  });

  it('reset-reviewer creates a verified account, resets its password and empties its backup', async () => {
    const email = 'play-review@example.com';
    const r = await ok('reset-reviewer', ['--email', email, '--yes'], { input: 'first long password\n' });
    assert.doesNotMatch(r, /first long password/);
    const user = await ctx.auth.getUserByEmail(email);
    assert.equal(user.emailVerified, true);
    const t = await seedTree(ctx, user.uid, { blobs: [{}, {}] });
    await putObject(ctx, `heycam/u/${user.uid}/${hex()}/b/${uuid()}`);
    await ok('reset-reviewer', ['--email', email, '--yes'], { input: 'second long password\n' });
    assert.equal((await ctx.auth.getUserByEmail(email)).uid, user.uid);
    assert.equal(await docExists(ctx, `heycam_users/${user.uid}`), false);
    assert.deepEqual(await objectsUnder(ctx, `heycam/u/${user.uid}/`), []);
    assert.equal(await docExists(ctx, `purges/${user.uid}-${t.backupId}`), true);
    const short = await script('reset-reviewer', ['--email', email, '--yes'], { input: 'short\n' });
    assert.equal(short.code, 1);
    assert.match(short.out, /at least 10 characters/);
  });

  it('usage-report prints counts, bytes and the backups that never passed App Check', async () => {
    const a = 'acct00000000000000000000000a';
    const b = 'acct00000000000000000000000b';
    await seedTree(ctx, a, { usedBytes: 3 * 1048576, records: [{ seq: 1 }, { seq: 2 }], devices: [{ ac: false }, { ac: false }], objects: false });
    await seedTree(ctx, b, { usedBytes: 1048576, records: [{ seq: 1 }], devices: [{ ac: true }, { ac: false }], objects: false });
    const out = await ok('usage-report', ['--top', '5']);
    assert.match(out, /Backups 2 · records 3 · written today \(UTC\) 3 · 4\.0 MB · phones 4/);
    assert.match(out, new RegExp(`every phone has ac == false: 1\\n  ${a}  2 phones`));
  });

  it('usage-report --orphans lists the uids with data and no Auth account, from Firestore and Storage', async () => {
    const { uid: live } = await ctx.auth.createUser({ email: 'live@example.com' });
    const [docOnly, filesOnly] = ['orph00000000000000000000000a', 'orph00000000000000000000000b'];
    await seedTree(ctx, live, { blobs: [{}] });
    await seedTree(ctx, docOnly, { objects: false });
    await putObject(ctx, `heycam/u/${filesOnly}/${hex()}/b/${uuid()}`);
    const out = await ok('usage-report', ['--orphans']);
    assert.match(out, new RegExp(`no Auth account: 2 of 3\\n  ${docOnly}\\n  ${filesOnly}\\n`));
    assert.doesNotMatch(out, new RegExp(live));
  });
});

describe('restore-copy-back', () => {
  it('copies users from a restored database, never over a newer backup or a deleted account', async () => {
    const from = 'restore-20261027';
    const source = ctx.firestore(from);
    const [kept, newer, gone] = ['c0py0000000000000000000000a', 'c0py0000000000000000000000b', 'c0py0000000000000000000000c'];
    for (const uid of [kept, newer]) await ctx.auth.createUser({ uid });
    const write = async (db, uid, backupId, records) => {
      await db.doc(`heycam_users/${uid}`).set({ v: 1, seq: records, compactedBelow: 0, deviceCount: 1, createdAt: ctx.Timestamp.now(), backupId });
      for (let i = 1; i <= records; i++) {
        await db.doc(`heycam_users/${uid}/records/${hex()}`).set({ seq: i, del: false, kv: 1, t: ctx.Timestamp.now(), ct: Buffer.alloc(5) });
      }
    };
    const oldId = hex();
    await write(source, kept, oldId, 3);
    await write(source, newer, hex(), 2);
    await write(source, gone, hex(), 1);
    await write(ctx.db, newer, hex(), 1);                 // started over after the snapshot
    await write(ctx.db, kept, oldId, 1);                  // the live copy lost two records

    const out = await ok('restore-copy-back', ['--from', from, '--all', '--yes']);
    assert.match(out, new RegExp(`${newer}  skip: a newer backup is live`));
    assert.match(out, new RegExp(`${gone}  skip: account deleted since the backup`));
    assert.equal((await ctx.db.collection(`heycam_users/${kept}/records`).get()).size, 4);
    const user = await data(ctx, `heycam_users/${kept}`);
    assert.equal(user.backupId, oldId);
    assert.equal(user.seq, 3);                                             // at least every record's seq
    assert.equal((await ctx.db.collection(`heycam_users/${newer}/records`).get()).size, 1);
    assert.equal(await docExists(ctx, `heycam_users/${gone}`), false);
  });

  it('never brings back a backup its user deleted; one with no live doc only when named', async () => {
    const from = 'restore-20261028';
    const source = ctx.firestore(from);
    const [dropped, purged, deleting] = ['c0py0000000000000000000000d', 'c0py0000000000000000000000e', 'c0py0000000000000000000000f'];
    const ids = {};
    for (const uid of [dropped, purged, deleting]) {
      await ctx.auth.createUser({ uid });
      ids[uid] = hex();
      await source.doc(`heycam_users/${uid}`).set({ v: 1, seq: 1, compactedBelow: 0, deviceCount: 1, createdAt: ctx.Timestamp.now(), backupId: ids[uid] });
      await source.doc(`heycam_users/${uid}/records/${hex()}`).set({ seq: 1, del: false, kv: 1, t: ctx.Timestamp.now(), ct: Buffer.alloc(5) });
    }
    // "Delete backup" a few hours ago: the re-run record is still there. Another purge is running now.
    await ctx.db.doc(`purges/${purged}-${ids[purged]}`).set({ uid: purged, backupId: ids[purged], account: false, at: ctx.Timestamp.now() });
    await ctx.db.doc(`heycam_users/${deleting}`).set({ v: 1, seq: 1, compactedBelow: 0, deviceCount: 1, createdAt: ctx.Timestamp.now(), backupId: ids[deleting], purging: true });

    const all = await ok('restore-copy-back', ['--from', from, '--all', '--yes']);
    assert.match(all, new RegExp(`${dropped}  skip: no live backup`));
    assert.match(all, new RegExp(`${purged}  skip: backup deleted since the snapshot`));
    assert.match(all, new RegExp(`${deleting}  skip: backup being deleted`));
    assert.match(all, /Nothing to copy/);
    assert.equal(await docExists(ctx, `heycam_users/${dropped}`), false);

    const named = await ok('restore-copy-back', ['--from', from, '--uid', dropped, '--uid', purged, '--yes']);
    assert.match(named, new RegExp(`${dropped}  copy`));
    assert.match(named, new RegExp(`${purged}  skip: backup deleted since the snapshot`));
    assert.equal((await data(ctx, `heycam_users/${dropped}`)).backupId, ids[dropped]);
    assert.equal((await ctx.db.collection(`heycam_users/${dropped}/records`).get()).size, 1);
    assert.equal(await docExists(ctx, `heycam_users/${purged}`), false);
    assert.equal((await ctx.db.collection(`heycam_users/${deleting}/records`).get()).size, 0);
    assert.equal((await script('restore-copy-back', ['--from', from, '--uid', dropped, '--include-missing', '--yes'])).code, 1);
  });
});
