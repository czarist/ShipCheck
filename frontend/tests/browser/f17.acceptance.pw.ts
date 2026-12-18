// F17 acceptance, browser part (docs/testing.md layers 6 and 10): the Session Stability results screen and the module
// choice of the new-run form in the production build under the strict CSP of docs/desktop.md 5.3, in every shipped
// language: zero CSP violations (the charts are drawn with SVG attributes, never an inline style), WCAG 2.1 A and AA
// with axe in every state (judged, not judged, every state at once, the table of a chart open), keyboard use, no
// horizontal overflow at 960 x 600, text from the logs shown as plain text, a table beside each chart, and nothing
// animated under `prefers-reduced-motion`. The API is the mocked one.
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import type { Page } from '@playwright/test';
import { MockApi, type PlannedFinding } from '../../src/testing/mock-api.ts';
import {
  hostileLogs,
  soakLogs,
  structureOnly,
} from '../../src/testing/session-stability-fixtures.ts';
import { axeViolations } from './support/axe.ts';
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

const finding = (
  code: string,
  params: Record<string, unknown>,
  severity: PlannedFinding['severity'] = 'medium',
): PlannedFinding =>
  ({
    moduleId: 'session_stability',
    code,
    severity,
    params,
    location: { path: 'soak.session-stability.json', line: null },
    evidence: { excerpt: null },
  }) as PlannedFinding;

const FINDINGS: PlannedFinding[] = [
  finding(
    'session_stability.log_invalid',
    { sessionProblem: 'syntax', sessionPointer: '' },
    'high',
  ),
  finding('session_stability.bytes_leak_suspected', {
    resourceId: 'process_memory',
    resourceKind: 'memory',
    trendBytesPerMinute: 15733657,
    maxTrendBytesPerMinute: 5242880,
    startBytes: 838860800,
    endBytes: 1558183936,
    analyzedMs: 3300000,
  }),
  finding('session_stability.series_gap', {
    resourceId: 'scene_objects',
    sampleGaps: 2,
    longestSampleGapMs: 90000,
    firstGapMs: 1200000,
    maxGapMs: 60000,
  }),
];

type Doc = ReturnType<typeof soakLogs>;

function sessionApi(tag = 'en', document: Doc = soakLogs()) {
  const api = new MockApi();
  api.settings.language = tag;
  const run = api.addRun(STARFALL, { findings: FINDINGS, artifacts: 1 });
  api.setModuleResult(run.id, 'session_stability', document, 'session_stability.summary/1');
  return { api, run };
}

async function start(page: Page, origin: string, api: MockApi, path: string): Promise<void> {
  const tag = api.settings.language;
  await installFakeDesktop(page);
  await routeBackend(page, api);
  await page.goto(`${origin}${path}`);
  await expect(page.locator('html')).toHaveAttribute('lang', tag);
  await expect(page.locator('main h1')).toBeVisible();
}

/** Axe after every animated section has played its entrance (AOS), as in the other acceptance tests. */
async function axe(page: Page): Promise<string[]> {
  for (const section of await page.locator('main [data-aos]').all()) {
    await section.scrollIntoViewIfNeeded();
    await expect(section).toHaveClass(/aos-animate/);
  }
  await page.waitForTimeout(700);
  await page.evaluate(() => window.scrollTo(0, 0));
  return axeViolations(page);
}

async function overflow(page: Page): Promise<{ page: number; elements: string[] }> {
  return page.evaluate(() => {
    const width = document.documentElement.clientWidth;
    return {
      page: document.documentElement.scrollWidth - width,
      elements: Array.from(document.body.querySelectorAll('*'))
        .filter((element) => !element.closest('[hidden], .sr-only, [role="region"]'))
        .filter((element) => element.getBoundingClientRect().right > width + 0.5)
        .map((element) => `${element.tagName.toLowerCase()}.${String(element.className)}`),
    };
  });
}

/** Presses Tab until the focus is on an element that matches `selector`; the test never calls `focus()` itself. */
async function tabTo(page: Page, selector: string, max = 400): Promise<void> {
  for (let press = 0; press < max; press++) {
    await page.keyboard.press('Tab');
    if (await page.evaluate((sel) => document.activeElement?.matches(sel) ?? false, selector))
      return;
  }
  throw new Error(`the keyboard never reached ${selector}`);
}

test.describe('F17 acceptance: Session Stability under the strict CSP', () => {
  test('given a finished run, when the user reads the screen and the findings, then there is no CSP violation, no foreign request and the text of the logs is plain text', async ({
    page,
    server,
  }) => {
    const observed = await observe(page);
    const dialogs: string[] = [];
    page.on('dialog', (dialog) => {
      dialogs.push(dialog.message());
      void dialog.dismiss();
    });
    const { api, run } = sessionApi('en', hostileLogs());
    api.requireToken = SESSION_TOKEN;
    await start(page, server.origin, api, `/runs/${run.id}`);
    await expect(page.locator('#session-stability-title')).toBeVisible();
    await expect(page.locator('#session-stability-found')).toHaveText('1');
    await expect(page.locator('li[data-log]').first()).toContainText('<b>x</b>');
    await expect(page.locator('#findings-title ~ ul')).toContainText('the whole log');
    await expect(page.locator('#findings-title ~ ul')).toContainText('55 minutes');

    const injected = await page.evaluate(
      () => document.querySelectorAll('main script, main img, main iframe, main b').length,
    );
    expect(injected).toBe(0);
    // The charts are drawings made of SVG attributes: no inline style.
    expect(await page.locator('main [style]').count()).toBe(0);
    const isolated = await page.evaluate(() =>
      Array.from(document.querySelectorAll('main bdi')).every(
        (element) => getComputedStyle(element).unicodeBidi === 'isolate',
      ),
    );
    expect(isolated).toBe(true);

    expect(dialogs).toEqual([]);
    expect(observed.violations).toEqual([]);
    // The AI panel asks once whether a report exists: the 404 `ai_report.not_found` is the contract's answer.
    expect(observed.consoleErrors).toEqual([
      'Failed to load resource: the server responded with a status of 404 (Not Found)',
    ]);
    expect(observed.failedRequests).toEqual([]);
    for (const url of observed.requests) {
      expect(
        url.startsWith(server.origin) || url.startsWith(`${BACKEND_ORIGIN}/api/v1/`),
        `unexpected request ${url}`,
      ).toBe(true);
      expect(url).not.toContain(SESSION_TOKEN);
    }
    for (const request of api.requests) {
      expect(request.headers['authorization']).toBe(`Bearer ${SESSION_TOKEN}`);
    }
  });

  test('given a resource with a trend, when the user reads it, then the chart has a text alternative and a table with the same values', async ({
    page,
    server,
  }) => {
    await observe(page);
    const { api, run } = sessionApi();
    await start(page, server.origin, api, `/runs/${run.id}`);
    const first = page.locator('li[data-resource="0"]');
    await expect(first.locator('svg[data-chart="session-trend"]')).toHaveAttribute('role', 'img');
    await expect(first.locator('svg[data-chart="session-trend"]')).toHaveAttribute(
      'aria-label',
      /process_memory/,
    );
    await expect(first.locator('[data-chart-part="point"]')).toHaveCount(32);
    await first.locator('details[data-part="trend-table"] summary').click();
    await expect(first.locator('tr[data-slot]')).toHaveCount(32);
    const stepped = page.locator('li[data-resource="1"]');
    await expect(stepped.locator('[data-chart-part="step"]')).toHaveCount(1);
    const gaps = page.locator('li[data-resource="4"]');
    await expect(gaps.locator('[data-chart-part="empty-slot"]')).toHaveCount(3);
  });
});

test.describe('F17 acceptance: accessibility of Session Stability (WCAG 2.1 A and AA)', () => {
  for (const tag of tags) {
    test(`given the judged result in ${tag}, when axe checks the screen, the table of a chart open and the focus ring of the button, then there is no violation`, async ({
      page,
      server,
    }) => {
      await observe(page);
      const { api, run } = sessionApi(tag);
      await start(page, server.origin, api, `/runs/${run.id}`);
      await expect(page.locator('li[data-resource]').first()).toBeVisible();
      expect(await axe(page), 'closed').toEqual([]);
      await page.locator('li[data-resource="0"] details summary').click();
      expect(await axe(page), 'open').toEqual([]);
      await page.locator('#session-stability-show-findings').focus();
      expect(await axe(page), 'focus').toEqual([]);
    });

    for (const [name, make] of [
      ['not judged', (): Doc => structureOnly()],
      ['no log found', (): Doc => ({ logsTotal: 1, logsAnalyzed: 1, thresholds: null, logs: [] })],
    ] as const) {
      test(`given a result with ${name} in ${tag}, when axe checks the screen, then there is no violation`, async ({
        page,
        server,
      }) => {
        await observe(page);
        const { api, run } = sessionApi(tag, make());
        await start(page, server.origin, api, `/runs/${run.id}`);
        await expect(page.locator('#session-stability-found')).toBeVisible();
        expect(await axe(page)).toEqual([]);
      });
    }

    test(`given the new-run form in ${tag}, when axe checks the module choice with the module chosen, then there is no violation`, async ({
      page,
      server,
    }) => {
      await observe(page);
      const { api } = sessionApi(tag);
      await start(page, server.origin, api, `/projects/${STARFALL}`);
      await expect(page.locator('#run-module-session_stability')).toBeVisible();
      expect(await axe(page), 'closed').toEqual([]);
      await page.locator('#run-module-session_stability').check();
      expect(await axe(page), 'chosen').toEqual([]);
    });

    test(`given the screen at 960 x 600 in ${tag}, when the page is measured, then nothing overflows`, async ({
      page,
      server,
    }) => {
      await observe(page);
      await page.setViewportSize({ width: 960, height: 600 });
      const { api, run } = sessionApi(tag, hostileLogs());
      await start(page, server.origin, api, `/runs/${run.id}`);
      await expect(page.locator('li[data-resource]').first()).toBeVisible();
      await page.locator('li[data-resource="0"] details summary').click();
      expect(await overflow(page)).toEqual({ page: 0, elements: [] });
    });
  }

  test('given a user who prefers reduced motion, when the charts show, then nothing in them is animated', async ({
    page,
    server,
  }) => {
    await observe(page);
    await page.emulateMedia({ reducedMotion: 'reduce' });
    const { api, run } = sessionApi();
    await start(page, server.origin, api, `/runs/${run.id}`);
    await expect(page.locator('[data-chart="session-trend"]').first()).toBeVisible();
    const animated = await page.evaluate(
      () =>
        Array.from(
          document.querySelectorAll('[data-chart="session-trend"], [data-chart="session-trend"] *'),
        ).filter(
          (element) =>
            getComputedStyle(element).animationName !== 'none' ||
            element.getAnimations().length > 0,
        ).length,
    );
    expect(animated).toBe(0);
  });
});

test.describe('F17 acceptance: keyboard use', () => {
  test('given the screen, when the user tabs from the top, then a chart table opens with the keyboard and the button shows the findings of the module', async ({
    page,
    server,
  }) => {
    await observe(page);
    const { api, run } = sessionApi();
    await start(page, server.origin, api, `/runs/${run.id}`);
    await expect(page.locator('li[data-resource]').first()).toBeVisible();
    await tabTo(page, 'li[data-resource="0"] details summary');
    await page.keyboard.press('Enter');
    await expect(page.locator('li[data-resource="0"] details')).toHaveAttribute('open', '');
    await tabTo(page, '#session-stability-show-findings');
    await page.keyboard.press('Enter');
    await expect(page.locator('#filter-module')).toHaveValue('session_stability');
  });

  test('given the new-run form, when the user tabs, then a space chooses the session stability module', async ({
    page,
    server,
  }) => {
    await observe(page);
    const { api } = sessionApi();
    await start(page, server.origin, api, `/projects/${STARFALL}`);
    await expect(page.locator('#run-modules')).toBeVisible();
    await tabTo(page, '#run-module-session_stability');
    await page.keyboard.press('Space');
    await expect(page.locator('#run-module-session_stability')).toBeChecked();
    await expect(page.locator('#run-module-performance_budget')).not.toBeChecked();
  });
});
