// Identifiers the server builds paths from. Nothing here imports the Admin SDK, so the owner scripts in ../../admin
// share this code with their own firebase-admin.

export const BID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
export const HEX32 = /^[0-9a-f]{32}$/;

export const MINUTE = 60 * 1000;
export const HOUR = 60 * MINUTE;
export const DAY = 24 * HOUR;

/** A uid that is safe inside a Storage prefix: never empty, never a path separator, at most 128 characters. */
export function isUid(uid) {
  return typeof uid === 'string' && uid.length > 0 && uid.length <= 128 && !uid.includes('/') && uid !== '.' && uid !== '..';
}

/** Logs carry only the first 6 characters of a uid (design §7.3). */
export function short(uid) { return String(uid).slice(0, 6); }

// A uid as the first id after these, in a Firestore document path or a Storage object name (also URL-encoded, as
// Cloud Storage errors spell request URLs).
const UID_IN_PATH = /(heycam_users|entitlements|purges|heycam(?:\/|%2F)u)(\/|%2F)([^/%\s"'`?#&,;)\]]+)/gi;

/** `text` with every uid in a heycam path cut to 6 characters: for error messages that reach the logs. */
export function redact(text) {
  return String(text).replace(UID_IN_PATH, (_, head, sep, id) => `${head}${sep}${short(id)}`);
}

/**
 * `e` as a function may rethrow it: the runtime logs an uncaught error's message and stack in full, so both carry
 * shortened uids. `code` stays, for callers that test it.
 */
export function redactError(e) {
  const out = new Error(redact(e?.message ?? e));
  if (e?.code !== undefined) out.code = e.code;
  out.stack = redact(e?.stack ?? out.stack);
  return out;
}

export const userPrefix = (uid) => `heycam/u/${uid}/`;
export const backupPrefix = (uid, backupId) => `heycam/u/${uid}/${backupId}/`;
export const blobObject = (uid, backupId, bid) => `heycam/u/${uid}/${backupId}/b/${bid}`;

/** The valid bids a record references (`b`, plaintext, design §5.5). Anything else in `b` is ignored. */
export function recordBids(data) {
  if (!data || !Array.isArray(data.b)) return [];
  return [...new Set(data.b.filter((x) => typeof x === 'string' && BID.test(x)))];
}

/** The uid of a doc at heycam_users/{uid}/<collection>/{id}, or null for the same collection name elsewhere. */
export function heycamUidOf(ref) {
  const user = ref.parent.parent;
  return user && user.parent.id === 'heycam_users' && user.parent.parent === null ? user.id : null;
}

/** Runs `fn` over `items`, at most `limit` at a time; resolves when all are done, rejects on the first error. */
export async function inParallel(items, limit, fn) {
  let next = 0;
  const workers = Array.from({ length: Math.min(limit, items.length) }, async () => {
    while (next < items.length) {
      const item = items[next++];
      await fn(item);
    }
  });
  await Promise.all(workers);
}
