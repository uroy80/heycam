// heycam backup functions (design §7.3). All run in us-central1 as heycam-functions@<project> (created and granted
// its roles by the owner first, design §2.3 step 11). Deployed by hand from a firebase-YYYYMMDD-N tag, never from CI.
import { logger } from 'firebase-functions/logger';
import * as v1 from 'firebase-functions/v1';
import { setGlobalOptions } from 'firebase-functions/v2';
import { onDocumentCreated, onDocumentWritten } from 'firebase-functions/v2/firestore';
import { onSchedule } from 'firebase-functions/v2/scheduler';
import { adminContext } from './src/context.js';
import { runGc } from './src/gc.js';
import { recordBids, redactError, short } from './src/ids.js';
import { runMaintenance } from './src/maintenance.js';
import { purgeUser } from './src/purge.js';
import { recomputeRef } from './src/refs.js';

// "name@" is completed to name@<project>.iam.gserviceaccount.com by the Firebase CLI, so one value serves prod and dev.
const SERVICE_ACCOUNT = 'heycam-functions@';
const REGION = 'us-central1';

setGlobalOptions({ region: REGION, serviceAccount: SERVICE_ACCOUNT });

let ctx;
const context = () => (ctx ??= adminContext(logger));

// The runtime logs an uncaught error's message and stack in full; rethrown here, they carry 6-character uids (§7.3).
async function guarded(fn) {
  try {
    return await fn();
  } catch (e) {
    throw redactError(e);
  }
}

// 1st gen on purpose: the 2nd-gen auth trigger is Preview. Single Admin deleteUser calls and in-app deletions fire
// it; bulk deleteUsers never does, so nothing here uses it. Misses are caught by the orphan sweep.
export const onAuthUserDeleted = v1
  .runWith({ failurePolicy: true, timeoutSeconds: 540, memory: '256MB', serviceAccount: SERVICE_ACCOUNT })
  .region(REGION)
  .auth.user()
  .onDelete(async (user) => {
    await guarded(() => purgeUser(context(), user.uid, { account: true }));
  });

// "Delete backup" and "Start over": the app (or purge-backup.mjs) creates heycam_users/{uid}/meta/purge.
export const onBackupPurgeRequested = onDocumentCreated(
  { document: 'heycam_users/{uid}/meta/purge', retry: true, timeoutSeconds: 540 },
  async (event) => {
    const requestedAt = event.data?.get('requestedAt');
    if (!requestedAt || typeof requestedAt.isEqual !== 'function') {
      logger.warn('purge request without requestedAt ignored', { uid: short(event.params.uid) });
      return;
    }
    await guarded(() => purgeUser(context(), event.params.uid, { account: false, requestedAt }));
  },
);

// Server-computed blob references (design §5.5 step 3).
export const onRecordWritten = onDocumentWritten(
  { document: 'heycam_users/{uid}/records/{rid}', retry: true, memory: '256MiB', cpu: 'gcf_gen1' },
  async (event) => {
    const before = event.data?.before;
    const after = event.data?.after;
    const bids = new Set([...recordBids(before?.data()), ...recordBids(after?.data())]);
    await guarded(async () => {
      for (const bid of bids) {
        await recomputeRef(context(), event.params.uid, bid, { recordDeleted: !after?.exists });
      }
    });
  },
);

export const gc = onSchedule(
  { schedule: 'every 1 hours', timeoutSeconds: 540, memory: '512MiB' },
  async () => {
    await guarded(() => runGc(context()));
  },
);

export const maintenance = onSchedule(
  { schedule: 'every day 03:30', timeZone: 'Asia/Kolkata', timeoutSeconds: 540, memory: '512MiB' },
  async () => {
    await guarded(() => runMaintenance(context()));
  },
);
