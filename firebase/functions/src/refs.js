// Server-computed blob references (design §5.5, graft 1). Only the server decides that a blob is unreferenced, and
// only from live records: tombstones carry no `b`.
//
// ctx: { db, FieldValue }.

/**
 * Brings blobs/{bid}.unrefSince up to date with the records that reference it now: null while any live record
 * lists the bid in `b`, else the time it became unreferenced. Reads current state, so duplicate or reordered
 * trigger deliveries are harmless. Uses update, never set: a deleted blob doc stays deleted.
 */
export async function recomputeRef(ctx, uid, bid, { recordDeleted }) {
  const { db, FieldValue } = ctx;
  const userRef = db.doc(`heycam_users/${uid}`);
  if (recordDeleted) {                                // recursiveDelete fires this for every record it removes
    const user = await userRef.get();
    if (!user.exists || user.get('purging')) return;
  }
  const blobRef = userRef.collection('blobs').doc(bid);
  const refs = userRef.collection('records').where('b', 'array-contains', bid).limit(1);
  try {
    await db.runTransaction(async (tx) => {
      // The reference query runs inside the transaction, so a record written meanwhile makes it retry.
      const referenced = !(await tx.get(refs)).empty;
      const blob = await tx.get(blobRef);
      if (!blob.exists) return;
      const unrefSince = blob.get('unrefSince') ?? null;
      const refAt = blob.get('refAt') ?? null;
      if (referenced) {
        if (unrefSince !== null) tx.update(blobRef, { unrefSince: null });
      } else if (unrefSince === null || (refAt !== null && refAt.toMillis() >= unrefSince.toMillis())) {
        // Unreferenced since now. A refAt after the recorded unrefSince means a record used the blob after that
        // time, so the old value would start the 14-day grace too early (and GC would skip the blob for good).
        tx.update(blobRef, { unrefSince: FieldValue.serverTimestamp() });
      }
    });
  } catch (e) {
    if (e.code !== 5 /* NOT_FOUND */) throw e;
  }
}
