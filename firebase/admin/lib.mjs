// Shared by the owner scripts. They run on the owner's Mac with the owner's own Google login
// (`gcloud auth application-default login`), never a service-account key file, and against the emulators when
// the project is demo-heycam (tests/server/admin.test.js). See ../README.md for each script.
import { readFileSync } from 'node:fs';
import { createInterface } from 'node:readline';
import { parseArgs } from 'node:util';
import { getApps, initializeApp } from 'firebase-admin/app';
import { getAuth } from 'firebase-admin/auth';
import { AggregateField, FieldValue, Timestamp, getFirestore } from 'firebase-admin/firestore';
import { getStorage } from 'firebase-admin/storage';

const EMULATOR_VARS = ['FIRESTORE_EMULATOR_HOST', 'FIREBASE_AUTH_EMULATOR_HOST', 'FIREBASE_STORAGE_EMULATOR_HOST'];

/** Parses argv; --project is always accepted (required by connect()), --yes skips confirmations. */
export function args(options, usage) {
  try {
    const { values, positionals } = parseArgs({
      options: { project: { type: 'string' }, bucket: { type: 'string' }, yes: { type: 'boolean' }, help: { type: 'boolean' }, ...options },
      allowPositionals: false,
      strict: true,
    });
    if (values.help) exit(usage, 0);
    return { ...values, positionals };
  } catch (e) {
    exit(`${e.message}\n\n${usage}`);
  }
}

export function exit(message, code = 1) {
  (code === 0 ? console.log : console.error)(message);
  process.exit(code);
}

/** prod, dev and demo from ../.firebaserc, or a literal project ID. */
export function projectId(name) {
  if (!name) exit('--project is required: prod, dev, demo or a project ID.');
  const aliases = JSON.parse(readFileSync(new URL('../.firebaserc', import.meta.url), 'utf8')).projects;
  return aliases[name] ?? name;
}

/**
 * The Admin SDK objects the shared server code (../functions/src) takes. Refuses to mix a live project with
 * emulator variables, or a demo project without them, so a runbook command never lands somewhere unexpected.
 */
export function connect(values) {
  const id = projectId(values.project);
  const emulated = EMULATOR_VARS.some((v) => process.env[v]);
  if (id.startsWith('demo-') && !emulated) exit(`${id} exists only in the emulators; start them first.`);
  if (!id.startsWith('demo-') && emulated) {
    exit(`Emulator variables are set (${EMULATOR_VARS.filter((v) => process.env[v]).join(', ')}). Unset them to work on ${id}.`);
  }
  const bucket = values.bucket ?? (id.startsWith('demo-') ? `${id}.appspot.com` : `${id}.firebasestorage.app`);
  const app = getApps()[0] ?? initializeApp({ projectId: id, storageBucket: bucket });
  console.log(`Project ${id}${emulated ? ' (emulators)' : ''}`);
  const log = {
    info: (message, data) => console.log(`  ${message}${data ? ` ${JSON.stringify(data)}` : ''}`),
    warn: (message, data) => console.warn(`  warning: ${message}${data ? ` ${JSON.stringify(data)}` : ''}`),
    error: (message, data) => console.error(`  error: ${message}${data ? ` ${JSON.stringify(data)}` : ''}`),
  };
  return {
    projectId: id,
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

let piped;
/** One line from standard input: a prompt on a terminal, the next line of a pipe otherwise. */
async function ask(prompt) {
  if (process.stdin.isTTY) {
    const rl = createInterface({ input: process.stdin, output: process.stdout });
    try {
      return await new Promise((resolve) => rl.question(prompt, resolve));
    } finally {
      rl.close();
    }
  }
  process.stdout.write(prompt);
  piped ??= createInterface({ input: process.stdin, terminal: false })[Symbol.asyncIterator]();
  const { value, done } = await piped.next();
  process.stdout.write('\n');
  return done ? null : value;
}

/** Asks to type `word` (default "yes") unless --yes was given. */
export async function confirm(question, values, word = 'yes') {
  if (values.yes) return;
  const answer = await ask(`${question} Type "${word}" to continue: `);
  if ((answer ?? '').trim() !== word) exit('Stopped. Nothing was changed.');
}

/** Reads a secret without echoing it on a terminal. From a pipe it reads one line. */
export async function secret(prompt) {
  if (!process.stdin.isTTY) return (await ask(prompt)) ?? '';
  return new Promise((resolve) => {
    process.stdout.write(prompt);
    const stdin = process.stdin;
    let value = '';
    stdin.setRawMode(true);
    stdin.resume();
    stdin.setEncoding('utf8');
    const onData = (chunk) => {
      for (const ch of chunk) {
        if (ch === '\r' || ch === '\n') {
          stdin.setRawMode(false);
          stdin.pause();
          stdin.off('data', onData);
          process.stdout.write('\n');
          resolve(value);
          return;
        }
        if (ch === '\u0003') exit('\nStopped. Nothing was changed.');
        if (ch === '\u007f') value = value.slice(0, -1);
        else value += ch;
      }
    };
    stdin.on('data', onData);
  });
}

/** Runs a script's main function and exits with its status (stdin may still be open). */
export function run(main) {
  main().then(
    () => process.exit(0),
    (e) => exit(`Failed: ${e?.stack ?? e}`),
  );
}

/** The uid for --uid or --email; exits if the Auth account is missing (unless `allowMissing`). */
export async function resolveUid(ctx, values, { allowMissing = false } = {}) {
  if (!values.uid === !values.email) exit('Give exactly one of --uid or --email.');
  try {
    const user = values.email ? await ctx.auth.getUserByEmail(values.email) : await ctx.auth.getUser(values.uid);
    return { uid: user.uid, user };
  } catch (e) {
    if (e.code !== 'auth/user-not-found') throw e;
    if (allowMissing && values.uid) return { uid: values.uid, user: null };
    exit(`No account for ${values.email ?? values.uid}.`);
  }
}

/** Polls `check` every 2 s until it returns true or `seconds` pass. */
export async function waitFor(check, seconds) {
  const until = Date.now() + seconds * 1000;
  for (;;) {
    if (await check()) return true;
    if (Date.now() > until) return false;
    await new Promise((r) => setTimeout(r, 2000));
  }
}

export const short = (uid) => String(uid).slice(0, 6);
