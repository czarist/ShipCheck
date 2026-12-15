// D2b acceptance (the coordinator's brief): the headless `external` entry exits 0 ONLY when the
// shell's supervisor reached `ready` AND the real page's own call to the backend succeeded
// (GET /api/v1/health from the origin app://shipcheck answered 200, the CORS preflight passing:
// CP5 and CP7 with the real UI), and exits non-zero with the key and the status code otherwise,
// never printing the token. The real Electron runs against the fake backend that mirrors the Host
// and origin rules of docs/api.md 0.2.0; the run against the real backend is X2's.
//
// Both tests need the real frontend build: they FAIL when it is missing and required
// (SHIPCHECK_REQUIRE_FRONTEND_BUILD=1, which desktop/Makefile sets), and are skipped only when the
// build is optional. The rest of the matrix (every other key) is tests/functional/external-run.spec.ts.
import { expect, test } from '@playwright/test';
import {
  BACKEND_TOKEN,
  CHECK_TEST_TIMEOUT_MS,
  assertNoElectronLeft,
  checkEnv,
  disposeChecks,
  loadCheck,
  runExternalCheck,
  startBackend,
  type StartedBackend,
} from '../support/external-run';
import { requireFrontendBuild } from '../support/launch';

requireFrontendBuild();
test.describe.configure({ timeout: CHECK_TEST_TIMEOUT_MS });

let fake: StartedBackend | undefined;
let EXIT: Awaited<ReturnType<typeof loadCheck>>['EXIT'];
let ORIGIN: string;

test.beforeAll(async () => {
  ({ EXIT, ORIGIN } = await loadCheck());
});

// The run registers itself when it starts, so a test that times out while awaiting it still has its
// script and its Electron killed here.
test.afterEach(async () => {
  await disposeChecks();
  await fake?.stop();
  fake = undefined;
});

test('D2b: exits 0 when the shell is ready and the real page got 200 from its own health call, preflight included', async () => {
  fake = await startBackend();
  const run = await runExternalCheck(checkEnv(fake));
  const { code, stdout, stderr } = run;
  expect(run.killed, 'the script outlived its time limit and was killed by the test').toBe(false);
  expect(code, `${stdout}\n${stderr}`).toBe(0);
  expect(stderr).toBe('');
  // What the check says it proved ...
  expect(stdout).toContain('shell status ready');
  expect(stdout).toContain(`page call GET ${fake.url}/api/v1/health -> 200 from ${ORIGIN}`);
  expect(stdout).toContain(`CORS preflight OPTIONS /api/v1/settings from ${ORIGIN} -> 204, allow-origin ${ORIGIN}`);
  expect(stdout).toContain('ok (exit 0)');

  // ... and what the backend saw, from its own side.
  const requests = fake.requests();
  // Phase 1 of section 3: the first request has no credentials; the token appears only after the 401.
  expect(requests[0]).toMatchObject({ method: 'GET', url: '/api/v1/health', auth: 'none', origin: null });
  const firstWithToken = requests.findIndex((request) => request.auth === 'valid');
  expect(firstWithToken).toBeGreaterThan(0);
  // The real page, from app://shipcheck: Chromium's preflight, then its own GET with the token.
  expect(requests.some((request) => request.method === 'OPTIONS' && request.url === '/api/v1/health' && request.origin === ORIGIN)).toBe(true);
  expect(requests.some((request) => request.method === 'GET' && request.url === '/api/v1/health' && request.origin === ORIGIN && request.auth === 'valid')).toBe(true);
  // The check's own CP7 probe, as docs/desktop.md 10.1 words it.
  expect(requests.some((request) => request.method === 'OPTIONS' && request.url === '/api/v1/settings' && request.origin === ORIGIN)).toBe(true);
  expect(requests.length).toBeGreaterThan(0);
  expect(new Set(requests.map((request) => request.host))).toEqual(new Set([`127.0.0.1:${fake.port}`]));

  // Never the token, anywhere the check wrote; and nothing left running.
  expect(stdout).not.toContain(BACKEND_TOKEN);
  await assertNoElectronLeft(run);
});

test('D2b: the shell is ready but the backend refuses the origin app://shipcheck: exit origin_refused with the status code, not 0', async () => {
  // Electron's own health polling has no Origin, so the shell reaches `ready`; the real page's call
  // is blocked by the browser because the preflight is refused: only the page can tell.
  fake = await startBackend({ origins: 'http://localhost:4200' });
  const run = await runExternalCheck(checkEnv(fake));
  const { code, stdout, stderr } = run;
  expect(run.killed, 'the script outlived its time limit and was killed by the test').toBe(false);
  expect(code, `${stdout}\n${stderr}`).toBe(EXIT.origin_refused);
  expect(stdout).toContain('shell status ready');
  expect(stdout).toContain('failed in the browser'); // the page did call, and the browser blocked it
  expect(stderr).toContain(`external-check: FAILED origin_refused (exit ${EXIT.origin_refused}):`);
  expect(stderr).toContain('403');
  expect(stderr).toContain('SHIPCHECK_ALLOWED_ORIGINS');
  expect(stderr).toContain(ORIGIN);
  expect(stdout + stderr).not.toContain(BACKEND_TOKEN);
  await assertNoElectronLeft(run);
});
