// The Admin SDK objects the shared code receives (purge.js, refs.js, gc.js, maintenance.js take a `ctx` instead of
// importing firebase-admin, so the owner scripts in ../../admin can run the same code with their own copy).
import { getApps, initializeApp } from 'firebase-admin/app';
import { getAuth } from 'firebase-admin/auth';
import { AggregateField, FieldValue, Timestamp, getFirestore } from 'firebase-admin/firestore';
import { getStorage } from 'firebase-admin/storage';

/**
 * Builds the context once per process. In Cloud Functions and the functions emulator, initializeApp() reads
 * FIREBASE_CONFIG (project and default bucket); tests pass `options` (projectId, storageBucket).
 */
export function adminContext(log, options) {
  const app = getApps()[0] ?? initializeApp(options);
  return {
    db: getFirestore(app),
    firestore: (database) => getFirestore(app, database),
    bucket: getStorage(app).bucket(),
    auth: getAuth(app),
    FieldValue,
    Timestamp,
    AggregateField,
    log,
  };
}
