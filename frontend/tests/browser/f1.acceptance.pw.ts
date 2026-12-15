// F1 acceptance, browser part (docs/desktop.md 5.6 and docs/i18n.md "F1 acceptance for the desktop"):
// the production build runs under exactly the CSP of docs/desktop.md 5.3 with zero violations and no blocked
// request, uses the preload API as specified, and switches language at runtime.
import { MockApi } from '../../src/testing/mock-api.ts';
import {
  BACKEND_ORIGIN,
  SESSION_TOKEN,
  expect,
  installFakeDesktop,
  observe,
  routeBackend,
  test,
} from './support/shell.ts';

test.describe('F1 acceptance: production build under the strict CSP', () => {
  test('given the build served with the CSP of docs/desktop.md, when the shell loads, then there is no violation, no blocked request and no remote URL', async ({
    page,
    server,
  }) => {
    const observed = await observe(page);
    const api = new MockApi();
    api.requireToken = SESSION_TOKEN;
    await installFakeDesktop(page);
    await routeBackend(page, api);

    await page.goto(`${server.origin}/`);
    await expect(page.getByRole('heading', { level: 1 })).toHaveText(
      'Local QA for your game builds',
    );
    await expect(page.getByText('The local engine is ready.')).toBeVisible();

    // The policy has the shape of section 5.3 with a per-response nonce on style-src; its exact text is compared
    // with docs/desktop.md in tools/acceptance/csp-policy.test.ts.
    const csp = server.lastCsp() ?? '';
    expect(csp).toMatch(
      /^default-src 'none'; script-src 'self'; style-src 'self' 'nonce-[A-Za-z0-9_-]{22}'; /,
    );
    expect(csp).not.toContain('unsafe-inline');
    expect(csp).not.toContain('unsafe-eval');

    expect(observed.violations).toEqual([]);
    expect(observed.consoleErrors).toEqual([]);
    expect(observed.failedRequests).toEqual([]);
    for (const url of observed.requests) {
      expect(
        url.startsWith(server.origin) || url.startsWith(`${BACKEND_ORIGIN}/api/v1/`),
        `unexpected request ${url}`,
      ).toBe(true);
    }
    // Nothing leaves the app: every file of the build came from the build's own origin.
    expect(observed.requests).toContain(`${server.origin}/locales/index.json`);
    expect(observed.requests).toContain(`${server.origin}/locales/en.json`);
  });

  test('given the desktop connection, when the page calls the backend, then the token goes only to the backend as a bearer header and never into the page', async ({
    page,
    server,
  }) => {
    await observe(page);
    const api = new MockApi();
    api.requireToken = SESSION_TOKEN;
    await installFakeDesktop(page);
    await routeBackend(page, api);
    await page.goto(`${server.origin}/`);
    await expect(page.getByText('The local engine is ready.')).toBeVisible();

    expect(api.requests.length).toBeGreaterThan(0);
    for (const request of api.requests)
      expect(request.headers['authorization']).toBe(`Bearer ${SESSION_TOKEN}`);
    const leaks = await page.evaluate((token) => {
      const stores = [JSON.stringify({ ...localStorage }), JSON.stringify({ ...sessionStorage })];
      return {
        dom: document.documentElement.outerHTML.includes(token),
        storage: stores.some((store) => store.includes(token)),
        url: location.href.includes(token) || window.name.includes(token),
        cookie: document.cookie.includes(token),
      };
    }, SESSION_TOKEN);
    expect(leaks).toEqual({ dom: false, storage: false, url: false, cookie: false });
  });

  test('given the page, when it renders, then the icon font, the AOS element and the theme tokens are in effect', async ({
    page,
    server,
  }) => {
    await observe(page);
    await installFakeDesktop(page);
    await routeBackend(page, new MockApi());
    await page.goto(`${server.origin}/`);
    await expect(page.getByText('The local engine is ready.')).toBeVisible();

    const fontLoaded = await page.evaluate(async () => {
      await document.fonts.ready;
      return [...document.fonts].some(
        (font) => font.family.includes('Font Awesome') && font.status === 'loaded',
      );
    });
    expect(fontLoaded).toBe(true);
    await expect(page.locator('main [data-aos]').first()).toHaveClass(/aos-animate/);
    const background = await page.evaluate(() => getComputedStyle(document.body).backgroundColor);
    expect(background).toBe('rgb(36, 40, 47)'); // --brand-bg of logos/cores.css (#24282f)
    expect(await page.evaluate(() => getComputedStyle(document.documentElement).colorScheme)).toBe(
      'dark',
    );
  });

  test('given reduced motion, when the page renders, then AOS is off and the content is shown as it is', async ({
    page,
    server,
  }) => {
    await observe(page);
    await page.emulateMedia({ reducedMotion: 'reduce' });
    await installFakeDesktop(page);
    await routeBackend(page, new MockApi());
    await page.goto(`${server.origin}/`);
    await expect(page.getByText('The local engine is ready.')).toBeVisible();

    await expect(page.locator('[data-aos]')).toHaveCount(0); // AOS removed the attributes
    const opacity = await page
      .locator('main section')
      .first()
      .evaluate((element) => getComputedStyle(element).opacity);
    expect(opacity).toBe('1');
  });

  test('given the backend status stream, when it reports starting and failed, then the start and failure screen shows translated texts', async ({
    page,
    server,
  }) => {
    const observed = await observe(page);
    await installFakeDesktop(page);
    await routeBackend(page, new MockApi());
    await page.goto(`${server.origin}/`);
    await expect(page.getByText('The local engine is ready.')).toBeVisible();

    await page.evaluate(() =>
      (window as unknown as { __emitStatus(s: unknown): void }).__emitStatus({ state: 'starting' }),
    );
    await expect(page.getByText('Starting the local engine...')).toBeVisible();
    await page.evaluate(() =>
      (window as unknown as { __emitStatus(s: unknown): void }).__emitStatus({
        state: 'failed',
        code: 'backend.exited_early',
        params: { exitCode: 1, attempts: 3 },
      }),
    );
    await expect(page.getByRole('alert')).toContainText('Engine stopped while starting');
    await expect(page.getByRole('alert')).toContainText('exit code 1, 3 attempts');
    await expect(page.getByRole('button', { name: 'Try again' })).toBeVisible();
    expect(observed.violations).toEqual([]);
  });
});
