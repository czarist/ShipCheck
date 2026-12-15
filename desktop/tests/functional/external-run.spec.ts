// The headless `external` entry (task D2b, scripts/external-check.mjs): the real Electron, started the
// way X2's Compose run starts it, against the fake backend. The success path with the real UI and the
// refused origin are the acceptance test (tests/acceptance/d2b.acceptance.spec.ts); this file is the
// rest of the matrix: every other key and exit code, and what the backend saw.
//
// Each run starts Electron for real under Xvfb, so a run takes a few seconds; the budgets of the
// script are shortened through its environment so a failing run ends quickly. Only the first test
// needs the real frontend build; the others stop in the shell's phase (or before it) and use the
// built-in fixture page, so they never depend on a build being mounted. A run that hangs is killed
// by the support code before the test times out, and the afterEach hook kills what is left.
import { expect, test } from '@playwright/test';
import type { ResultKey } from '../../scripts/external-check.mjs';
import {
  BACKEND_TOKEN,
  CHECK_TEST_TIMEOUT_MS,
  assertNoElectronLeft,
  checkEnv,
  disposeChecks,
  freePort,
  loadCheck,
  runExternalCheck,
  startBackend,
  type CheckRun,
  type StartedBackend,
} from '../support/external-run';
import { FIXTURE_RENDERER, requireFrontendBuild } from '../support/launch';
import { processesWith } from '../support/process-fixtures';

test.describe.configure({ timeout: CHECK_TEST_TIMEOUT_MS });

const backends: StartedBackend[] = [];
let EXIT: Awaited<ReturnType<typeof loadCheck>>['EXIT'];
let ORIGIN: string;

/** The built-in page: it shows the shell's status and never calls the backend, so no build is needed. */
const FIXTURE_UI = { SHIPCHECK_DESKTOP_RENDERER_DIR: FIXTURE_RENDERER };

test.beforeAll(async () => {
  ({ EXIT, ORIGIN } = await loadCheck());
});

async function backend(options: Parameters<typeof startBackend>[0] = {}): Promise<StartedBackend> {
  const started = await startBackend(options);
  backends.push(started);
  return started;
}

// The run registers itself when it starts (runExternalCheck), so this also covers a test that timed out
// while awaiting it: the script and its Electron are killed and the temporary folder removed.
test.afterEach(async () => {
  await disposeChecks();
  for (const started of backends.splice(0)) await started.stop();
});

/** The run failed with this key: the exit code, the line on stderr, and nothing of any token. */
function expectFailure(run: CheckRun, key: ResultKey, secrets: string[], ...texts: string[]): void {
  expect(run.killed, 'the script outlived its time limit and was killed by the test').toBe(false);
  expect(run.code, `${run.stdout}\n${run.stderr}`).toBe(EXIT[key]);
  expect(run.stderr).toContain(`external-check: FAILED ${key} (exit ${EXIT[key]}):`);
  for (const text of texts) expect(run.stderr, text).toContain(text);
  for (const secret of secrets) {
    expect(run.stdout, 'stdout holds the token').not.toContain(secret);
    expect(run.stderr, 'stderr holds the token').not.toContain(secret);
  }
}

/** Every request satisfies `predicate`, and there is at least one (an empty list would prove nothing). */
function expectEvery<T>(list: T[], predicate: (item: T) => boolean, what: string): void {
  expect(list.length, `the backend saw no request, so "${what}" proves nothing`).toBeGreaterThan(0);
  expect(list.every(predicate), what).toBe(true);
}

test.describe('a Compose-like host name', () => {
  test.describe('with the real UI', () => {
    requireFrontendBuild();

    test('a host name listed in SHIPCHECK_ALLOWED_HOSTS works end to end (127.0.0.2 stands for the service name)', async () => {
      const fake = await backend({ listenHost: '127.0.0.2', hosts: '127.0.0.2' });
      const run = await runExternalCheck(checkEnv(fake));
      expect(run.killed, 'the script was killed by the test').toBe(false);
      expect(run.code, `${run.stdout}\n${run.stderr}`).toBe(0);
      const hosts = new Set(fake.requests().map((request) => request.host));
      expect([...hosts]).toEqual([`127.0.0.2:${fake.port}`]);
      expect(fake.requests().some((request) => request.method === 'GET' && request.url === '/api/v1/health' && request.origin === ORIGIN && request.auth === 'valid')).toBe(true);
      await assertNoElectronLeft(run);
    });
  });

  test('the same name without SHIPCHECK_ALLOWED_HOSTS is host_refused: 403, and what to add', async () => {
    const fake = await backend({ listenHost: '127.0.0.2' });
    const run = await runExternalCheck(checkEnv(fake, FIXTURE_UI));
    expectFailure(run, 'host_refused', [BACKEND_TOKEN], '403', 'request.host_not_allowed', 'SHIPCHECK_ALLOWED_HOSTS', '127.0.0.2');
    // The shell stopped at phase 1: the token never left it.
    expectEvery(fake.requests(), (request) => request.auth !== 'valid', 'no request carried the valid token');
    await assertNoElectronLeft(run);
  });
});

test('a backend that is not listening is backend_unreachable, with the reason', async () => {
  const port = await freePort();
  const run = await runExternalCheck({
    SHIPCHECK_DESKTOP_BACKEND_URL: `http://127.0.0.1:${port}`,
    SHIPCHECK_SESSION_TOKEN: BACKEND_TOKEN,
    SHIPCHECK_EXTERNAL_READY_MS: '4000',
    ...FIXTURE_UI,
  });
  expectFailure(run, 'backend_unreachable', [BACKEND_TOKEN], `127.0.0.1:${port}`, 'connection refused');
  expect(run.stderr).toContain('external-check: log> '); // the tail of the app's own log is there to read
  await assertNoElectronLeft(run);
});

test('a wrong token is token_rejected: 401, and the token is in no output', async () => {
  const fake = await backend();
  const wrong = 'Another-Token_9876543210-zyxwvutsrqponmlkjihgfedcba';
  const run = await runExternalCheck(checkEnv(fake, { SHIPCHECK_SESSION_TOKEN: wrong, ...FIXTURE_UI }));
  expectFailure(run, 'token_rejected', [wrong, BACKEND_TOKEN], '401', 'auth.token_invalid', 'SHIPCHECK_SESSION_TOKEN');
  await assertNoElectronLeft(run);
});

test('a backend that never reports UP is backend_not_ready, not unreachable', async () => {
  const fake = await backend({ behavior: { neverUp: true } });
  const run = await runExternalCheck(checkEnv(fake, { SHIPCHECK_EXTERNAL_READY_MS: '4000', ...FIXTURE_UI }));
  expectFailure(run, 'backend_not_ready', [BACKEND_TOKEN], '503', 'not up');
  await assertNoElectronLeft(run);
});

test('something that is not the ShipCheck backend on the port is backend_mismatch, and the token is never sent to it', async () => {
  const fake = await backend({ behavior: { squatter: true } });
  const run = await runExternalCheck(checkEnv(fake, FIXTURE_UI));
  expectFailure(run, 'backend_mismatch', [BACKEND_TOKEN], '404', 'auth.token_missing');
  expectEvery(fake.requests(), (request) => request.auth === 'none', 'every request was sent without credentials');
  await assertNoElectronLeft(run);
});

test('a page that never calls the backend is page_call_missing even though the shell is ready', async () => {
  // The built-in fixture page shows the status and nothing else; the real UI would call health.
  const fake = await backend();
  const run = await runExternalCheck(checkEnv(fake, { ...FIXTURE_UI, SHIPCHECK_EXTERNAL_PAGE_MS: '3000' }));
  expectFailure(run, 'page_call_missing', [BACKEND_TOKEN], '/api/v1/health', '3000 ms');
  expect(run.stdout).toContain('shell status ready');
  await assertNoElectronLeft(run);
});

test.describe('an environment that cannot be used starts nothing', () => {
  test('no token: config_invalid, naming the variable', async () => {
    const run = await runExternalCheck({ SHIPCHECK_DESKTOP_BACKEND_URL: 'http://backend:8080' });
    expectFailure(run, 'config_invalid', [], 'SHIPCHECK_SESSION_TOKEN is not set');
    expect(processesWith(run.tmpDir)).toEqual([]);
  });

  test('a URL that is not http://<host>:<port>: config_invalid, without echoing the value', async () => {
    const run = await runExternalCheck({ SHIPCHECK_DESKTOP_BACKEND_URL: 'https://secret-host.example/path', SHIPCHECK_SESSION_TOKEN: BACKEND_TOKEN });
    expectFailure(run, 'config_invalid', [BACKEND_TOKEN, 'secret-host.example'], 'SHIPCHECK_DESKTOP_BACKEND_URL is not http://<host>:<port>');
  });

  test('a missing frontend build: config_invalid, with the command that makes it', async () => {
    const fake = await backend();
    const run = await runExternalCheck(checkEnv(fake, { SHIPCHECK_DESKTOP_RENDERER_DIR: '/nonexistent/renderer' }));
    expectFailure(run, 'config_invalid', [BACKEND_TOKEN], '/nonexistent/renderer', 'make -C frontend build');
    expect(fake.requests()).toEqual([]);
  });
});
