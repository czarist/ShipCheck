// CP7, the page-fetch half (docs/desktop.md 10.1), and the section 12 assumptions about it:
// a page served as `app://shipcheck` fetches `http://127.0.0.1:<port>` end to end against a fake
// backend that honors CP5 and CP7, with no mixed-content or private-network workaround.
import { expect, test, type Page } from '@playwright/test';
import { ALLOWED_ORIGIN, FakeBackend } from '../support/fake-backend';
import { launch, type Running } from '../support/launch';

let backend: FakeBackend;
let other: FakeBackend;
let running: Running;
let page: Page;

test.beforeAll(async () => {
  backend = await FakeBackend.start();
  other = await FakeBackend.start();
  running = await launch({
    status: { state: 'ready' },
    connection: { baseUrl: backend.baseUrl, token: backend.token },
    origin: backend.origin,
    env: { SHIPCHECK_DESKTOP_LOG_LEVEL: 'debug' },
  });
  page = await running.window();
  await page.waitForFunction(() => window.__fixture !== undefined);
});

test.afterAll(async () => {
  await running?.close();
  await backend?.stop();
  await other?.stop();
});

/** The permission names the session was asked about (they are logged at debug level). */
const deniedPermissions = () =>
  running
    .log()
    .split('\n')
    .filter((line) => line.includes('permission request denied'))
    .map((line) => /permission=(\S+)/.exec(line)?.[1]);

test('a page served as app://shipcheck fetches the backend: 401 without the token, 200 with it', async () => {
  const result = await page.evaluate(
    async ({ baseUrl, token }) => {
      const anonymous = await fetch(`${baseUrl}/health`);
      const anonymousBody = (await anonymous.json()) as unknown;
      const authorized = await fetch(`${baseUrl}/health`, { headers: { Authorization: `Bearer ${token}` } });
      return {
        origin: location.origin,
        anonymous: anonymous.status,
        anonymousBody,
        authorized: authorized.status,
        authorizedBody: (await authorized.json()) as unknown,
        cacheControl: authorized.headers.get('cache-control'),
      };
    },
    { baseUrl: backend.baseUrl, token: backend.token },
  );
  test.info().annotations.push({
    type: 'assumption',
    description: `fetch from ${result.origin} to the loopback backend; permission prompts seen: ${JSON.stringify(deniedPermissions())}`,
  });
  expect(result).toEqual({
    origin: 'app://shipcheck',
    anonymous: 401,
    anonymousBody: { code: 'auth.token_missing' },
    authorized: 200,
    authorizedBody: { status: 'UP' },
    cacheControl: 'no-store',
  });
});

test('the backend sees the exact origin string app://shipcheck and the loopback Host, and no private-network preflight', async () => {
  const outcome = await page.evaluate(
    async ({ baseUrl, token }) => {
      const response = await fetch(`${baseUrl}/settings`, {
        method: 'PATCH',
        headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' },
        body: JSON.stringify({ language: 'en' }),
      });
      return { status: response.status, body: (await response.json()) as unknown };
    },
    { baseUrl: backend.baseUrl, token: backend.token },
  );
  expect(outcome).toEqual({ status: 200, body: { language: 'en' } });

  const preflight = backend.requests.filter((request) => request.method === 'OPTIONS' && request.path === '/api/v1/settings').at(-1);
  expect(preflight, 'a preflight for PATCH /settings').toBeDefined();
  expect(preflight?.headers['origin']).toBe(ALLOWED_ORIGIN);
  expect(preflight?.headers['access-control-request-method']).toBe('PATCH');
  expect(preflight?.headers['access-control-request-headers']).toBe('authorization,content-type');
  expect(preflight?.headers['host']).toBe(`127.0.0.1:${backend.port}`);

  for (const request of backend.requests) {
    expect(request.headers['origin'], `${request.method} ${request.path}`).toBe(ALLOWED_ORIGIN);
    expect(request.path, 'the token is never in a URL').not.toContain(backend.token);
  }
  // Section 12: the contract does not promise Access-Control-Allow-Private-Network, so Chromium must
  // not ask for it. If this fails, the backend lane has to be told (docs/desktop.md section 12).
  expect(backend.privateNetworkPreflights()).toEqual([]);
});

test('the page cannot reach a local port that is not the backend', async () => {
  const outcome = await page.evaluate(
    async ({ baseUrl, token }) =>
      fetch(`${baseUrl}/health`, { headers: { Authorization: `Bearer ${token}` } }).then(
        () => 'resolved',
        (error: Error) => error.name,
      ),
    { baseUrl: other.baseUrl, token: other.token },
  );
  expect(outcome).toBe('TypeError');
  expect(other.requests).toEqual([]);
});

test('a new backend origin reloads the window under a CSP for the new origin and no longer the old one', async () => {
  const reloaded = page.waitForEvent('load');
  await running.setOrigin(other.origin);
  await reloaded;
  await page.waitForFunction(() => window.__fixture !== undefined);

  const csp = await page.evaluate(async () => (await fetch('/index.html')).headers.get('content-security-policy'));
  expect(csp).toContain(`connect-src 'self' ${other.origin};`);
  expect(csp).not.toContain(backend.origin);

  const before = backend.requests.length;
  const outcome = await page.evaluate(
    async ({ newBase, oldBase, token }) => {
      const headers = { Authorization: `Bearer ${token}` };
      const fresh = await fetch(`${newBase}/health`, { headers });
      const stale = await fetch(`${oldBase}/health`, { headers }).then(
        () => 'resolved',
        (error: Error) => error.name,
      );
      return { fresh: fresh.status, stale };
    },
    { newBase: other.baseUrl, oldBase: backend.baseUrl, token: backend.token },
  );
  expect(outcome).toEqual({ fresh: 200, stale: 'TypeError' });
  expect(backend.requests).toHaveLength(before);
});
