// Fixtures for the headless `external` entry (task D2b, scripts/external-check.mjs): a fake backend
// that listens like the Compose backend would (an address and a host name the test chooses, the
// origins and hosts of SHIPCHECK_ALLOWED_*), and a runner for the script itself. The script starts the
// real Electron (`dist/main.js`) in `external` mode, so these tests need the built app and Xvfb, which
// `make test-desktop` provides. Nothing here starts the real backend or PostgreSQL.
import { spawn, type ChildProcess } from 'node:child_process';
import * as fs from 'node:fs';
import * as net from 'node:net';
import * as os from 'node:os';
import * as path from 'node:path';
import type { AddressInfo } from 'node:net';
import { pathToFileURL } from 'node:url';
import type * as CheckModule from '../../scripts/external-check.mjs';
import {
  FAKE_BACKEND_SCRIPT,
  FakeWorkspace,
  killProcessesWith,
  processesWith,
  waitFor,
  type FakeBehavior,
  type FakeRequest,
} from './process-fixtures';

export const CHECK_SCRIPT = path.join(process.cwd(), 'scripts', 'external-check.mjs');
/** Printable ASCII, like the development token of `.env`; distinctive so a leak is found by `includes`. */
export const BACKEND_TOKEN = 'Fake-Backend-Token_0123456789-abcdefghijklmnopqr';

// Playwright loads the specs as CommonJS, which cannot `import` the script (it is an ES module with
// `import.meta`); a real dynamic import, which the loader leaves alone, can.
const nativeImport = new Function('specifier', 'return import(specifier)') as (specifier: string) => Promise<typeof CheckModule>;

/** The script's constants (the exit codes, the origin) for a spec to compare with what the run did. */
export function loadCheck(): Promise<typeof CheckModule> {
  return nativeImport(pathToFileURL(CHECK_SCRIPT).href);
}

export function freePort(): Promise<number> {
  return new Promise((resolve, reject) => {
    const probe = net.createServer();
    probe.once('error', reject);
    probe.listen(0, '127.0.0.1', () => {
      const { port } = probe.address() as AddressInfo;
      probe.close(() => resolve(port));
    });
  });
}

export interface BackendOptions {
  token?: string;
  /** `SHIPCHECK_ALLOWED_ORIGINS`; the Compose backend of an `external` run has `app://shipcheck` in it. */
  origins?: string;
  /** `SHIPCHECK_ALLOWED_HOSTS`: extra host names without a port. */
  hosts?: string;
  /** Where the fake listens (it never leaves loopback in the desktop container). */
  listenHost?: string;
  behavior?: FakeBehavior;
}

export interface StartedBackend {
  port: number;
  /** `http://<listenHost>:<port>`: the value of SHIPCHECK_DESKTOP_BACKEND_URL for this backend. */
  url: string;
  token: string;
  requests(): FakeRequest[];
  stop(): Promise<void>;
}

/** The fake backend as a real child process on a free port, started and listening. */
export async function startBackend(options: BackendOptions = {}): Promise<StartedBackend> {
  const token = options.token ?? BACKEND_TOKEN;
  const port = await freePort();
  const workspace = FakeWorkspace.create({
    ignoreStdinEof: true,
    ...(options.listenHost ? { listenHost: options.listenHost } : {}),
    ...options.behavior,
  });
  const env: Record<string, string> = {};
  for (const [name, value] of Object.entries(process.env)) {
    if (value !== undefined && !name.startsWith('SHIPCHECK_')) env[name] = value;
  }
  Object.assign(env, {
    FAKE_BACKEND: workspace.behaviorJson(),
    SHIPCHECK_PORT: String(port),
    SHIPCHECK_SESSION_TOKEN: token,
    SHIPCHECK_ALLOWED_ORIGINS: options.origins ?? 'app://shipcheck',
    ...(options.hosts ? { SHIPCHECK_ALLOWED_HOSTS: options.hosts } : {}),
  });
  const child = spawn(process.execPath, [FAKE_BACKEND_SCRIPT, workspace.markerArg], { env, stdio: ['pipe', 'ignore', 'ignore'] });
  await waitFor(() => workspace.info(1)?.address ?? undefined, 'the fake backend to listen');
  return {
    port,
    url: `http://${options.listenHost ?? '127.0.0.1'}:${port}`,
    token,
    requests: () => workspace.requests(),
    async stop() {
      child.kill('SIGKILL');
      workspace.dispose();
    },
  };
}

// ---- time limits -----------------------------------------------------------------------------
//
// A run of the script is bounded three times, and the bounds nest: the budgets of the script itself
// (launch, ready, page, and ten seconds to close the app) add up to less than CHECK_KILL_MS, the
// moment this support code kills the script; and that is less than CHECK_TEST_TIMEOUT_MS, the
// Playwright timeout of the specs that use it (`test.describe.configure`). So a stuck run ends as a
// failure that names the kill, never as a test timeout that leaves the script and its Electron behind.

/** Per-budget values of `checkEnv`; a test that wants a quicker failure sets a smaller one. */
export const CHECK_READY_MS = 20_000;
export const CHECK_PAGE_MS = 20_000;
export const CHECK_LAUNCH_MS = 30_000;
/** The script's own close of the app after its verdict, at most (scripts/external-check.mjs). */
export const CHECK_CLOSE_MS = 10_000;
/** The slowest a run can be inside its own budgets. */
export const CHECK_WORST_CASE_MS = CHECK_LAUNCH_MS + CHECK_READY_MS + CHECK_PAGE_MS + CHECK_CLOSE_MS;
/** After this long the script is killed by `runExternalCheck`. */
export const CHECK_KILL_MS = 100_000;
/** The longest `startBackend` waits for the fake backend to listen (`waitFor`'s default). */
export const CHECK_BACKEND_START_MS = 20_000;
/** The Playwright test timeout for the specs that run the script: the backend's start, the kill, and a margin. */
export const CHECK_TEST_TIMEOUT_MS = 130_000;

export interface CheckRun {
  /** Exit code of the script (null when it was killed by a signal). */
  code: number | null;
  /** True when the script outlived CHECK_KILL_MS and was killed by this support code. */
  killed: boolean;
  stdout: string;
  stderr: string;
  /** The temporary folder the run was given as TMPDIR: what Electron's profile is created under. */
  tmpDir: string;
}

// Every script this support code started and every temporary folder it made, until `disposeChecks`.
// A run is registered when it STARTS, so a test that times out while awaiting it still has its
// script, its Electron processes and its folder cleaned up by the afterEach hook.
const live = new Set<{ child: ChildProcess; tmpDir: string }>();

/** Registers a started script (and the folder it works under) for `disposeChecks`. */
export function trackRun(child: ChildProcess, tmpDir: string): void {
  live.add({ child, tmpDir });
}

/**
 * Kills what is still running of every tracked run (the script, then every process that has its
 * folder in its command line, which is Electron and its helpers), removes the folders, and forgets
 * the runs. Safe to call when nothing is tracked. Returns how many processes it had to kill.
 */
export async function disposeChecks(): Promise<number> {
  let killed = 0;
  for (const entry of [...live]) {
    live.delete(entry);
    if (entry.child.exitCode === null && entry.child.signalCode === null) {
      entry.child.kill('SIGKILL');
      killed += 1;
    }
    killed += killProcessesWith(entry.tmpDir).length;
    fs.rmSync(entry.tmpDir, { recursive: true, force: true });
  }
  return killed;
}

/**
 * Proves no process of the run is left (Electron's profile is under the run's own TMPDIR). Waits a
 * little for a late exit; when something is still there it is killed, so it cannot disturb the next
 * test, and the assertion fails naming it.
 */
export async function assertNoElectronLeft(run: Pick<CheckRun, 'tmpDir'>, timeoutMs = 15_000): Promise<void> {
  const deadline = Date.now() + timeoutMs;
  while (processesWith(run.tmpDir).length > 0) {
    if (Date.now() >= deadline) {
      const left = processesWith(run.tmpDir).map((row) => `${row.pid} ${row.args.slice(0, 120)}`);
      killProcessesWith(run.tmpDir);
      throw new Error(`processes of the run were left after ${timeoutMs} ms (now killed): ${left.join('; ')}`);
    }
    await new Promise((resolve) => setTimeout(resolve, 100));
  }
}

/**
 * Runs `node scripts/external-check.mjs` with `env` over the host environment without any
 * SHIPCHECK_* variable. The run gets its own TMPDIR, so a test can find exactly its own Electron
 * processes and prove none is left. Kills the script after `killMs`.
 */
export async function runExternalCheck(env: Record<string, string>, killMs = CHECK_KILL_MS): Promise<CheckRun> {
  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'shipcheck-d2b-'));
  const childEnv: Record<string, string> = {};
  for (const [name, value] of Object.entries(process.env)) {
    if (value !== undefined && !name.startsWith('SHIPCHECK_')) childEnv[name] = value;
  }
  Object.assign(childEnv, { TMPDIR: tmpDir }, env);
  const child = spawn(process.execPath, [CHECK_SCRIPT], { env: childEnv, cwd: process.cwd(), stdio: ['ignore', 'pipe', 'pipe'] });
  trackRun(child, tmpDir);
  let stdout = '';
  let stderr = '';
  let killed = false;
  child.stdout.on('data', (chunk: Buffer) => (stdout += chunk.toString()));
  child.stderr.on('data', (chunk: Buffer) => (stderr += chunk.toString()));
  const timer = setTimeout(() => {
    killed = true;
    child.kill('SIGKILL');
  }, killMs);
  const code = await new Promise<number | null>((resolve) => child.once('exit', (exitCode) => resolve(exitCode)));
  clearTimeout(timer);
  return { code, killed, stdout, stderr, tmpDir };
}

/** The environment of a normal run against `backend`, with budgets short enough to end a failing run well inside the kill. */
export function checkEnv(backend: StartedBackend, over: Record<string, string> = {}): Record<string, string> {
  return {
    SHIPCHECK_DESKTOP_BACKEND_URL: backend.url,
    SHIPCHECK_SESSION_TOKEN: backend.token,
    SHIPCHECK_EXTERNAL_READY_MS: String(CHECK_READY_MS),
    SHIPCHECK_EXTERNAL_PAGE_MS: String(CHECK_PAGE_MS),
    SHIPCHECK_EXTERNAL_LAUNCH_MS: String(CHECK_LAUNCH_MS),
    ...over,
  };
}
