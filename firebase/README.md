# heycam server side (Firebase)

Security rules, indexes, Cloud Functions and owner scripts for heycam's optional account and end-to-end encrypted
backup. The design is `.work/account-sync/DESIGN.md` (§5, §7, §8, §12); this file is the runbook.

Nothing here is deployed by CI. The owner deploys from a git tag, on their own Mac, with their own Google login.
No service-account key file is ever created.

| Path | What |
|---|---|
| `firebase.json`, `.firebaserc` | Deploy targets and emulator ports. Aliases: `prod` = `edgr-accounts`, `dev` = `edgr-dev`, `demo` = `demo-heycam` (emulators only) |
| `firestore.rules`, `storage.rules` | Per-uid isolation, the gap-free `seq` feed, final tombstones, exact usage increments, no client deletes, `backupId`, epochs, the device cap, quotas, `purging` / `frozen` |
| `firestore.indexes.json` | The compaction index and the GC field overrides |
| `firestore.rules.killswitch`, `storage.rules.killswitch`, `firebase.killswitch.json` | Deny-all rules for an immediate stop (config/heycam stays readable) |
| `functions/` | `onAuthUserDeleted` (1st gen), `onBackupPurgeRequested`, `onRecordWritten`, `gc` (hourly), `maintenance` (daily 03:30 IST). Node 22, us-central1, service account `heycam-functions` |
| `admin/` | Owner scripts (below) |
| `tests/` | Rules matrix, server code, owner scripts and triggers, on the Local Emulator Suite |

Each of `.`, `functions/`, `tests/` and `admin/` has its own `package.json` and committed lockfile. Versions follow
the repo rule (newest stable at least 14 days old; the lockfiles were resolved with `npm install --before`), and
Dependabot proposes updates after the same 14 days.

## Set up a checkout

Node 22 and Java 21 (`export JAVA_HOME=$(/usr/libexec/java_home -v 21)` on the Mac).

```sh
cd firebase
npm ci --ignore-scripts
npm ci --ignore-scripts --prefix functions
npm ci --ignore-scripts --prefix tests
npm ci --ignore-scripts --prefix admin
```

`npx --no firebase …` always runs the firebase-tools pinned in `package-lock.json` (15.33.0) and never downloads
another version.

## Tests

The same two runs as CI's "Rules and functions" job, from `firebase/`. The first run downloads the emulator JARs
(about 190 MB) to `~/.cache/firebase/emulators`.

```sh
npx --no firebase emulators:exec --only auth,firestore,storage --project demo-heycam "npm test"
npx --no firebase emulators:exec --only auth,firestore,storage,functions --project demo-heycam "npm run test:triggers"
```

The first runs `tests/rules` (every allow and deny of both rules files and the kill-switch rules) and
`tests/server` (purge, GC, maintenance and blob references against the emulators, and every owner script run as
`node admin/<script>.mjs --project demo`). The second runs the deployed trigger wiring on the functions emulator.
The Firestore emulator listens on 8080, the port the app's debug build expects.

Facts the emulator runs settled (design §13.3), 2026-10-27, firebase-tools 15.33.0:

- `request.auth.token.auth_time` is visible to Firestore rules: a real Auth-emulator ID token passes
  `recentSignIn()`, a token signed in 6 minutes earlier does not.
- `let` inside a rules function compiles and works (`validRecord`).
- An 8-item push transaction (16 access calls) is accepted.
- The Storage emulator judges an upload once, when it finishes, with `request.resource.size` and
  `request.resource.md5Hash` computed from the bytes, for multipart and resumable uploads alike (a probe rule in
  `tests/rules/storage.test.js` keeps proving the md5 part).
- `storage.rules` still does not check the md5, unlike design §5.5's plan: a blob doc's md5 never changes, and a
  phone that heals a lost or bad object (§5.8) or re-encrypts after losing its `.enc` (§5.12) uploads a new
  encryption, the same size with other bytes. The app compares the md5 after every upload and marks a mismatch
  `bad`; GC then deletes that object and a phone holding the file uploads it again.
- The emulator also judges a replacement as a create, so the create rule says `resource == null`.
- An aggregate query inside an Admin transaction works, and a reconcile racing client increments loses none.
- The functions emulator fires the 1st-gen `onDelete` auth trigger for an Auth REST deletion.
- A push transaction that races a GC finds the blob in state `gc` at commit and is denied (PERMISSION_DENIED,
  not a retryable conflict).

Still to prove on a real project: whether a deletion in the Firebase console fires `onAuthUserDeleted` (Gate A),
and that production, like the emulator, gives the rules a resumable upload's final `request.resource.size`
(Gate B: a phone's uploads to dev would be denied otherwise).

## Deploy

Before the first deploy, in each project: Firestore and Storage exist (design §2.2 steps 6 and 7), and the
`heycam-functions` service account exists with its roles (§2.3 step 11). The Firebase CLI makes it the Eventarc
trigger identity of the 2nd-gen functions, but grants `roles/run.invoker` and `roles/eventarc.eventReceiver` only to
the default compute service account, so step 11's grants are required: without them the triggers deploy as active
and then fail every event.

Every deploy is from a tag `firebase-YYYYMMDD-N` (N counts from 1 on each day), so a rollback is a redeploy of the
previous tag. These tags never start `release.yml` (it builds `v*` tags only).

```sh
npx --no firebase login                      # once; the owner's Google account
git switch main && git pull
git tag -a firebase-20261101-1 -m "Rules and functions"
git push origin firebase-20261101-1
git switch --detach firebase-20261101-1
cd firebase && npm ci --ignore-scripts && npm ci --ignore-scripts --prefix functions
npx --no firebase deploy --only firestore:rules,firestore:indexes,storage,functions --project dev
#   … smoke check on dev (below), then:
npx --no firebase deploy --only firestore:rules,firestore:indexes,storage,functions --project prod
git switch main
```

Accept the two prompts of the first deploy: the IAM grant that lets Storage rules read Firestore, and the Artifact
Registry cleanup policy (images older than 1 day).

The functions are one codebase, `heycam`, so a later deploy from another repository into the same project (heyp,
heypdf) cannot delete them by accident.

### Smoke check on dev (required before Gate A)

1. Create a test user in Authentication, then in Firestore create `heycam_users/<its uid>` with any fields and
   `heycam_users/<its uid>/meta/purge` with a timestamp field `requestedAt`. In Functions → Logs,
   `onBackupPurgeRequested` logs `purged` and both documents are gone.
2. Create `heycam_users/<uid>` again, then `heycam_users/<uid>/blobs/<a lowercase UUID>` with `unrefSince` = null,
   then `heycam_users/<uid>/records/<32 hex>` with `b` = an array holding that UUID, then change `b` to an empty
   array. `unrefSince` on the blob doc becomes a timestamp.
3. Cloud console → Cloud Scheduler → the `gc` and `maintenance` jobs → Force run. `ops/maintenance` gets
   `gcLastRun` (from `gc`) and `lastRun` (from `maintenance`).

### Daily Firestore backups (prod, once)

```sh
npx --no firebase firestore:backups:schedules:create --database '(default)' --recurrence 'DAILY' --retention 7d --project prod
```

### GC backlog alert (prod, once, with design §2.3 step 16)

Every hourly `gc` run logs `gcBacklog` with `n`, the blobs unreferenced for more than 14 days that are still there
(also kept in `ops/maintenance.gcBacklog`). A backlog that stays above 20,000 for a day means GC is falling behind,
and users drift towards "Backup full". As in step 16, the menu labels are from the docs: confirm them in the console.

1. Google Cloud console (prod) → **Logging → Log-based metrics → Create metric**. Type **Distribution**, name
   `heycam_gc_backlog`, filter `jsonPayload.message="gcBacklog"`, field name `jsonPayload.n` → **Create metric**.
2. **Monitoring → Alerting → Create policy → Select a metric** → `logging/user/heycam_gc_backlog`. Rolling window
   **2 hours** (so every window holds a run), function **mean**; threshold **above 20000**; retest window **1 day**
   (or the longest the console offers) → the owner's email channel from step 16 → **Create**.

When it fires: in Logs Explorer, look for `gc: blob failed` lines, and check that `ops/maintenance.gcLastRun` is
recent (Cloud Scheduler → `gc` → **Force run** if not). A backlog that is going down needs no action.

### config/heycam (each project, once)

```sh
node admin/set-config.mjs --project prod --init      # { syncEnabled: true, minVersionCode: 1, serverEpoch: 1 }
```

## Email link page (auth.edgr.in)

`auth-site/` is the page behind the links in heycam's account emails (verify email, reset password, change or
restore email), on Firebase Hosting's default site with the custom domain `auth.edgr.in` (Cloudflare CNAME to
`edgr-accounts.web.app`, DNS only). The three email templates in Authentication → Templates use the action URL
`https://auth.edgr.in/action`. The page calls only the Identity Toolkit API (strict CSP in `firebase.json`), needs no
Firebase SDK, removes the code from the address bar, and works only with edgr-accounts' API key (`KEY_SHA256` in
`auth-site/assets/action.js`). `/` redirects to heycam.edgr.in.

```sh
npx --no firebase deploy --only hosting --project prod
```

Rollback: Firebase console → Hosting → Release history → the previous release → Rollback. If the page itself is
broken, set the templates' action URL back to the default (`https://edgr-accounts.firebaseapp.com/__/auth/action`).

## Rollback

- **Rules:** Firebase console → Firestore → Rules (and Storage → Rules) → the history list → the previous version
  → Publish. Or redeploy from the previous tag: `--only firestore:rules,storage`.
- **Functions:** `git switch --detach <previous firebase-* tag>`, `npm ci --ignore-scripts --prefix functions`,
  then `npx --no firebase deploy --only functions --project prod`.

## Kill switch

Immediate (phones then see `PERMISSION_DENIED` with config readable and show "Paused"):

```sh
npx --no firebase deploy --only firestore:rules,storage --project prod --config firebase.killswitch.json
node admin/set-config.mjs --project prod --sync off   # so phones stop retrying (they re-read config within 6 h)
```

Undo: redeploy the normal rules from the current tag (`--only firestore:rules,storage`, without `--config`), then
`set-config.mjs --sync on`.

## Restore (design §5.7)

1. Kill-switch rules (above), so no phone writes while data is copied.
2. Restore the backup into a new database (restores always create one):
   `npx --no firebase firestore:backups:list --project prod`, then
   `npx --no firebase firestore:databases:restore --database restore-YYYYMMDD --backup <backup name> --project prod`.
3. `node admin/restore-copy-back.mjs --project prod --from restore-YYYYMMDD --all` (or `--uid …` for some users).
   It never deletes. It skips deleted accounts, backups deleted since the snapshot (a `purges` record or a purge
   under way shows it) and newer backups; it raises `seq` to the highest record and reconciles usage and devices.
   `--all` also skips users with no live backup at all: the loss may have taken their user doc, or they deleted
   the backup more than a day ago, and nothing tells the two apart. If the loss did take whole user docs, name
   those users with `--uid`, or add `--include-missing`, which also brings back backups their users deleted.
4. Orphan sweep: Cloud Scheduler → `maintenance` → Force run (repeat until `ops/maintenance.usersCursor` is back
   to empty, one slice per run).
5. `node admin/bump-epoch.mjs --project prod`. Every phone reconciles once and re-pushes what the server lost.
6. Redeploy the normal rules from the current tag.

## Owner scripts

Log in once with your own account; the scripts use these application-default credentials:

```sh
gcloud auth application-default login
```

Every script needs `--project prod|dev` (or a project ID) and asks before it changes anything (`--yes` skips the
question). They refuse to run against a live project while emulator variables are set. They print full uids,
which only you see; the functions' logs carry 6 characters.

| Script | Does |
|---|---|
| `delete-by-email.mjs --email …` | Deletes one account with a single Admin `deleteUser` (which fires `onAuthUserDeleted`), then waits up to 2 minutes for the purge |
| `purge-backup.mjs --email …` | "Delete my backup" by email: creates `meta/purge` as the app does, then waits for `onBackupPurgeRequested` |
| `purge-backup.mjs --uid … --account` | For an account already deleted whose purge never ran: the same purge as `onAuthUserDeleted`, run here |
| `freeze-user.mjs --uid …\|--email … [--off]` | Sets or clears `frozen` (all writes from that account stop) |
| `set-config.mjs [--init] [--sync on\|off] [--min-version N]` | `config/heycam`: create it, the 6-hour kill switch, the minimum app version |
| `bump-epoch.mjs` | `config/heycam.serverEpoch += 1` (restore step 5) |
| `restore-copy-back.mjs --from … --all [--include-missing]\|--uid …` | Restore step 3 |
| `reset-reviewer.mjs [--email play-review@edgr.in]` | Creates or resets the Play reviewer account with the password you type (verified email) and empties its backup |
| `usage-report.mjs [--top N] [--orphans]` | Counts and bytes: totals, top accounts by records, bytes and today's writes, and backups whose every phone has `ac == false`. `--orphans`: the uids with heycam data and no Auth account |

### Account deletion by email (design §8.3; target 7 days)

1. Reply from support@edgr.in to the sender's address to confirm.
2. `node admin/delete-by-email.mjs --project prod --email <address>`.
3. It reports whether `onAuthUserDeleted` purged the backup. If not, check that function's log; if the line
   never appears, run the `purge-backup.mjs --uid <uid> --account` command it prints.
4. Reply "Done".

Backup only: `node admin/purge-backup.mjs --project prod --email <address>`.

Until Gate A shows that a deletion in the Firebase console fires `onAuthUserDeleted`, use the script, not the
console.

### When the orphan sweep refuses ("… deleting none of them this run")

`maintenance` logs this error when more than 25 uids, and more than a tenth, of a slice (or of the Storage folders
in its uid range) have no Auth account. A broken lookup looks the same as many real deletions whose trigger
failed, so the sweep deletes nothing, and the error comes back every day until you act:

1. Check that the error is from the right project (the project picker in Logs Explorer) and that the lookup works
   there: Firebase console → Authentication lists users, and `heycam-functions` has Firebase Authentication Viewer
   (design §2.3 step 11).
2. `node admin/usage-report.mjs --project prod --orphans` lists the uids. Search a few of them in Firebase console
   → Authentication: each must really be gone.
3. For each uid: `node admin/purge-backup.mjs --project prod --uid <uid> --account` (it refuses a uid that still
   has an account). The error stops once the slices are below the limit.

### When a usage alert fires (design §2.3 step 16)

`usage-report.mjs` finds the uid; `freeze-user.mjs --uid …` stops it; the kill switch covers many uids. Lift a
freeze with `--off` after contact.

## Values

- Auth action domain (verification and reset links): not recorded yet; note it here after design §2.2 step 5.4.
- Buckets: `edgr-accounts.firebasestorage.app`, `edgr-dev.firebasestorage.app`.
