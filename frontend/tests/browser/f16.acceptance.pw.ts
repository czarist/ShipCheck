// F16 acceptance, browser part (docs/testing.md layers 6 and 10): the Layout Stress results screen and the module
// choice of the new-run form in the production build under the strict CSP of docs/desktop.md 5.3, in every
// shipped language: zero CSP violations (the figures are drawn with SVG attributes, never an inline style), WCAG
// 2.1 A and AA with axe in every state (judged, not judged, every state at once), keyboard use, no horizontal
// overflow at 960 x 600, text from the exports shown as plain text, a table beside each figure, and nothing
// animated under `prefers-reduced-motion`. The API is the mocked one.
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import type { Page } from '@playwright/test';
import {
  brokenExports,
  completeExports,
  mixedExports,
  structureOnly,
} from '../../src/testing/layout-stress-fixtures.ts';
import { MockApi, type PlannedFinding } from '../../src/testing/mock-api.ts';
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
    moduleId: 'layout_stress',
    code,
    severity,
    params,
    location: { path: 'layouts.layout-stress.json', line: null },
    evidence: { excerpt: null },
  }) as PlannedFinding;

const VIEWPORT = { screenId: 'inventory', viewportWidthPx: 1280, viewportHeightPx: 720 } as const;

const FINDINGS: PlannedFinding[] = [
  finding('layout_stress.export_invalid', { layoutProblem: 'syntax', layoutPointer: '' }, 'high'),
  finding('layout_stress.element_outside_viewport', {
    ...VIEWPORT,
    elementId: 'use_button',
    outsideViewportPermille: 125,
  }),
  finding('layout_stress.interactive_overlap', {
    ...VIEWPORT,
    elementId: 'heal_button',
    otherElementId: 'buff_button',
    overlapPermille: 400,
  }),
];

type Doc = ReturnType<typeof brokenExports>;

function layoutApi(tag = 'en', document: Doc = brokenExports()) {
  const api = new MockApi();
  api.settings.language = tag;
  const run = api.addRun(STARFALL, { findings: FINDINGS, artifacts: 1 });
  api.setModuleResult(run.id, 'layout_stress', document, 'layout_stress.summary/1');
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
async function tabTo(page: Page, selector: string, max = 250): Promise<void> {
  for (let press = 0; press < max; press++) {
    await page.keyboard.press('Tab');
    if (await page.evaluate((sel) => document.activeElement?.matches(sel) ?? false, selector))
      return;
  }
  throw new Error(`the keyboard never reached ${selector}`);
}

test.describe('F16 acceptance: Layout Stress under the strict CSP', () => {
  test('given a finished run, when the user reads the screen and the findings, then there is no CSP violation, no foreign request and the text of the exports is plain text', async ({
    page,
    server,
  }) => {
    const observed = await observe(page);
    const dialogs: string[] = [];
    page.on('dialog', (dialog) => {
      dialogs.push(dialog.message());
      void dialog.dismiss();
    });
    const { api, run } = layoutApi('en', mixedExports());
    api.requireToken = SESSION_TOKEN;
    await start(page, server.origin, api, `/runs/${run.id}`);
    await expect(page.locator('#layout-stress-title')).toBeVisible();
    await expect(page.locator('#layout-stress-found')).toHaveText('6');
    await expect(page.locator('#layout-stress-not-analyzed')).toContainText('Only 4 of 6');
    await expect(page.locator('li[data-export]')).toHaveCount(4);
    await expect(page.locator('li[data-export]').first()).toContainText('<b>x</b>');
    await expect(page.locator('#findings-title ~ ul')).toContainText('the whole export');
    await expect(page.locator('#findings-title ~ ul')).toContainText('12.5% of the element');

    const injected = await page.evaluate(
      () => document.querySelectorAll('main script, main img, main iframe, main b').length,
    );
    expect(injected).toBe(0);
    // The figures are drawings made of SVG attributes: no inline style.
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

  test('given a layout with failing elements, when the user reads it, then each figure has a text alternative and a table with the same elements', async ({
    page,
    server,
  }) => {
    await observe(page);
    const { api, run } = layoutApi();
    await start(page, server.origin, api, `/runs/${run.id}`);
    const first = page.locator('li[data-layout="0"]');
    await expect(first.locator('svg[data-chart="layout-figure"]')).toHaveAttribute('role', 'img');
    await expect(first.locator('svg[data-chart="layout-figure"]')).toHaveAttribute(
      'aria-label',
      /3 elements with a problem/,
    );
    await expect(first.locator('rect[data-chart-part="box"]')).toHaveCount(3);
    await expect(first.locator('tr[data-item]')).toHaveCount(3);
    await expect(first.locator('tr[data-item="2"]')).toContainText(
      'Partly outside the visible area',
    );
    await expect(first.locator('tr[data-item="2"]')).toContainText('Clipped by an ancestor');
  });
});

test.describe('F16 acceptance: accessibility of Layout Stress (WCAG 2.1 A and AA)', () => {
  for (const tag of tags) {
    test(`given the judged result in ${tag}, when axe checks the screen and the focus ring of the button, then there is no violation`, async ({
      page,
      server,
    }) => {
      await observe(page);
      const { api, run } = layoutApi(tag);
      await start(page, server.origin, api, `/runs/${run.id}`);
      await expect(page.locator('li[data-layout]').first()).toBeVisible();
      expect(await axe(page)).toEqual([]);
      await page.locator('#layout-stress-show-findings').focus();
      expect(await axe(page)).toEqual([]);
    });

    for (const [name, make] of [
      ['not judged', (): Doc => structureOnly()],
      ['every state at once', (): Doc => mixedExports()],
      ['the stricter level and nothing failing', (): Doc => completeExports()],
      [
        'no export found',
        (): Doc => ({ exportsTotal: 1, exportsAnalyzed: 1, thresholds: null, exports: [] }),
      ],
    ] as const) {
      test(`given a result with ${name} in ${tag}, when axe checks the screen, then there is no violation`, async ({
        page,
        server,
      }) => {
        await observe(page);
        const { api, run } = layoutApi(tag, make());
        await start(page, server.origin, api, `/runs/${run.id}`);
        await expect(page.locator('#layout-stress-found')).toBeVisible();
        expect(await axe(page)).toEqual([]);
      });
    }

    test(`given the new-run form in ${tag}, when axe checks the module choice with the module chosen, then there is no violation`, async ({
      page,
      server,
    }) => {
      await observe(page);
      const { api } = layoutApi(tag);
      await start(page, server.origin, api, `/projects/${STARFALL}`);
      await expect(page.locator('#run-module-layout_stress')).toBeVisible();
      expect(await axe(page), 'closed').toEqual([]);
      await page.locator('#run-module-layout_stress').check();
      expect(await axe(page), 'chosen').toEqual([]);
    });

    test(`given the screen at 960 x 600 in ${tag}, when the page is measured, then nothing overflows`, async ({
      page,
      server,
    }) => {
      await observe(page);
      await page.setViewportSize({ width: 960, height: 600 });
      const { api, run } = layoutApi(tag, mixedExports());
      await start(page, server.origin, api, `/runs/${run.id}`);
      await expect(page.locator('li[data-layout]').first()).toBeVisible();
      expect(await overflow(page)).toEqual({ page: 0, elements: [] });
    });
  }

  test('given a user who prefers reduced motion, when the figures show, then nothing in them is animated', async ({
    page,
    server,
  }) => {
    await observe(page);
    await page.emulateMedia({ reducedMotion: 'reduce' });
    const { api, run } = layoutApi();
    await start(page, server.origin, api, `/runs/${run.id}`);
    await expect(page.locator('[data-chart="layout-figure"]').first()).toBeVisible();
    const animated = await page.evaluate(
      () =>
        Array.from(
          document.querySelectorAll('[data-chart="layout-figure"], [data-chart="layout-figure"] *'),
        ).filter(
          (element) =>
            getComputedStyle(element).animationName !== 'none' ||
            element.getAnimations().length > 0,
        ).length,
    );
    expect(animated).toBe(0);
  });
});

test.describe('F16 acceptance: keyboard use', () => {
  test('given the screen, when the user tabs from the top, then the button shows the findings of the module', async ({
    page,
    server,
  }) => {
    await observe(page);
    const { api, run } = layoutApi();
    await start(page, server.origin, api, `/runs/${run.id}`);
    await expect(page.locator('li[data-layout]').first()).toBeVisible();
    await tabTo(page, '#layout-stress-show-findings');
    await page.keyboard.press('Enter');
    await expect(page.locator('#filter-module')).toHaveValue('layout_stress');
  });

  test('given the new-run form, when the user tabs, then a space chooses the layout stress module', async ({
    page,
    server,
  }) => {
    await observe(page);
    const { api } = layoutApi();
    await start(page, server.origin, api, `/projects/${STARFALL}`);
    await expect(page.locator('#run-modules')).toBeVisible();
    await tabTo(page, '#run-module-layout_stress');
    await page.keyboard.press('Space');
    await expect(page.locator('#run-module-layout_stress')).toBeChecked();
    await expect(page.locator('#run-module-performance_budget')).not.toBeChecked();
  });
});
