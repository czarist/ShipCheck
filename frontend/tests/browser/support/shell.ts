// Helpers shared by the browser tests: a worker-scoped server for the production build, a fake preload API
// (`window.shipcheckDesktop`), the mocked backend as a Playwright route, and probes for CSP violations.
import { resolve } from 'node:path';
import { type Page, test as base } from '@playwright/test';
import { MockApi } from '../../../src/testing/mock-api.ts';
import { type DesktopLikeServer, startDesktopLikeServer } from './desktop-like-server.ts';

export const BUILD_ROOT = resolve(import.meta.dirname, '../../../dist/shipcheck/browser');
export const BACKEND_ORIGIN = 'http://127.0.0.1:18080';
export const BACKEND_BASE_URL = `${BACKEND_ORIGIN}/api/v1`;
/** Looks like a real session token (43 base64url characters); the tests prove where it goes and where it never goes. */
export const SESSION_TOKEN = 'k7Qe3Zp9Xw2LmVt5RbN8cYd1HgJa6UsF0iOoPxCzEvA';

export interface Observed {
  /** `securitypolicyviolation` events of the page. */
  violations: { directive: string; blockedURI: string }[];
  /** Every URL the page requested, `data:` and `blob:` excluded. */
  requests: string[];
  failedRequests: string[];
  consoleErrors: string[];
  /** Tags the page passed to the preload `setLanguage`, in order. */
  setLanguageCalls: string[];
}

interface Fixtures {
  /** The build served with the CSP of docs/desktop.md 5.3 (nonce on). */
  server: DesktopLikeServer;
}

export const test = base.extend<object, Fixtures>({
  server: [
    async ({}, use) => {
      const server = await startDesktopLikeServer({
        root: BUILD_ROOT,
        backendOrigin: BACKEND_ORIGIN,
      });
      await use(server);
      await server.close();
    },
    { scope: 'worker' },
  ],
});

export { expect } from '@playwright/test';

/** Records CSP violations (in the page) and requests and console errors (from the browser). */
export async function observe(page: Page): Promise<Observed> {
  const observed: Observed = {
    violations: [],
    requests: [],
    failedRequests: [],
    consoleErrors: [],
    setLanguageCalls: [],
  };
  page.on('request', (request) => {
    if (!/^(data|blob):/.test(request.url())) observed.requests.push(request.url());
  });
  page.on('requestfailed', (request) =>
    observed.failedRequests.push(`${request.url()} ${request.failure()?.errorText ?? ''}`),
  );
  page.on('console', (message) => {
    if (message.type() === 'error' || /Content Security Policy|Refused to/i.test(message.text())) {
      observed.consoleErrors.push(message.text());
    }
  });
  page.on('pageerror', (error) => observed.consoleErrors.push(`pageerror: ${error.message}`));
  await page.exposeFunction('__recordViolation', (directive: string, blockedURI: string) =>
    observed.violations.push({ directive, blockedURI }),
  );
  await page.exposeFunction('__recordSetLanguage', (tag: string) =>
    observed.setLanguageCalls.push(tag),
  );
  await page.addInitScript(() => {
    document.addEventListener('securitypolicyviolation', (event) => {
      void (
        window as unknown as { __recordViolation(d: string, b: string): void }
      ).__recordViolation(event.effectiveDirective, event.blockedURI);
    });
  });
  return observed;
}

/**
 * Installs a fake `window.shipcheckDesktop` before the page scripts run (docs/desktop.md 4.1). It reports
 * `ready` once, hands out the connection, records `setLanguage` calls, and lets the test emit a backend
 * status (`window.__emitStatus`) or a menu pick (`window.__requestLanguage`).
 * With `pickers` it also has `pickFolder` and `pickFile` (docs/desktop.md 4.1, 4.2): they resolve
 * `window.__pickResult` (a path, or `null` for "cancelled"), or reject with the `Error` of that message when it is
 * an object `{ error }`, and count their calls in `window.__pickCalls`.
 */
export async function installFakeDesktop(
  page: Page,
  connection = { baseUrl: BACKEND_BASE_URL, token: SESSION_TOKEN },
  pickers = false,
): Promise<void> {
  await page.addInitScript(
    ({ conn, withPickers }) => {
      const statusListeners = new Set<(status: unknown) => void>();
      const languageListeners = new Set<(tag: string) => void>();
      const w = window as unknown as Record<string, unknown>;
      w['__emitStatus'] = (status: unknown) =>
        statusListeners.forEach((listener) => listener(status));
      w['__requestLanguage'] = (tag: string) =>
        languageListeners.forEach((listener) => listener(tag));
      const pick = (): Promise<string | null> => {
        w['__pickCalls'] = ((w['__pickCalls'] as number | undefined) ?? 0) + 1;
        const result = w['__pickResult'] as string | null | { error: string } | undefined;
        if (result !== null && typeof result === 'object')
          return Promise.reject(new Error(result.error));
        return Promise.resolve(result ?? null);
      };
      w['shipcheckDesktop'] = Object.freeze({
        apiVersion: 1,
        onBackendStatus(listener: (status: unknown) => void) {
          statusListeners.add(listener);
          setTimeout(() => listener({ state: 'ready' }), 0);
          return () => statusListeners.delete(listener);
        },
        getBackendConnection: () => Promise.resolve(conn),
        restartBackend: () => Promise.resolve(),
        setLanguage(tag: string) {
          void (w['__recordSetLanguage'] as (t: string) => void)(tag);
          return Promise.resolve();
        },
        onLanguageRequested(listener: (tag: string) => void) {
          languageListeners.add(listener);
          return () => languageListeners.delete(listener);
        },
        ...(withPickers ? { pickFolder: pick, pickFile: pick } : {}),
      });
    },
    { conn: connection, withPickers: pickers },
  );
}

/** Answers the backend origin with the mocked API (CORS headers included, as the real backend sends them). */
export async function routeBackend(
  page: Page,
  api: MockApi,
  origin = BACKEND_ORIGIN,
): Promise<void> {
  await page.route(`${origin}/**`, async (route) => {
    const request = route.request();
    const cors = {
      'Access-Control-Allow-Origin': request.headers()['origin'] ?? '*',
      'Access-Control-Allow-Headers': 'Authorization, Content-Type',
      'Access-Control-Allow-Methods': 'GET, POST, PATCH, DELETE, OPTIONS',
      Vary: 'Origin',
    };
    if (request.method() === 'OPTIONS') {
      await route.fulfill({ status: 204, headers: cors });
      return;
    }
    const url = new URL(request.url());
    const answer = api.handle({
      method: request.method(),
      path: url.pathname.replace(/^\/api\/v1/, ''),
      query: url.search.slice(1),
      headers: request.headers(),
      body: request.postData() ?? '',
    });
    await route.fulfill({
      status: answer.status,
      headers: { ...answer.headers, ...cors },
      body: answer.body,
    });
  });
}
