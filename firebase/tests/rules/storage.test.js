// Rules matrix for storage.rules (design §5.5, §7.2), including the two facts §13.3 left UNVERIFIED: whether
// request.resource.size and request.resource.md5Hash are set when the rules judge a resumable upload.
import assert from 'node:assert/strict';
import { after, before, beforeEach, describe, it } from 'node:test';
import { assertFails, assertSucceeds } from '@firebase/rules-unit-testing';
import { deleteObject, getBytes, getMetadata, listAll, ref, updateMetadata, uploadBytes, uploadBytesResumable } from 'firebase/storage';
import { Timestamp } from 'firebase/firestore';
import { BUCKET, ago, bid, clientStorage, hex32, md5, rulesEnv, seed, seedBackup, seedConfig } from '../helpers.js';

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
async function backupWithBlob(bytes, { state = 'up', size = bytes.length, md5Value = md5(bytes), user = {} } = {}) {
  const id = bid();
  const { backupId } = await seedBackup(env, ALICE, {
    user,
    extra: {
      [`heycam_users/${ALICE}/blobs/${id}`]: {
        size, state, createdAt: ago(MIN), unrefSince: ago(MIN), refAt: null, md5: md5Value,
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
  it('is allowed once for an "up" blob doc of the same size and md5 (multipart upload)', async () => {
    const bytes = payload(1000);
    const { backupId, id } = await backupWithBlob(bytes);
    await assertSucceeds(uploadBytes(ref(clientStorage(env, ALICE), path(backupId, id)), bytes, TYPE));
  });

  it('is allowed for a resumable upload: size and md5Hash are both set when the rules run (emulator)', async () => {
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

  it('is denied when the md5 differs from the blob doc, for either protocol', async () => {
    const small = payload(1000);
    let b = await backupWithBlob(small, { md5Value: md5(payload(1000, 4)) });
    await assertFails(uploadBytes(ref(clientStorage(env, ALICE), path(b.backupId, b.id)), small, TYPE));
    // §5.5 step 1.3: a resumed session with re-encrypted bytes has the right size and the wrong md5.
    const large = payload(300 * 1024);
    b = await backupWithBlob(large, { md5Value: md5(payload(300 * 1024, 4)) });
    await assertFails(resumable(ref(clientStorage(env, ALICE), path(b.backupId, b.id)), large));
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
    await assertFails(updateMetadata(r, { contentType: 'application/octet-stream', customMetadata: { a: 'b' } }));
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
