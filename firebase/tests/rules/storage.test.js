// Rules matrix for storage.rules (design §5.5, §7.2), including the two facts §13.3 left UNVERIFIED: whether
// request.resource.size and request.resource.md5Hash are set when the rules judge a resumable upload.
import assert from 'node:assert/strict';
import { after, before, beforeEach, describe, it } from 'node:test';
import { assertFails, assertSucceeds, initializeTestEnvironment } from '@firebase/rules-unit-testing';
import { deleteObject, getBytes, getMetadata, listAll, ref, updateMetadata, uploadBytes, uploadBytesResumable } from 'firebase/storage';
import { Timestamp } from 'firebase/firestore';
import { BUCKET, PROJECT, ago, bid, claims, clientStorage, hex32, md5, rulesEnv, seed, seedBackup, seedConfig } from '../helpers.js';

const ALICE = 'alice0000000000000000000001';
const BOB = 'bob00000000000000000000000002';
const TYPE = { contentType: 'application/octet-stream' };
const MIN = 60 * 1000;

let env;
before(async () => { env = await rulesEnv(); });
after(async () => { await env.cleanup(); });
beforeEach(async () => {
  await env.clearFirestore();
  await seedConfig(env);
});

const payload = (n, fill = 3) => new Uint8Array(n).fill(fill);
const path = (backupId, id, uid = ALICE) => `heycam/u/${uid}/${backupId}/b/${id}`;

/** A backup with one blob doc for `bytes`; returns { backupId, id }. */
async function backupWithBlob(bytes, { state = 'up', size = bytes.length, md5Value = md5(bytes), refAt = null, user = {} } = {}) {
  const id = bid();
  const { backupId } = await seedBackup(env, ALICE, {
    user,
    extra: {
      [`heycam_users/${ALICE}/blobs/${id}`]: {
        size, state, createdAt: ago(MIN), unrefSince: refAt === null ? ago(MIN) : null, refAt, md5: md5Value,
      },
    },
  });
  return { backupId, id };
}

/** Uploads with the resumable protocol and returns the result; fails the test if the SDK chose multipart. */
async function resumable(storageRef, bytes, metadata = TYPE) {
  const protocols = [];
  const original = globalThis.fetch;
  globalThis.fetch = (url, init) => {
    protocols.push(init?.headers?.['X-Goog-Upload-Protocol']);
    return original(url, init);
  };
  try {
    return await uploadBytesResumable(storageRef, bytes, metadata);
  } finally {
    globalThis.fetch = original;
    assert.ok(protocols.includes('resumable'), `not a resumable upload: ${protocols.join(' ')}`);
  }
}

describe('creating a blob object', () => {
  it('is allowed for an "up" blob doc of the same size (multipart upload)', async () => {
    const bytes = payload(1000);
    const { backupId, id } = await backupWithBlob(bytes);
    await assertSucceeds(uploadBytes(ref(clientStorage(env, ALICE), path(backupId, id)), bytes, TYPE));
  });

  it('is allowed for a resumable upload, whose result carries the md5 the phone compares (§5.5 step 4)', async () => {
    const bytes = payload(300 * 1024 + 17);
    const { backupId, id } = await backupWithBlob(bytes);
    const result = await resumable(ref(clientStorage(env, ALICE), path(backupId, id)), bytes);
    assert.equal(Number(result.metadata.size), bytes.length);
    assert.equal(result.metadata.md5Hash, md5(bytes));
  });

  it('is denied when the size differs from the blob doc, for either protocol', async () => {
    const small = payload(1000);
    let b = await backupWithBlob(small, { size: 999 });
    await assertFails(uploadBytes(ref(clientStorage(env, ALICE), path(b.backupId, b.id)), small, TYPE));
    const large = payload(300 * 1024);
    b = await backupWithBlob(large, { size: large.length + 1 });
    await assertFails(resumable(ref(clientStorage(env, ALICE), path(b.backupId, b.id)), large));
  });

  it('a same-size re-encrypted upload for an "up" blob is allowed (heal §5.8, lost .enc §5.12)', async () => {
    // The blob doc keeps the md5 of the first encryption; a holder phone uploads a new one, other bytes, same size.
    const first = payload(1000, 4);
    const again = payload(1000);
    let b = await backupWithBlob(first, { refAt: ago(MIN) });
    const healed = await assertSucceeds(uploadBytes(ref(clientStorage(env, ALICE), path(b.backupId, b.id)), again, TYPE));
    assert.equal(healed.metadata.md5Hash, md5(again));
    assert.notEqual(healed.metadata.md5Hash, md5(first));
    const large = payload(300 * 1024);
    b = await backupWithBlob(payload(300 * 1024, 4), { refAt: ago(MIN) });
    await assertSucceeds(resumable(ref(clientStorage(env, ALICE), path(b.backupId, b.id)), large));
  });

  it('is denied with another content type', async () => {
    const bytes = payload(1000);
    const { backupId, id } = await backupWithBlob(bytes);
    const r = ref(clientStorage(env, ALICE), path(backupId, id));
    await assertFails(uploadBytes(r, bytes, { contentType: 'image/jpeg' }));
    await assertFails(uploadBytes(r, bytes, { contentType: 'application/octet-stream; charset=x' }));
    await assertSucceeds(uploadBytes(r, bytes, TYPE));
  });

  it('is denied unless the blob doc is "up"', async () => {
    const bytes = payload(1000);
    for (const state of ['ok', 'gc', 'bad']) {
      const { backupId, id } = await backupWithBlob(bytes, { state });
      await assertFails(uploadBytes(ref(clientStorage(env, ALICE), path(backupId, id)), bytes, TYPE));
    }
  });

  it('is denied without a blob doc or a user doc', async () => {
    const bytes = payload(1000);
    const { backupId } = await seedBackup(env, ALICE);
    await assertFails(uploadBytes(ref(clientStorage(env, ALICE), path(backupId, bid())), bytes, TYPE));
    await assertFails(uploadBytes(ref(clientStorage(env, BOB), path(hex32(), bid(), BOB)), bytes, TYPE));
  });

  it('is denied under another backupId (an old backup\'s path)', async () => {
    const bytes = payload(1000);
    const { id } = await backupWithBlob(bytes);
    await assertFails(uploadBytes(ref(clientStorage(env, ALICE), path(hex32(), id)), bytes, TYPE));
  });

  it('is denied while purging or frozen', async () => {
    const bytes = payload(1000);
    for (const flag of ['purging', 'frozen']) {
      const { backupId, id } = await backupWithBlob(bytes, { user: { [flag]: true } });
      await assertFails(uploadBytes(ref(clientStorage(env, ALICE), path(backupId, id)), bytes, TYPE));
    }
  });

  it('is denied for another uid, an unverified email or no sign-in', async () => {
    const bytes = payload(1000);
    const { backupId, id } = await backupWithBlob(bytes);
    await assertFails(uploadBytes(ref(clientStorage(env, BOB), path(backupId, id)), bytes, TYPE));
    await assertFails(uploadBytes(ref(clientStorage(env, ALICE, { verified: false }), path(backupId, id)), bytes, TYPE));
    await assertFails(uploadBytes(ref(env.unauthenticatedContext().storage(`gs://${BUCKET}`), path(backupId, id)), bytes, TYPE));
  });

  it('is denied above 33,619,968 bytes even when the blob doc agrees', async () => {
    const bytes = payload(33619969, 1);
    const { backupId, id } = await backupWithBlob(bytes);
    await assertFails(resumable(ref(clientStorage(env, ALICE), path(backupId, id)), bytes));
  });
});

describe('an existing blob object', () => {
  let r;
  let bytes;
  let ids;
  beforeEach(async () => {
    bytes = payload(1000);
    ids = await backupWithBlob(bytes);
    r = ref(clientStorage(env, ALICE), path(ids.backupId, ids.id));
    await uploadBytes(r, bytes, TYPE);
  });

  it('is read by its owner only', async () => {
    assert.deepEqual(new Uint8Array(await assertSucceeds(getBytes(r))), bytes);
    await assertSucceeds(getMetadata(r));
    await assertFails(getBytes(ref(clientStorage(env, BOB), path(ids.backupId, ids.id))));
    await assertFails(getBytes(ref(clientStorage(env, ALICE, { verified: false }), path(ids.backupId, ids.id))));
  });

  it('is never replaced, even when its blob doc is "up" again', async () => {
    await seed(env, { [`heycam_users/${ALICE}/blobs/${ids.id}`]: {
      size: bytes.length, state: 'up', createdAt: ago(MIN), unrefSince: Timestamp.now(), refAt: null, md5: md5(bytes),
    } });
    await assertFails(uploadBytes(r, bytes, TYPE));
    // A heal attempt by a second holder (other bytes, same size) is denied too: the object exists (§5.8).
    await assertFails(uploadBytes(r, payload(bytes.length, 9), TYPE));
    await assertFails(updateMetadata(r, { contentType: 'application/octet-stream', customMetadata: { a: 'b' } }));
    assert.deepEqual(new Uint8Array(await getBytes(r)), bytes);
  });

  it('is never deleted or listed by a client', async () => {
    await assertFails(deleteObject(r));
    await assertFails(listAll(ref(clientStorage(env, ALICE), `heycam/u/${ALICE}/${ids.backupId}/b`)));
  });
});

describe('everything else in the bucket', () => {
  it('is closed', async () => {
    const s = clientStorage(env, ALICE);
    await assertFails(uploadBytes(ref(s, `heycam/u/${ALICE}/x`), payload(10), TYPE));
    await assertFails(uploadBytes(ref(s, `users/${ALICE}/photo.jpg`), payload(10), TYPE));
    await assertFails(getBytes(ref(s, `heycam/u/${ALICE}/x`)));
  });
});

describe('what the Storage emulator gives the rules (design §13.3)', () => {
  // A probe rule set, loaded for the last test of this file: it allows an upload only if request.resource.md5Hash
  // equals the md5 the client states in its metadata. storage.rules itself does not check the md5 (its comment says
  // why), so this keeps the fact for Gate B.
  const PROBE = `rules_version = '2';
service firebase.storage {
  match /b/{bucket}/o {
    match /probe/{name} { allow create: if request.resource.md5Hash == request.resource.metadata.expect; }
  }
}`;
  let probe;
  before(async () => { probe = await initializeTestEnvironment({ projectId: PROJECT, storage: { rules: PROBE } }); });
  after(async () => {
    await probe.cleanup();
    await (await rulesEnv()).cleanup();                   // storage.rules back in place for the next test file
  });

  it('request.resource.md5Hash is the md5 of the uploaded bytes, for a resumable upload too (emulator)', async () => {
    const s = probe.authenticatedContext(ALICE, claims()).storage(`gs://${BUCKET}`);
    const bytes = payload(300 * 1024 + 5);
    const meta = (expect) => ({ ...TYPE, customMetadata: { expect } });
    await assertSucceeds(uploadBytes(ref(s, `probe/${bid()}`), payload(1000), meta(md5(payload(1000)))));
    await assertFails(uploadBytes(ref(s, `probe/${bid()}`), payload(1000), meta(md5(payload(1000, 4)))));
    await assertSucceeds(resumable(ref(s, `probe/${bid()}`), bytes, meta(md5(bytes))));
    await assertFails(resumable(ref(s, `probe/${bid()}`), bytes, meta(md5(payload(bytes.length, 4)))));
  });
});
