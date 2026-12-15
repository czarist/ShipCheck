// F2 acceptance, browser part (docs/testing.md layers 6 and 10): the four screens of the base UI (projects, a
// project with its runs, a run with its findings, settings) in the production build under the strict CSP of
// docs/desktop.md 5.3, in every shipped language: zero CSP violations, WCAG 2.1 A and AA with axe, keyboard use,
// no horizontal overflow at the minimum window size 960 x 600, reduced motion, and text of the analyzed input
// shown as plain text. The API is the mocked one (the real one for these endpoints is B3 to B6).
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import type { Page } from '@playwright/test';
import { MockApi, type PlannedFinding } from '../../src/testing/mock-api.ts';
import { axeViolations, violationsOf } from './support/axe.ts';
import {
  BACKEND_ORIGIN,
  BUILD_ROOT,
  SESSION_TOKEN,
  expect,
  installFakeDesktop,
  observe,
  routeBackend,
  test,
} from './support/shell.ts';

interface Manifest {
  locales: { tag: string }[];
}
const tags = (
  JSON.parse(readFileSync(join(BUILD_ROOT, 'locales/index.json'), 'utf8')) as Manifest
).locales.map((l) => l.tag);

const STARFALL = '0198f3c2-7b1e-7c3a-9d41-5a6f0e2b8c11';

const HOSTILE_PATH = `/home/dev/builds/${'a-very-long-folder-name/'.repeat(6)}starfall-\u{202E}fdp.zip`;
const HOSTILE_EXCERPT = `<script>alert(1)</script> <img src=x onerror=alert(2)> ${'0123456789'.repeat(30)}`;

const finding = (over: Partial<Omit<PlannedFinding, 'code'>> & { code: string }): PlannedFinding =>
  ({
    moduleId: 'core',
    severity: 'medium',
    params: {},
    location: { path: null, line: null },
    evidence: { excerpt: null },
    ...over,
  }) as PlannedFinding;

/** Findings of every severity and several codes, with text of the analyzed input that is long or hostile. */
const FINDINGS: PlannedFinding[] = [
  finding({ code: 'core.run_failed', severity: 'critical', params: { cause: 'timeout' } }),
  finding({ code: 'core.files_limit_exceeded', severity: 'high', params: { maxFiles: 200000 } }),
  finding({
    code: 'core.entry_skipped',
    severity: 'high',
    params: { skipReason: 'invalid_name' },
    location: { path: `../${'deep/'.repeat(30)}escape\u{202E}txt.exe`, line: null },
    evidence: { excerpt: HOSTILE_EXCERPT },
  }),
  finding({
    code: 'core.module_failed',
    severity: 'medium',
    params: { module: '<b>evil</b>\u{202E}module', cause: 'internal' },
  }),
  finding({
    code: 'core.entry_skipped',
    severity: 'medium',
    params: { skipReason: 'duplicate_name' },
    location: { path: 'Textures/hero.png', line: 12 },
  }),
  finding({
    code: 'core.findings_truncated',
    severity: 'low',
    params: { findingCode: 'core.entry_skipped', keptPerCode: 1000, dropped: 4210 },
  }),
  finding({ code: 'core.input_empty', severity: 'info' }),
  finding({ code: 'future.unknown_rule', severity: 'low', params: { anything: 'x' } }),
];

/** The mocked backend with a rich data set; `tag` is the language the backend holds (applied at start). */
function buildApi(tag = 'en') {
  const api = new MockApi();
  api.settings.language = tag;
  const hostile = api.addProject(
    `<img src=x onerror=alert(1)> \u{202E}evil ${'long-name-'.repeat(8)}`,
  );
  const run = api.addRun(STARFALL, {
    input: { kind: 'zip', path: HOSTILE_PATH },
    findings: FINDINGS,
    artifacts: 130,
  });
  return { api, hostile, run };
}

/** Opens `path` in the app and waits for `ready` (the heading of the screen unless the test says otherwise). */
async function start(
  page: Page,
  origin: string,
  api: MockApi,
  path: string,
  ready = 'main h1',
): Promise<void> {
  const tag = api.settings.language;
  await installFakeDesktop(page);
  await routeBackend(page, api);
  await page.goto(`${origin}${path}`);
  await expect(page.locator('html')).toHaveAttribute('lang', tag);
  await expect(page.locator(ready)).toBeVisible();
}

/** What is wider than the window: the page itself and every element that sticks out. */
async function overflow(page: Page): Promise<{ page: number; elements: string[] }> {
  return page.evaluate(() => {
    const width = document.documentElement.clientWidth;
    return {
      page: document.documentElement.scrollWidth - width,
      elements: Array.from(document.body.querySelectorAll('*'))
        .filter((element) => !element.closest('[hidden], .sr-only'))
        .filter((element) => element.getBoundingClientRect().right > width + 0.5)
        .map((element) => `${element.tagName.toLowerCase()}.${String(element.className)}`),
    };
  });
}

/**
 * Where a secret could be after a screen: the markup, the value of a field, the storage, the address and
 * `window.name`, a cookie. Every entry is `false` when the secret is nowhere.
 */
async function leaksOf(page: Page, secret: string) {
  return page.evaluate((value) => {
    const stores = [JSON.stringify({ ...localStorage }), JSON.stringify({ ...sessionStorage })];
    return {
      dom: document.documentElement.outerHTML.includes(value),
      fields: Array.from(document.querySelectorAll('input, textarea, select')).some((field) =>
        (field as HTMLInputElement).value.includes(value),
      ),
      storage: stores.some((store) => store.includes(value)),
      url: location.href.includes(value) || window.name.includes(value),
      cookie: document.cookie.includes(value),
    };
  }, secret);
}

const NOWHERE = { dom: false, fields: false, storage: false, url: false, cookie: false };

test.describe('F2 acceptance: the screens under the strict CSP', () => {
  test('given a session through every screen, when the user reads and edits, then there is no CSP violation, no console error, no foreign request and the token stays out of the page', async ({
    page,
    server,
  }) => {
    const observed = await observe(page);
    const { api, run } = buildApi();
    api.requireToken = SESSION_TOKEN;
    await start(page, server.origin, api, '/projects');
    // The token is looked for after each of the four screens, not only at the end.
    await expect(page.locator('main ul li').first()).toBeVisible();
    expect(await leaksOf(page, SESSION_TOKEN), 'projects').toEqual(NOWHERE);

    await page.getByLabel('Project name').fill('Aurora');
    await page.getByRole('button', { name: 'Create project' }).click();
    await expect(page.locator('main h1')).toHaveText('Aurora');
    await page.getByLabel('Path on this computer').fill('"/home/dev/builds/aurora 1.0"');
    await page.getByRole('button', { name: 'Start run' }).click();
    await expect(page.locator('main ul li')).toContainText('Completed', { timeout: 15_000 });
    expect(await leaksOf(page, SESSION_TOKEN), 'project').toEqual(NOWHERE);

    await page.goto(`${server.origin}/runs/${run.id}`);
    await expect(page.locator('main h1')).toHaveText('Run results');
    await page.getByRole('button', { name: /Files read/ }).click();
    await expect(page.locator('#artifacts-panel li').first()).toBeVisible();
    expect(await leaksOf(page, SESSION_TOKEN), 'run').toEqual(NOWHERE);

    await page.getByRole('link', { name: 'Settings' }).click();
    await expect(page.locator('main h1')).toHaveText('Settings');
    await expect(page.locator('#ai-base-url')).toBeVisible();
    expect(await leaksOf(page, SESSION_TOKEN), 'settings').toEqual(NOWHERE);

    expect(observed.violations).toEqual([]);
    expect(observed.consoleErrors).toEqual([]);
    expect(observed.failedRequests).toEqual([]);
    for (const url of observed.requests) {
      expect(
        url.startsWith(server.origin) || url.startsWith(`${BACKEND_ORIGIN}/api/v1/`),
        `unexpected request ${url}`,
      ).toBe(true);
    }
    for (const request of api.requests) {
      expect(request.headers['authorization']).toBe(`Bearer ${SESSION_TOKEN}`);
      // The header is the only place of the token: not in the path, the query, the body or another header.
      const { authorization: _header, ...otherHeaders } = request.headers;
      expect(JSON.stringify({ ...request, headers: otherHeaders })).not.toContain(SESSION_TOKEN);
    }
    for (const url of observed.requests) expect(url).not.toContain(SESSION_TOKEN);
    expect(await leaksOf(page, SESSION_TOKEN), 'end').toEqual(NOWHERE);
  });

  test('given an API key typed in the settings, when it is saved, then the field is empty again and the key is in no markup, field, storage, address or cookie, before and after a reload', async ({
    page,
    server,
  }) => {
    await observe(page);
    const { api } = buildApi();
    await start(page, server.origin, api, '/settings');
    const key = 'sk-live-9f8e7d6c5b4a39281706f5e4d3c2b1a0';

    await page.locator('#ai-base-url').fill('https://api.example.com/v1');
    await page.locator('#ai-model').fill('glm-4.6');
    await page.locator('#ai-api-key').fill(key);
    await expect(page.locator('#ai-api-key')).toHaveAttribute('type', 'password');
    // While it is typed, the key is only in the value of its own field, never in the markup.
    expect(await leaksOf(page, key), 'while typed').toEqual({ ...NOWHERE, fields: true });

    await page.locator('form button[type="submit"]').click();
    await expect(page.locator('#ai-api-key')).toHaveValue('');
    await expect(page.locator('#ai-api-key-hint .fa-key.text-accent')).toBeVisible();
    expect(await leaksOf(page, key), 'after save').toEqual(NOWHERE);
    // It was sent once, to the backend, and the backend never sends it back.
    const patches = api.requests.filter((request) => request.method === 'PATCH');
    expect(patches).toHaveLength(1);
    expect(patches[0]?.body).toContain(key);
    expect(api.requests.filter((request) => JSON.stringify(request).includes(key))).toHaveLength(1);
    expect(api.settings.ai['apiKeyConfigured']).toBe(true);

    await page.reload();
    await expect(page.locator('#ai-api-key-hint .fa-key.text-accent')).toBeVisible();
    await expect(page.locator('#ai-api-key')).toHaveValue('');
    expect(await leaksOf(page, key), 'after reload').toEqual(NOWHERE);
  });

  test('given the text of the analyzed input, when the pages show it, then it is plain text: no element, no script, no dialog from the page', async ({
    page,
    server,
  }) => {
    await observe(page);
    const dialogs: string[] = [];
    page.on('dialog', (dialog) => {
      dialogs.push(dialog.message());
      void dialog.dismiss();
    });
    const { api, run, hostile } = buildApi();
    await start(page, server.origin, api, '/projects');
    await expect(page.locator('main ul li').first()).toBeVisible();
    await page.goto(`${server.origin}/projects/${hostile.id}`);
    await expect(page.locator('main h1')).toContainText('evil');
    await page.goto(`${server.origin}/runs/${run.id}`);
    await expect(page.locator('#findings-title ~ ul li').first()).toBeVisible();
    await page.getByRole('button', { name: /Files read/ }).click();
    await expect(page.locator('#artifacts-panel li').first()).toBeVisible();

    const injected = await page.evaluate(
      () =>
        document.querySelectorAll('main script, main img, main iframe, main svg, main b').length,
    );
    expect(injected).toBe(0);
    await expect(page.locator('main')).toContainText('<script>alert(1)</script>');
    expect(dialogs).toEqual([]);
    // Untrusted text sits in a bidi isolate, so that a right-to-left override cannot reorder what is around it.
    const isolated = await page.evaluate(() =>
      Array.from(document.querySelectorAll('main bdi')).every(
        (element) => getComputedStyle(element).unicodeBidi === 'isolate',
      ),
    );
    expect(isolated).toBe(true);
  });

  test('given the first render and a route change, when the page is shown, then AOS animates the screen and the focus moves to the main region', async ({
    page,
    server,
  }) => {
    await observe(page);
    const { api } = buildApi();
    await start(page, server.origin, api, '/projects');
    await expect(page.locator('main [data-aos]').first()).toHaveClass(/aos-animate/);
    await page.getByRole('link', { name: 'Settings' }).click();
    await expect(page.locator('main h1')).toHaveText('Settings');
    await expect(page.locator('#main')).toBeFocused();
    await expect(page.locator('main [data-aos]').first()).toHaveClass(/aos-animate/);
  });

  test('given reduced motion, when a screen shows, then AOS is off, the content is there and nothing spins', async ({
    page,
    server,
  }) => {
    await observe(page);
    await page.emulateMedia({ reducedMotion: 'reduce' });
    const { api } = buildApi();
    api.autoAdvance = false;
    api.addRun(STARFALL, { status: 'running', phase: 'analyzing', finishedAt: null });
    await start(page, server.origin, api, `/projects/${STARFALL}`);
    await expect(page.locator('[data-aos]')).toHaveCount(0);
    await expect(page.locator('main section').first()).toHaveCSS('opacity', '1');
    await expect(page.locator('main ul li').first()).toBeVisible();
    const animations = await page.evaluate(() =>
      Array.from(document.querySelectorAll('.fa-spin')).map(
        (element) => getComputedStyle(element).animationName,
      ),
    );
    expect(animations.every((name) => name === 'none')).toBe(true);
  });
});

test.describe('F2 acceptance: accessibility of the screens (WCAG 2.1 A and AA)', () => {
  for (const tag of tags) {
    test(`given the projects screen in ${tag}, when axe checks it with a list, then there is no violation`, async ({
      page,
      server,
    }) => {
      await observe(page);
      const { api } = buildApi(tag);
      await start(page, server.origin, api, '/projects');
      await expect(page.locator('main ul li').first()).toBeVisible();
      expect(await violationsOf(page)).toEqual([]);
    });

    test(`given the projects screen in ${tag}, when it is empty, has a field error or the delete dialog open, then there is no violation`, async ({
      page,
      server,
    }) => {
      await observe(page);
      const api = new MockApi({ empty: true });
      api.settings.language = tag;
      await start(page, server.origin, api, '/projects');
      await expect(page.locator('main h3')).toBeVisible();
      expect(await violationsOf(page)).toEqual([]);

      await page.locator('#project-name').fill('   ');
      await page.locator('#project-name').press('Enter');
      await expect(page.locator('#project-name-error')).toBeVisible();
      expect(await axeViolations(page)).toEqual([]);

      api.addProject('Aurora');
      await page.reload();
      await expect(page.locator('main ul li')).toHaveCount(1);
      await page.locator('main ul li button').click();
      await expect(page.locator('dialog[open]')).toBeVisible();
      expect(await axeViolations(page)).toEqual([]);
    });

    test(`given a project in ${tag}, when axe checks the runs (finished, queued, running, a path error), then there is no violation`, async ({
      page,
      server,
    }) => {
      await observe(page);
      const { api } = buildApi(tag);
      api.autoAdvance = false;
      api.addRun(STARFALL, {
        status: 'queued',
        engine: null,
        startedAt: null,
        finishedAt: null,
        modules: [],
      });
      api.addRun(STARFALL, { status: 'running', phase: 'ingesting', finishedAt: null });
      await start(page, server.origin, api, `/projects/${STARFALL}`);
      await expect(page.locator('main ul li').first()).toBeVisible();
      expect(await violationsOf(page)).toEqual([]);

      await page.locator('#run-path').fill('relative/path');
      await page.locator('#run-path').press('Enter');
      await expect(page.locator('#run-path-error')).toBeVisible();
      expect(await axeViolations(page)).toEqual([]);
    });

    test(`given a run in ${tag}, when axe checks the findings, the filters and the open file list, then there is no violation`, async ({
      page,
      server,
    }) => {
      await observe(page);
      const { api, run } = buildApi(tag);
      await start(page, server.origin, api, `/runs/${run.id}`);
      await expect(page.locator('#findings-title ~ ul li').first()).toBeVisible();
      await expect(page.locator('[role="note"]')).toBeVisible(); // the incomplete-input hint
      expect(await violationsOf(page)).toEqual([]);

      await page.locator('fieldset input[type="checkbox"]').nth(1).check();
      await page.locator('#filter-path').fill('Textures/');
      await page.locator('#filter-path').press('Enter');
      await expect(page.locator('#findings-title ~ .card h3')).toBeVisible();
      expect(await axeViolations(page)).toEqual([]);

      await page.locator('#artifacts-title button').click();
      await expect(page.locator('#artifacts-panel li').first()).toBeVisible();
      expect(await axeViolations(page)).toEqual([]);
    });

    test(`given a run in progress in ${tag}, when axe checks it, then there is no violation`, async ({
      page,
      server,
    }) => {
      await observe(page);
      const { api } = buildApi(tag);
      api.autoAdvance = false;
      const running = api.addRun(STARFALL, {
        status: 'running',
        phase: 'analyzing',
        finishedAt: null,
        modules: [],
      });
      await start(page, server.origin, api, `/runs/${running.id}`);
      await expect(page.locator('[role="status"].card')).toBeVisible();
      expect(await violationsOf(page)).toEqual([]);
    });

    test(`given a list that cannot load in ${tag}, when axe checks the alert with Try again, and again after it loads, then there is no violation`, async ({
      page,
      server,
    }) => {
      await observe(page);
      const { api } = buildApi(tag);
      api.forceNext('listProjects', '500', 'internal');
      await start(page, server.origin, api, '/projects', 'main [role="alert"] button');
      expect(await violationsOf(page)).toEqual([]);
      await page.locator('main [role="alert"] button').click();
      await expect(page.locator('main ul li').first()).toBeVisible();
      expect(await axeViolations(page)).toEqual([]);
    });

    test(`given a project and its runs that cannot load in ${tag}, when axe checks each alert with Try again, then there is no violation`, async ({
      page,
      server,
    }) => {
      await observe(page);
      const { api } = buildApi(tag);
      api.forceNext('getProject', '404', 'projectNotFound');
      api.forceNext('listRuns', '500', 'internal');
      await start(page, server.origin, api, `/projects/${STARFALL}`, 'main [role="alert"] button');
      expect(await violationsOf(page)).toEqual([]);
      // The project loads on Try again, and the alert of the runs list takes its place.
      await page.locator('main [role="alert"] button').click();
      await expect(page.locator('main h1')).toBeVisible();
      await expect(page.locator('#runs-title ~ app-failure-alert button')).toBeVisible();
      expect(await axeViolations(page)).toEqual([]);
    });

    test(`given a run that cannot load in ${tag}, when axe checks the error state and the page after Try again, then there is no violation`, async ({
      page,
      server,
    }) => {
      await observe(page);
      const { api, run } = buildApi(tag);
      api.forceNext('getRun', '404', 'runNotFound');
      await start(page, server.origin, api, `/runs/${run.id}`, 'main [role="alert"] button');
      expect(await violationsOf(page)).toEqual([]);
      await page.locator('main [role="alert"] button').click();
      await expect(page.locator('main h1')).toBeVisible();
      await expect(page.locator('#findings-title ~ ul li').first()).toBeVisible();
      expect(await axeViolations(page)).toEqual([]);
    });

    test(`given a finished run in ${tag}, when the delete dialog of the run is open, then there is no violation`, async ({
      page,
      server,
    }) => {
      await observe(page);
      const { api } = buildApi(tag);
      await start(page, server.origin, api, `/projects/${STARFALL}`);
      await expect(page.locator('main ul li').first()).toBeVisible();
      await page.locator('main ul li button[aria-label]:not([disabled])').last().click();
      await expect(page.locator('dialog[open]')).toBeVisible();
      expect(await violationsOf(page)).toEqual([]);
    });

    test(`given a list that is still loading in ${tag}, when axe checks the loading state, then there is no violation`, async ({
      page,
      server,
    }) => {
      await observe(page);
      const { api } = buildApi(tag);
      await installFakeDesktop(page);
      await routeBackend(page, api);
      let release: () => void = () => undefined;
      const gate = new Promise<void>((resolve) => (release = resolve));
      await page.route(
        (url) => url.origin === BACKEND_ORIGIN && url.pathname === '/api/v1/projects',
        async (route) => {
          await gate;
          await route.fallback();
        },
      );
      await page.goto(`${server.origin}/projects`);
      await expect(page.locator('html')).toHaveAttribute('lang', tag);
      await expect(page.locator('main [role="status"]')).toBeVisible();
      expect(await violationsOf(page)).toEqual([]);
      release();
      await expect(page.locator('main ul li').first()).toBeVisible();
    });

    test(`given the settings in ${tag}, when axe checks them with a stored key, a warning and violations, then there is no violation`, async ({
      page,
      server,
    }) => {
      await observe(page);
      const { api } = buildApi(tag);
      api.settings.ai = {
        enabled: false,
        baseUrl: 'https://api.example.com/v1',
        model: 'glm-4.6',
        apiKeyConfigured: true,
      };
      await start(page, server.origin, api, '/settings');
      await expect(page.locator('#ai-base-url')).toHaveValue('https://api.example.com/v1');
      expect(await violationsOf(page)).toEqual([]);

      await page.locator('#ai-base-url').fill('https://other.example.com/v1');
      await expect(page.locator('#ai-base-url ~ p[role="status"]')).toBeVisible();
      await page.locator('#ai-enabled').check();
      await page.locator('#ai-model').fill('');
      await page.locator('#ai-model').press('Enter');
      await expect(page.locator('#ai-enabled-error')).toBeVisible();
      expect(await axeViolations(page)).toEqual([]);

      await page.locator('#ai-base-url').fill('http://insecure.example.com/v1');
      await page.locator('#ai-base-url').press('Enter');
      await expect(page.locator('#ai-base-url-error')).toBeVisible();
      expect(await axeViolations(page)).toEqual([]);
    });
  }
});

test.describe('F2 acceptance: keyboard', () => {
  test('given only the keyboard, when the user creates a project, starts a run, opens its result and its files, then every step works and the focus is where the user expects it', async ({
    page,
    server,
  }) => {
    await observe(page);
    const { api } = buildApi();
    await start(page, server.origin, api, '/projects');

    // Tab from the top reaches the name field; Enter submits the form.
    for (let presses = 0; presses < 12; presses++) {
      await page.keyboard.press('Tab');
      if (await page.locator('#project-name').evaluate((el) => el === document.activeElement))
        break;
    }
    await expect(page.locator('#project-name')).toBeFocused();
    await page.keyboard.type('Aurora');
    await page.keyboard.press('Enter');
    await expect(page.locator('main h1')).toHaveText('Aurora');
    await expect(page.locator('#main')).toBeFocused();

    for (let presses = 0; presses < 12; presses++) {
      await page.keyboard.press('Tab');
      if (await page.locator('#run-path').evaluate((el) => el === document.activeElement)) break;
    }
    await expect(page.locator('#run-path')).toBeFocused();
    await page.keyboard.type('/home/dev/builds/aurora');
    await page.keyboard.press('Enter');
    await expect(page.locator('main ul li')).toContainText('Completed', { timeout: 15_000 });

    const results = page.getByRole('link', { name: /View results of the run on/ });
    await results.focus();
    await page.keyboard.press('Enter');
    await expect(page.locator('main h1')).toHaveText('Run results');
    await expect(page.locator('#main')).toBeFocused();

    const files = page.getByRole('button', { name: /Files read/ });
    await files.focus();
    await expect(files).toHaveAttribute('aria-expanded', 'false');
    await page.keyboard.press('Space');
    await expect(files).toHaveAttribute('aria-expanded', 'true');
    await expect(page.locator('#artifacts-panel')).toBeVisible();
    await page.keyboard.press('Enter');
    await expect(files).toHaveAttribute('aria-expanded', 'false');
    await expect(page.locator('#artifacts-panel')).toBeHidden();
  });

  test('given the confirmation dialog, when it opens, then the focus is inside on the safe choice, Escape cancels and the focus goes back to the button', async ({
    page,
    server,
  }) => {
    await observe(page);
    const { api } = buildApi();
    await start(page, server.origin, api, '/projects');
    const remove = page.getByRole('button', { name: /^Delete project/ }).first();
    await remove.focus();
    await page.keyboard.press('Enter');
    await expect(page.locator('dialog[open]')).toBeVisible();
    await expect(page.getByRole('button', { name: 'Cancel' })).toBeFocused();
    // Tab stays inside the dialog.
    await page.keyboard.press('Tab');
    await page.keyboard.press('Tab');
    await page.keyboard.press('Tab');
    expect(await page.evaluate(() => document.activeElement?.closest('dialog') !== null)).toBe(
      true,
    );
    await page.keyboard.press('Escape');
    await expect(page.locator('dialog[open]')).toHaveCount(0);
    await expect(remove).toBeFocused();
    expect(api.allProjects()).toHaveLength(3);
  });

  test('given the findings filters, when the user uses them with the keyboard, then the list follows', async ({
    page,
    server,
  }) => {
    await observe(page);
    const { api, run } = buildApi();
    await start(page, server.origin, api, `/runs/${run.id}`);
    await expect(page.locator('#findings-title ~ ul li')).toHaveCount(FINDINGS.length);
    const critical = page.getByRole('checkbox', { name: 'Critical' });
    await critical.focus();
    await page.keyboard.press('Space');
    await expect(page.locator('#findings-title ~ ul li')).toHaveCount(1);
    await page.getByRole('button', { name: 'Clear filters' }).focus();
    await page.keyboard.press('Enter');
    await expect(page.locator('#findings-title ~ ul li')).toHaveCount(FINDINGS.length);
    // The button went away with the filters: the focus is on the group of filters, not lost to the page.
    await expect(page.getByRole('button', { name: 'Clear filters' })).toHaveCount(0);
    await expect(page.locator('#findings-filters')).toBeFocused();
    await expect(page.getByRole('group', { name: 'Filter findings' })).toBeFocused();
  });

  test('given a queued run, when the user cancels it with the keyboard, then the run is gone and the focus is on the heading of the runs list', async ({
    page,
    server,
  }) => {
    await observe(page);
    const { api } = buildApi();
    api.autoAdvance = false;
    const queued = api.addRun(STARFALL, {
      status: 'queued',
      engine: null,
      startedAt: null,
      finishedAt: null,
      modules: [],
      input: { kind: 'folder', path: '/home/dev/queued-build' },
    });
    await start(page, server.origin, api, `/projects/${STARFALL}`);
    const cancel = page.getByRole('button', { name: /^Cancel run on .*queued-build/ });
    await cancel.focus();
    await page.keyboard.press('Enter');
    await expect(cancel).toHaveCount(0);
    expect(api.run(queued.id)).toBeUndefined();
    await expect(page.locator('#runs-title')).toBeFocused();
  });

  test('regression focus-refused-by-modal: given a project, when the user deletes it with the keyboard, then it is gone and the focus is on the main region', async ({
    page,
    server,
  }) => {
    await observe(page);
    const { api } = buildApi();
    await start(page, server.origin, api, '/projects');
    await expect(page.locator('main ul li').first()).toBeVisible();
    await page
      .getByRole('button', { name: /^Delete project/ })
      .first()
      .focus();
    await page.keyboard.press('Enter');
    await expect(page.locator('dialog[open]')).toBeVisible();
    await page.locator('dialog[open]').getByRole('button', { name: 'Delete' }).click();
    await expect(page.locator('dialog[open]')).toHaveCount(0);
    await expect(page.locator('#main')).toBeFocused();
    expect(api.allProjects()).toHaveLength(2);
  });

  test('regression focus-refused-by-modal: given a finished run, when the user deletes it with the keyboard, then the focus is on the main region', async ({
    page,
    server,
  }) => {
    await observe(page);
    const { api } = buildApi();
    await start(page, server.origin, api, `/projects/${STARFALL}`);
    await page
      .getByRole('button', { name: /^Delete the run on / })
      .first()
      .focus();
    await page.keyboard.press('Enter');
    await expect(page.locator('dialog[open]')).toBeVisible();
    await page.locator('dialog[open]').getByRole('button', { name: 'Delete' }).click();
    await expect(page.locator('dialog[open]')).toHaveCount(0);
    await expect(page.locator('#main')).toBeFocused();
  });
});

test.describe('F2 acceptance: the minimum window size 960 x 600', () => {
  for (const tag of tags) {
    test(`given long names, paths and excerpts in ${tag}, when each screen shows at 960 x 600, then nothing overflows horizontally`, async ({
      page,
      server,
    }) => {
      await observe(page);
      await page.setViewportSize({ width: 960, height: 600 });
      const { api, run, hostile } = buildApi(tag);
      await start(page, server.origin, api, '/projects');
      await expect(page.locator('main ul li').first()).toBeVisible();
      expect(await overflow(page)).toEqual({ page: 0, elements: [] });

      await page.goto(`${server.origin}/projects/${hostile.id}`);
      await expect(page.locator('main h1')).toBeVisible();
      expect(await overflow(page)).toEqual({ page: 0, elements: [] });

      await page.goto(`${server.origin}/projects/${STARFALL}`);
      await expect(page.locator('main ul li').first()).toBeVisible();
      expect(await overflow(page)).toEqual({ page: 0, elements: [] });

      await page.goto(`${server.origin}/runs/${run.id}`);
      await expect(page.locator('#findings-title ~ ul li').first()).toBeVisible();
      await page.locator('#artifacts-title button').click();
      await expect(page.locator('#artifacts-panel li').first()).toBeVisible();
      expect(await overflow(page)).toEqual({ page: 0, elements: [] });

      await page.goto(`${server.origin}/settings`);
      await expect(page.locator('#ai-base-url')).toBeVisible();
      expect(await overflow(page)).toEqual({ page: 0, elements: [] });
    });
  }
});
