// Rules matrix for firestore.rules (design §7.1, §11.2): every allow and deny, with the field names the client uses.
import { after, before, beforeEach, describe, it } from 'node:test';
import { assertFails, assertSucceeds } from '@firebase/rules-unit-testing';
import {
  Timestamp, collection, deleteDoc, doc, getDoc, getDocs, orderBy, query, runTransaction, serverTimestamp, setDoc,
  updateDoc, where, writeBatch,
} from 'firebase/firestore';
import {
  ago, bid, bytes, client, createBackupWrites, hex32, newBlob, record, rulesEnv, seed, seedBackup, seedConfig,
  tombstone,
} from '../helpers.js';

const ALICE = 'alice0000000000000000000001';
const BOB = 'bob00000000000000000000000002';
const MIN = 60 * 1000;

let env;
before(async () => { env = await rulesEnv(); });
after(async () => { await env.cleanup(); });
beforeEach(async () => {
  await env.clearFirestore();
  await seedConfig(env, { serverEpoch: 3 });
});

const alice = (options) => client(env, ALICE, options);
const userDoc = (db, uid = ALICE) => doc(db, `heycam_users/${uid}`);
const sub = (db, path, uid = ALICE) => doc(db, `heycam_users/${uid}/${path}`);

/** One push transaction (§5.6 step 6): read the user doc, write the records, raise seq by the number written. */
async function push(db, items, { seqDelta = items.length, uid = ALICE } = {}) {
  await runTransaction(db, async (tx) => {
    const u = await tx.get(userDoc(db, uid));
    const base = u.data().seq;
    for (const [i, item] of items.entries()) {
      const { rid, data } = typeof item === 'function' ? item(base + i + 1) : item;
      tx.set(sub(db, `records/${rid}`, uid), data);
    }
    tx.update(userDoc(db, uid), { seq: base + seqDelta });
  });
}
const live = (rid = hex32(), options) => (seq) => ({ rid, data: record(seq, options) });

describe('config/heycam and entitlements', () => {
  it('any signed-in user reads config; nobody lists or writes it', async () => {
    await assertSucceeds(getDoc(doc(alice({ verified: false }), 'config/heycam')));
    await assertFails(getDoc(doc(env.unauthenticatedContext().firestore(), 'config/heycam')));
    await assertFails(getDocs(collection(alice(), 'config')));
    await assertFails(setDoc(doc(alice(), 'config/heycam'), { syncEnabled: true, minVersionCode: 1, serverEpoch: 9 }));
    await assertFails(updateDoc(doc(alice(), 'config/heycam'), { syncEnabled: false }));
  });

  it('a user reads only their own entitlement and writes none', async () => {
    await seed(env, {
      [`entitlements/${ALICE}`]: { plan: 'free', quotaBytes: 100, maxDevices: 10, until: null, source: 'promo' },
      [`entitlements/${BOB}`]: { plan: 'pro', quotaBytes: 100, maxDevices: 10, until: null, source: 'play' },
    });
    await assertSucceeds(getDoc(doc(alice(), `entitlements/${ALICE}`)));
    await assertFails(getDoc(doc(alice(), `entitlements/${BOB}`)));
    await assertFails(getDocs(collection(alice(), 'entitlements')));
    await assertFails(updateDoc(doc(alice(), `entitlements/${ALICE}`), { plan: 'pro' }));
    await assertFails(setDoc(doc(alice(), `entitlements/${BOB}`), { plan: 'pro' }));
    await assertFails(deleteDoc(doc(alice(), `entitlements/${ALICE}`)));
  });

  it('no client reads or writes purges/* or ops/*', async () => {
    await seed(env, {
      [`purges/${ALICE}-all`]: { uid: ALICE, backupId: null, account: true, at: Timestamp.now() },
      'ops/maintenance': { usersCursor: '', lastRun: Timestamp.now(), gcBacklog: 0 },
    });
    await assertFails(getDoc(doc(alice(), `purges/${ALICE}-all`)));
    await assertFails(getDocs(collection(alice(), 'purges')));
    await assertFails(deleteDoc(doc(alice(), `purges/${ALICE}-all`)));
    await assertFails(getDoc(doc(alice(), 'ops/maintenance')));
    await assertFails(setDoc(doc(alice(), 'ops/maintenance'), { usersCursor: 'z' }));
    await assertFails(setDoc(doc(alice(), 'anything/else'), { a: 1 }));
  });
});

describe('the create transaction (§5.10)', () => {
  async function commit(db, w, parts = ['user', 'usage', 'device', 'keys'], edit = {}) {
    const batch = writeBatch(db);
    for (const part of parts) {
      const [ref, data] = w[part];
      batch.set(ref, { ...data, ...(edit[part] ?? {}) });
    }
    return batch.commit();
  }

  it('is accepted whole, as a transaction that first sees no user doc', async () => {
    const db = alice();
    const w = createBackupWrites(db, ALICE, { serverEpoch: 3 });
    await assertSucceeds(runTransaction(db, async (tx) => {
      if ((await tx.get(w.user[0])).exists()) throw new Error('exists');
      for (const part of ['user', 'usage', 'device', 'keys']) tx.set(...w[part]);
    }));
  });

  it('is denied without the keys doc, the user doc or the usage doc', async () => {
    const db = alice();
    const w = createBackupWrites(db, ALICE, { serverEpoch: 3 });
    await assertFails(commit(db, w, ['user', 'usage', 'device']));
    await assertFails(commit(db, w, ['usage', 'device', 'keys']));
    await assertFails(commit(db, w, ['user', 'device', 'keys']));
    await assertFails(commit(db, w, ['keys']));
    await assertFails(commit(db, w, ['usage']));
    await assertFails(commit(db, w, ['device']));
  });

  it('is denied with deviceCount other than 1, or a device epoch other than the server epoch', async () => {
    const db = alice();
    const w = createBackupWrites(db, ALICE, { serverEpoch: 3 });
    await assertFails(commit(db, w, undefined, { user: { deviceCount: 2 } }));
    await assertFails(commit(db, w, undefined, { user: { deviceCount: 0 } }));
    await assertFails(commit(db, w, undefined, { device: { epoch: 2 } }));
    await assertFails(commit(db, w, undefined, { device: { ackedSeq: 4 } }));
  });

  it('is denied when the user doc exists (another phone created the backup first)', async () => {
    await seedBackup(env, ALICE);
    const db = alice();
    await assertFails(commit(db, createBackupWrites(db, ALICE, { serverEpoch: 3 })));
  });

  it('is denied for another uid, an unverified email, or no sign-in', async () => {
    const bobDb = client(env, BOB);
    await assertFails(commit(bobDb, createBackupWrites(bobDb, ALICE, { serverEpoch: 3 })));
    const unverified = alice({ verified: false });
    await assertFails(commit(unverified, createBackupWrites(unverified, ALICE, { serverEpoch: 3 })));
    const anon = env.unauthenticatedContext().firestore();
    await assertFails(commit(anon, createBackupWrites(anon, ALICE, { serverEpoch: 3 })));
  });

  it('is denied when a field is wrong or extra', async () => {
    const db = alice();
    const w = createBackupWrites(db, ALICE, { serverEpoch: 3 });
    await assertFails(commit(db, w, undefined, { user: { seq: 1 } }));
    await assertFails(commit(db, w, undefined, { user: { compactedBelow: 5 } }));
    await assertFails(commit(db, w, undefined, { user: { v: 2 } }));
    await assertFails(commit(db, w, undefined, { user: { createdAt: Timestamp.fromMillis(0) } }));
    await assertFails(commit(db, w, undefined, { user: { backupId: 'ABC' }, keys: { backupId: 'ABC' } }));
    await assertFails(commit(db, w, undefined, { user: { purging: true } }));
    await assertFails(commit(db, w, undefined, { user: { frozen: false } }));
    await assertFails(commit(db, w, undefined, { keys: { backupId: hex32() } }));
    await assertFails(commit(db, w, undefined, { keys: { epoch: 2 } }));
    await assertFails(commit(db, w, undefined, { keys: { kdf: 'scrypt' } }));
    await assertFails(commit(db, w, undefined, { usage: { usedBytes: 10 } }));
    // The batch itself is valid: only the edits above make it fail.
    await assertSucceeds(commit(db, w));
  });
});

describe('heycam_users/{uid}', () => {
  beforeEach(async () => { await seedBackup(env, ALICE, { seq: 10 }); });

  it('only its verified owner reads it; nobody lists or deletes it', async () => {
    await assertSucceeds(getDoc(userDoc(alice())));
    await assertFails(getDoc(userDoc(alice({ verified: false }))));
    await assertFails(getDoc(userDoc(client(env, BOB))));
    await assertFails(getDocs(collection(alice(), 'heycam_users')));
    await assertFails(deleteDoc(userDoc(alice())));
  });

  it('seq rises by 1 to 8, never falls, and moves alone', async () => {
    const db = alice();
    await assertFails(updateDoc(userDoc(db), { seq: 19 }));
    await assertFails(updateDoc(userDoc(db), { seq: 10 }));
    await assertFails(updateDoc(userDoc(db), { seq: 9 }));
    await assertFails(updateDoc(userDoc(db), { seq: 11.5 }));
    await assertFails(updateDoc(userDoc(db), { seq: 11, deviceCount: 2 }));
    await assertSucceeds(updateDoc(userDoc(db), { seq: 18 }));
    await assertSucceeds(updateDoc(userDoc(db), { seq: 19 }));
  });

  it('backupId, compactedBelow, createdAt, purging and frozen are not the client\'s', async () => {
    const db = alice();
    await assertFails(updateDoc(userDoc(db), { backupId: hex32() }));
    await assertFails(updateDoc(userDoc(db), { compactedBelow: 3 }));
    await assertFails(updateDoc(userDoc(db), { createdAt: serverTimestamp() }));
    await assertFails(updateDoc(userDoc(db), { purging: true }));
    await assertFails(updateDoc(userDoc(db), { frozen: true }));
    await assertFails(updateDoc(userDoc(db), { v: 2 }));
    await assertFails(setDoc(userDoc(db), { v: 1 }));
  });

  it('deviceCount moves by one, within 0 and the cap', async () => {
    const db = alice();
    await assertFails(updateDoc(userDoc(db), { deviceCount: 3 }));
    await assertSucceeds(updateDoc(userDoc(db), { deviceCount: 2 }));
    await assertSucceeds(updateDoc(userDoc(db), { deviceCount: 1 }));
    await assertSucceeds(updateDoc(userDoc(db), { deviceCount: 0 }));
    await assertFails(updateDoc(userDoc(db), { deviceCount: -1 }));
  });
});

describe('devices (§5.10)', () => {
  let backup;
  beforeEach(async () => { backup = await seedBackup(env, ALICE, { epoch: 3 }); });

  function join(db, deviceId, { count = 2, epoch = 3, ackedSeq = 0, skipCount = false } = {}) {
    const batch = writeBatch(db);
    batch.set(sub(db, `devices/${deviceId}`), {
      createdAt: serverTimestamp(), seenAt: serverTimestamp(), ackedSeq, epoch, ac: false, ct: bytes(90),
    });
    if (!skipCount) batch.update(userDoc(db), { deviceCount: count });
    return batch.commit();
  }

  it('a phone joins with deviceCount + 1 in the same transaction', async () => {
    await assertSucceeds(join(alice(), hex32()));
  });

  it('a join is denied without the count, with a wrong count, a stale epoch, an ackedSeq or a bad id', async () => {
    const db = alice();
    await assertFails(join(db, hex32(), { skipCount: true }));
    await assertFails(join(db, hex32(), { count: 3 }));
    await assertFails(join(db, hex32(), { epoch: 2 }));
    await assertFails(join(db, hex32(), { ackedSeq: 1 }));
    await assertFails(join(db, 'not-a-device-id'));
    await assertFails(join(db, hex32().toUpperCase()));
  });

  it('caps the account at 10 phones, or the entitlement\'s maxDevices', async () => {
    const db = alice();
    for (let n = 2; n <= 10; n++) await assertSucceeds(join(db, hex32(), { count: n }));
    await assertFails(join(db, hex32(), { count: 11 }));
    await seed(env, { [`entitlements/${ALICE}`]: { plan: 'pro', quotaBytes: 1, maxDevices: 11, until: null, source: 'promo' } });
    await assertSucceeds(join(db, hex32(), { count: 11 }));
    await assertFails(join(db, hex32(), { count: 12 }));
  });

  it('ackedSeq never falls within an epoch, and may fall only with the new server epoch', async () => {
    const db = alice();
    const ref = sub(db, `devices/${backup.deviceIds[0]}`);
    const update = (fields) => updateDoc(ref, { seenAt: serverTimestamp(), ...fields });
    await assertSucceeds(update({ ackedSeq: 40 }));
    await assertFails(update({ ackedSeq: 39 }));
    await assertSucceeds(update({ ackedSeq: 40, ac: true, ct: bytes(100) }));
    await seedConfig(env, { serverEpoch: 4 });
    await assertFails(update({ ackedSeq: 5, epoch: 5 }));          // not the server's epoch
    await assertFails(update({ ackedSeq: 5, epoch: 2 }));          // lower epoch
    await assertSucceeds(update({ ackedSeq: 5, epoch: 4 }));       // after a restore (§5.7 step 8)
    await assertFails(update({ ackedSeq: 4 }));
  });

  it('a device update needs seenAt = now, valid types and no other fields', async () => {
    const db = alice();
    const ref = sub(db, `devices/${backup.deviceIds[0]}`);
    await assertFails(updateDoc(ref, { ackedSeq: 1 }));                                     // seenAt not refreshed
    await assertFails(updateDoc(ref, { seenAt: Timestamp.fromMillis(1), ackedSeq: 1 }));
    await assertFails(updateDoc(ref, { seenAt: serverTimestamp(), ct: bytes(4097) }));
    await assertFails(updateDoc(ref, { seenAt: serverTimestamp(), ac: 'yes' }));
    await assertFails(updateDoc(ref, { seenAt: serverTimestamp(), createdAt: serverTimestamp() }));
    await assertFails(updateDoc(ref, { seenAt: serverTimestamp(), label: 'Pixel' }));
    await assertSucceeds(updateDoc(ref, { seenAt: serverTimestamp(), ct: bytes(4096) }));
  });

  it('removing a phone deletes its doc with deviceCount - 1', async () => {
    const db = alice();
    const ref = sub(db, `devices/${backup.deviceIds[0]}`);
    await assertFails(deleteDoc(ref));
    const batch = writeBatch(db);
    batch.delete(ref);
    batch.update(userDoc(db), { deviceCount: 0 });
    await assertSucceeds(batch.commit());
  });

  it('only the owner reads and lists devices', async () => {
    await assertSucceeds(getDocs(collection(alice(), `heycam_users/${ALICE}/devices`)));
    await assertFails(getDocs(collection(client(env, BOB), `heycam_users/${ALICE}/devices`)));
    await assertFails(getDoc(sub(alice({ verified: false }), `devices/${backup.deviceIds[0]}`)));
  });
});

describe('records and the push transaction (§5.6)', () => {
  beforeEach(async () => { await seedBackup(env, ALICE, { seq: 100 }); });

  it('an 8-item push is accepted: 16 access calls', async () => {
    const items = [];
    for (let i = 0; i < 6; i++) items.push(live(undefined, { b: [bid()] }));
    items.push((seq) => ({ rid: `${hex32()}t`, data: record(seq) }));
    items.push((seq) => ({ rid: hex32(), data: tombstone(seq) }));
    await assertSucceeds(push(alice(), items));
    const u = await getDoc(userDoc(alice()));
    if (u.data().seq !== 108) throw new Error(`seq ${u.data().seq}`);
  });

  it('9 items in one transaction are denied', async () => {
    const items = Array.from({ length: 9 }, () => live());
    await assertFails(push(alice(), items));
    // Nine records squeezed into a +8 seq range still fail: one of them repeats or leaves the range.
    await assertFails(push(alice(), items, { seqDelta: 8 }));
  });

  it('a record seq outside (old seq, new seq] is denied', async () => {
    const at = (seq) => () => ({ rid: hex32(), data: record(seq) });
    await assertFails(push(alice(), [at(100)], { seqDelta: 1 }));
    await assertFails(push(alice(), [at(99)], { seqDelta: 1 }));
    await assertFails(push(alice(), [at(102)], { seqDelta: 1 }));
    await assertSucceeds(push(alice(), [at(102)], { seqDelta: 2 }));
  });

  it('a record write without raising the user seq is denied', async () => {
    await assertFails(setDoc(sub(alice(), `records/${hex32()}`), record(101)));
  });

  it('a live record may be overwritten by a later push; a tombstone never changes', async () => {
    const rid = hex32();
    await assertSucceeds(push(alice(), [live(rid, { b: [bid()] })]));
    await assertSucceeds(push(alice(), [live(rid)]));
    await assertSucceeds(push(alice(), [(seq) => ({ rid, data: tombstone(seq) })]));
    await assertFails(push(alice(), [live(rid)]));
    await assertFails(push(alice(), [(seq) => ({ rid, data: tombstone(seq) })]));
  });

  it('no client deletes a record', async () => {
    const rid = hex32();
    await assertSucceeds(push(alice(), [live(rid)]));
    await assertFails(deleteDoc(sub(alice(), `records/${rid}`)));
  });

  it('a tombstone needs ct (at most 1 KiB) and no b', async () => {
    const t = (edit) => (seq) => {
      const data = { ...tombstone(seq), ...edit };
      for (const [k, v] of Object.entries(edit)) if (v === undefined) delete data[k];
      return { rid: hex32(), data };
    };
    await assertFails(push(alice(), [t({ ct: undefined })]));
    await assertFails(push(alice(), [t({ ct: 'text' })]));
    await assertFails(push(alice(), [t({ b: [bid()] })]));
    await assertFails(push(alice(), [t({ b: [] })]));
    await assertFails(push(alice(), [t({ ct: bytes(1025) })]));
    await assertSucceeds(push(alice(), [t({ ct: bytes(1024) })]));
  });

  it('a live record\'s ct is at most 256 KiB and b a list of at most 4', async () => {
    await assertFails(push(alice(), [live(undefined, { ct: 262145 })]));
    await assertSucceeds(push(alice(), [live(undefined, { ct: 262144 })]));
    await assertFails(push(alice(), [live(undefined, { b: [bid(), bid(), bid(), bid(), bid()] })]));
    await assertFails(push(alice(), [live(undefined, { b: bid() })]));
    await assertSucceeds(push(alice(), [live(undefined, { b: [bid(), bid(), bid(), bid()] })]));
    await assertSucceeds(push(alice(), [live(undefined, { b: [] })]));
  });

  it('rid, kv, t, types and fields are checked', async () => {
    const r = (rid, edit = {}) => (seq) => ({ rid, data: { ...record(seq), ...edit } });
    await assertFails(push(alice(), [r('not-hex')]));
    await assertFails(push(alice(), [r(`${hex32()}x`)]));
    await assertFails(push(alice(), [r(hex32().toUpperCase())]));
    await assertFails(push(alice(), [r(hex32(), { kv: 2 })]));
    await assertFails(push(alice(), [r(hex32(), { t: Timestamp.fromMillis(5) })]));
    await assertFails(push(alice(), [r(hex32(), { del: 'no' })]));
    await assertFails(push(alice(), [r(hex32(), { title: 'plain text' })]));
    await assertFails(push(alice(), [(seq) => ({ rid: hex32(), data: { ...record(seq), seq: `${seq}` } })]));
    await assertSucceeds(push(alice(), [r(`${hex32()}t`)]));
  });

  it('only the verified owner reads, lists and writes records', async () => {
    const rid = hex32();
    await assertSucceeds(push(alice(), [live(rid)]));
    await assertSucceeds(getDocs(query(collection(alice(), `heycam_users/${ALICE}/records`),
      where('seq', '>', 0), orderBy('seq'))));
    await assertFails(getDoc(sub(client(env, BOB), `records/${rid}`)));
    await assertFails(getDocs(collection(client(env, BOB), `heycam_users/${ALICE}/records`)));
    await assertFails(push(alice({ verified: false }), [live()]));
    await assertFails(push(client(env, BOB), [live()], { uid: ALICE }));
  });
});

describe('blobs and usage (§5.5)', () => {
  beforeEach(async () => { await seedBackup(env, ALICE, { usedBytes: 1000 }); });

  function create(db, id, blob, usedBytes) {
    const batch = writeBatch(db);
    batch.set(sub(db, `blobs/${id}`), blob);
    if (usedBytes !== undefined) batch.update(sub(db, 'meta/usage'), { usedBytes });
    return batch.commit();
  }

  it('a blob doc is created with the exact usage increment', async () => {
    await assertSucceeds(create(alice(), bid(), newBlob(500), 1500));
  });

  it('a blob doc without the usage update, or with another amount, is denied', async () => {
    const db = alice();
    await assertFails(create(db, bid(), newBlob(500)));
    await assertFails(create(db, bid(), newBlob(500), 1499));
    await assertFails(create(db, bid(), newBlob(500), 1501));
  });

  it('a blob over the quota is denied (default 1 GiB, or the entitlement)', async () => {
    const db = alice();
    const GiB = 1073741824;
    await seed(env, { [`heycam_users/${ALICE}/meta/usage`]: { usedBytes: GiB - 100 } });
    await assertFails(create(db, bid(), newBlob(101), GiB + 1));
    await assertSucceeds(create(db, bid(), newBlob(100), GiB));
    await seed(env, {
      [`heycam_users/${ALICE}/meta/usage`]: { usedBytes: 1000 },
      [`entitlements/${ALICE}`]: { plan: 'free', quotaBytes: 2000, maxDevices: 10, until: null, source: 'promo' },
    });
    await assertSucceeds(create(db, bid(), newBlob(1000), 2000));
    await assertFails(create(db, bid(), newBlob(1), 2001));
  });

  it('size, md5, state, times and the bid are checked', async () => {
    const db = alice();
    const bad = (edit, used = 1500) => create(db, bid(), { ...newBlob(500), ...edit }, used);
    await assertFails(create(db, bid(), newBlob(0), 1000));
    await assertFails(create(db, bid(), { ...newBlob(33619969) }, 1000 + 33619969));
    await assertFails(bad({ size: 500.5 }, 1500.5));
    await assertFails(bad({ md5: 'short' }));
    await assertFails(bad({ md5: 'x'.repeat(25) }));
    await assertFails(bad({ state: 'ok' }));
    await assertFails(bad({ state: 'gc' }));
    await assertFails(bad({ refAt: serverTimestamp() }));
    await assertFails(bad({ unrefSince: null }));
    await assertFails(bad({ createdAt: Timestamp.fromMillis(1) }));
    await assertFails(bad({ extra: 1 }));
    await assertFails(create(db, 'NOT-A-UUID', newBlob(500), 1500));
    await assertFails(create(db, bid().toUpperCase(), newBlob(500), 1500));
    await assertSucceeds(create(db, bid(), newBlob(33619968), 1000 + 33619968));
  });

  it('no client deletes a blob doc', async () => {
    const id = bid();
    await assertSucceeds(create(alice(), id, newBlob(500), 1500));
    await assertFails(deleteDoc(sub(alice(), `blobs/${id}`)));
  });

  it('state moves up → ok/bad and ok → up/bad, and never into or out of gc, or out of bad', async () => {
    const db = alice();
    const states = async (from, to) => {
      const id = bid();
      await seed(env, { [`heycam_users/${ALICE}/blobs/${id}`]: { ...newBlob(10), state: from, createdAt: ago(MIN), unrefSince: ago(MIN) } });
      return updateDoc(sub(db, `blobs/${id}`), { state: to });
    };
    await assertSucceeds(states('up', 'ok'));
    await assertSucceeds(states('up', 'bad'));
    await assertSucceeds(states('ok', 'up'));
    await assertSucceeds(states('ok', 'bad'));
    await assertFails(states('up', 'gc'));
    await assertFails(states('ok', 'gc'));
    await assertFails(states('gc', 'up'));
    await assertFails(states('gc', 'ok'));
    await assertFails(states('bad', 'up'));
    await assertFails(states('bad', 'ok'));
    await assertFails(states('up', 'gone'));
  });

  it('refAt is set to now, alone, on an up or ok blob only', async () => {
    const db = alice();
    const ref = async (state, value = serverTimestamp(), extra = {}) => {
      const id = bid();
      await seed(env, { [`heycam_users/${ALICE}/blobs/${id}`]: { ...newBlob(10), state, createdAt: ago(MIN), unrefSince: ago(MIN) } });
      return updateDoc(sub(db, `blobs/${id}`), { refAt: value, ...extra });
    };
    await assertSucceeds(ref('up'));
    await assertSucceeds(ref('ok'));
    await assertFails(ref('gc'));
    await assertFails(ref('bad'));
    await assertFails(ref('ok', Timestamp.fromMillis(Date.now() + 86400000)));
    await assertFails(ref('ok', serverTimestamp(), { unrefSince: null }));
    await assertFails(ref('up', serverTimestamp(), { state: 'ok' }));
  });

  it('size, md5 and the times of a blob doc never change', async () => {
    const db = alice();
    const id = bid();
    await seed(env, { [`heycam_users/${ALICE}/blobs/${id}`]: { ...newBlob(10), createdAt: ago(MIN), unrefSince: ago(MIN) } });
    await assertFails(updateDoc(sub(db, `blobs/${id}`), { size: 11 }));
    await assertFails(updateDoc(sub(db, `blobs/${id}`), { md5: 'A'.repeat(24) }));
    await assertFails(updateDoc(sub(db, `blobs/${id}`), { unrefSince: null }));
  });

  it('usage only grows, up to the quota; the client never lowers, creates or deletes it', async () => {
    const db = alice();
    await assertFails(updateDoc(sub(db, 'meta/usage'), { usedBytes: 999 }));
    await assertFails(updateDoc(sub(db, 'meta/usage'), { usedBytes: 1000 }));
    await assertFails(updateDoc(sub(db, 'meta/usage'), { usedBytes: 1073741825 }));
    await assertFails(updateDoc(sub(db, 'meta/usage'), { usedBytes: 2000, note: 'x' }));
    await assertFails(deleteDoc(sub(db, 'meta/usage')));
    await assertFails(setDoc(sub(db, 'meta/usage'), { usedBytes: 0 }));
    await assertSucceeds(updateDoc(sub(db, 'meta/usage'), { usedBytes: 1001 }));
  });

  it('only the owner reads blobs and usage', async () => {
    await assertSucceeds(getDocs(query(collection(alice(), `heycam_users/${ALICE}/blobs`), where('state', '==', 'up'))));
    await assertSucceeds(getDoc(sub(alice(), 'meta/usage')));
    await assertFails(getDoc(sub(client(env, BOB), 'meta/usage')));
    await assertFails(getDocs(collection(client(env, BOB), `heycam_users/${ALICE}/blobs`)));
  });
});

describe('meta/purge and keys/recovery need a recent sign-in (§4.5)', () => {
  beforeEach(async () => { await seedBackup(env, ALICE); });

  const purge = (db, edit = {}) => setDoc(sub(db, 'meta/purge'), { requestedAt: serverTimestamp(), ...edit });

  it('a purge request with a sign-in in the last 5 minutes is accepted, once', async () => {
    await assertSucceeds(purge(alice({ signedInSecondsAgo: 240 })));
    await assertFails(updateDoc(sub(alice(), 'meta/purge'), { requestedAt: serverTimestamp() }));
    await assertFails(deleteDoc(sub(alice(), 'meta/purge')));
    await assertSucceeds(getDoc(sub(alice(), 'meta/purge')));
  });

  it('a purge request without a recent sign-in is denied', async () => {
    await assertFails(purge(alice({ signedInSecondsAgo: 360 })));
    await assertFails(purge(alice({ signedInSecondsAgo: 3600 })));
  });

  it('a purge request with other fields or times, or without a backup, is denied', async () => {
    await assertFails(purge(alice(), { requestedAt: Timestamp.fromMillis(0) }));
    await assertFails(purge(alice(), { reason: 'x' }));
    await assertFails(purge(client(env, BOB)));
    await assertFails(setDoc(doc(client(env, BOB), `heycam_users/${BOB}/meta/purge`), { requestedAt: serverTimestamp() }));
  });

  const rotate = (db, edit = {}) => setDoc(sub(db, 'keys/recovery'), {
    wrapped: bytes(640, 1), epoch: 2, kdf: 'hkdf-sha256-v1', createdAt: serverTimestamp(), commit: bytes(32, 1), ...edit,
  }, { merge: true });

  it('a key rotation raises the epoch by exactly one, with a recent sign-in', async () => {
    const db = alice({ signedInSecondsAgo: 60 });
    await assertFails(rotate(alice({ signedInSecondsAgo: 600 })));
    await assertFails(rotate(db, { epoch: 3 }));                   // epoch skip
    await assertFails(rotate(db, { epoch: 1 }));
    await assertSucceeds(rotate(db));
    await assertSucceeds(rotate(db, { epoch: 3 }));
  });

  it('a key rotation keeps the backupId and the limits', async () => {
    const db = alice();
    await assertFails(rotate(db, { backupId: hex32() }));
    await assertFails(rotate(db, { wrapped: bytes(8193) }));
    await assertFails(rotate(db, { commit: bytes(65) }));
    await assertFails(rotate(db, { kdf: 'none' }));
    await assertFails(rotate(db, { createdAt: Timestamp.fromMillis(1) }));
    await assertFails(rotate(db, { note: 'x' }));
    await assertSucceeds(rotate(db, { wrapped: bytes(8192), commit: bytes(64) }));
  });

  it('keys/recovery is never created outside the create path, deleted, or read by others', async () => {
    const db = alice();
    await assertFails(deleteDoc(sub(db, 'keys/recovery')));
    await assertFails(getDoc(sub(client(env, BOB), 'keys/recovery')));
    await assertSucceeds(getDoc(sub(db, 'keys/recovery')));
    await env.withSecurityRulesDisabled(async (ctx) => deleteDoc(sub(ctx.firestore(), 'keys/recovery')));
    const { backupId } = (await getDoc(userDoc(db))).data();
    await assertFails(setDoc(sub(db, 'keys/recovery'), {
      wrapped: bytes(600), epoch: 1, kdf: 'hkdf-sha256-v1', createdAt: serverTimestamp(), backupId, commit: bytes(32),
    }));
  });
});

for (const flag of ['purging', 'frozen']) {
  describe(`every client write is denied while ${flag}`, () => {
    let backup;
    const rid = hex32();
    const blobId = bid();
    beforeEach(async () => {
      backup = await seedBackup(env, ALICE, {
        seq: 5, usedBytes: 100,
        extra: {
          [`heycam_users/${ALICE}/records/${rid}`]: { seq: 5, del: false, kv: 1, t: Timestamp.now(), ct: bytes(10), b: [blobId] },
          [`heycam_users/${ALICE}/blobs/${blobId}`]: { ...newBlob(100), createdAt: ago(MIN), unrefSince: ago(MIN), state: 'ok' },
        },
      });
      await seed(env, { [`heycam_users/${ALICE}`]: {
        v: 1, seq: 5, compactedBelow: 0, deviceCount: 1, createdAt: Timestamp.now(), backupId: backup.backupId, [flag]: true,
      } });
    });

    it('records, seq, deviceCount, usage, blobs, devices, keys and purge requests', async () => {
      const db = alice();
      await assertFails(push(db, [live(rid)]));
      await assertFails(push(db, [live()]));
      await assertFails(updateDoc(userDoc(db), { seq: 6 }));
      await assertFails(updateDoc(userDoc(db), { deviceCount: 2 }));
      await assertFails(updateDoc(sub(db, 'meta/usage'), { usedBytes: 200 }));
      const batch = writeBatch(db);
      batch.set(sub(db, `blobs/${bid()}`), newBlob(100));
      batch.update(sub(db, 'meta/usage'), { usedBytes: 200 });
      await assertFails(batch.commit());
      await assertFails(updateDoc(sub(db, `blobs/${blobId}`), { state: 'up' }));
      await assertFails(updateDoc(sub(db, `blobs/${blobId}`), { state: 'bad' }));
      const join = writeBatch(db);
      join.set(sub(db, `devices/${hex32()}`), {
        createdAt: serverTimestamp(), seenAt: serverTimestamp(), ackedSeq: 0, epoch: 3, ac: true, ct: bytes(9),
      });
      join.update(userDoc(db), { deviceCount: 2 });
      await assertFails(join.commit());
      await assertFails(updateDoc(sub(db, `devices/${backup.deviceIds[0]}`), { seenAt: serverTimestamp(), ackedSeq: 5 }));
      const remove = writeBatch(db);
      remove.delete(sub(db, `devices/${backup.deviceIds[0]}`));
      remove.update(userDoc(db), { deviceCount: 0 });
      await assertFails(remove.commit());
      await assertFails(setDoc(sub(db, 'keys/recovery'), {
        wrapped: bytes(600), epoch: 2, kdf: 'hkdf-sha256-v1', createdAt: serverTimestamp(), backupId: backup.backupId,
        commit: bytes(32),
      }));
      await assertFails(setDoc(sub(db, 'meta/purge'), { requestedAt: serverTimestamp() }));
      // A push that also stamps refAt on its blob is denied as a whole.
      await assertFails(runTransaction(db, async (tx) => {
        const u = await tx.get(userDoc(db));
        tx.set(sub(db, `records/${hex32()}`), record(u.data().seq + 1, { b: [blobId] }));
        tx.update(sub(db, `blobs/${blobId}`), { refAt: serverTimestamp() });
        tx.update(userDoc(db), { seq: u.data().seq + 1 });
      }));
      // Reads still work, so the phone can see why it stopped (§5.6 step 2).
      await assertSucceeds(getDoc(userDoc(db)));
      // The one exception, by design: a refAt stamp alone makes no access call (§7.1 budget), so it is not gated.
      // It only delays GC of that blob, and the purge deletes the doc anyway.
      await assertSucceeds(updateDoc(sub(db, `blobs/${blobId}`), { refAt: serverTimestamp() }));
    });
  });
}
