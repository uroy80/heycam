// Cloud Storage deletes for purges, GC and the orphan sweep. Only prefixes under heycam/u/ are ever deleted.
import { inParallel, redact } from './ids.js';

/** Deletes one object; a missing object is not an error. Returns whether it existed. */
export async function deleteObject(bucket, name) {
  try {
    await bucket.file(name).delete();
    return true;
  } catch (e) {
    if (e.code === 404) return false;
    throw e;
  }
}

// heycam/u/{uid}/ or heycam/u/{uid}/{backupId}/, and nothing wider.
const DELETABLE = /^heycam\/u\/[^/]+\/([0-9a-f]{32}\/)?$/;

/** Deletes every object under a user's or a backup's prefix. Returns the number deleted. */
export async function deletePrefix(bucket, prefix) {
  if (!DELETABLE.test(prefix) || prefix.includes('/./') || prefix.includes('/../')) {
    throw new Error(`refusing to delete prefix ${redact(JSON.stringify(prefix))}`);
  }
  let deleted = 0;
  const tried = new Set();
  for (;;) {
    const [files] = await bucket.getFiles({ prefix, maxResults: 1000, autoPaginate: false });
    const fresh = files.filter((f) => !tried.has(f.name));
    if (fresh.length === 0) {
      if (files.length === 0) return deleted;
      throw new Error(`objects under ${redact(prefix)} survive deletion`);
    }
    await inParallel(fresh, 16, async (f) => {
      tried.add(f.name);
      if (await deleteObject(bucket, f.name)) deleted += 1;
    });
  }
}

/** The "folders" directly under `prefix`, e.g. every heycam/u/{uid}/ under heycam/u/. */
export async function listPrefixes(bucket, prefix) {
  const out = [];
  let pageToken;
  do {
    const [, next, response] = await bucket.getFiles({ prefix, delimiter: '/', autoPaginate: false, maxResults: 1000, pageToken });
    out.push(...(response?.prefixes ?? []));
    pageToken = next?.pageToken;
  } while (pageToken);
  return out.sort();
}
