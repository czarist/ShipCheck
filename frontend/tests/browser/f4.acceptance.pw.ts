// F4 acceptance, browser part (docs/testing.md layers 6 and 10), stage 1: the Input Sequence panel and the module
// choice of the new-run form in the production build under the strict CSP of docs/desktop.md 5.3, in every shipped
// language: zero CSP violations, WCAG 2.1 A and AA with axe in every state, keyboard use, no horizontal overflow at
// 960 x 600, and text from the recordings shown as plain text. The API is the mocked one (the real one for
// the statistics and the seven rule codes is B11); stage 2 adds the charts (timeline and curves, golden numbers of B11).
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import type { Page } from '@playwright/test';
import {
  goldenBroken,
  mixedSession,
  recordedSession,
  structureOnly,
} from '../../src/testing/input-sequence-fixtures.ts';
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
const HOSTILE_PATH = `takes/${'a-very-long-folder-name/'.repeat(5)}<img src=x onerror=alert(1)>\u{202E}nosj.input-sequence.json`;

const sequenceFinding = (
  code: string,
  params: Record<string, unknown>,
  path: string | null,
  severity: PlannedFinding['severity'] = 'high',
): PlannedFinding =>
  ({
    moduleId: 'input_sequence',
    code,
    severity,
    params,
    location: { path, line: null },
    evidence: { excerpt: null },
  }) as PlannedFinding;

/** Findings of Input Sequence, one of them with a long and hostile path, and the ones B11 will add. */
const FINDINGS: PlannedFinding[] = [
  sequenceFinding(
    'input_sequence.sequence_invalid',
    { sequenceProblem: 'time_order', sequencePointer: '/events/3/0' },
    HOSTILE_PATH,
  ),
  sequenceFinding(
    'input_sequence.sequence_invalid',
    { sequenceProblem: 'unreadable', sequencePointer: '' },
    'takes/broken.input-sequence.json',
  ),
  sequenceFinding(
    'input_sequence.sequence_empty',
    {},
    'takes/silence.input-sequence.json',
    'medium',
  ),
  sequenceFinding(
    'input_sequence.sequences_not_analyzed',
    { maxSequences: 6, sequencesTotal: 8 },
    null,
    'medium',
  ),
  sequenceFinding(
    'input_sequence.dead_zone_large',
    { deviceId: 'pad', controlName: 'left_x', deadZonePermille: 300, maxDeadZonePermille: 150 },
    'takes/a.input-sequence.json',
    'medium',
  ),
  sequenceFinding(
    'input_sequence.response_slow',
    { deviceId: 'pad', controlName: 'a', responseP95Ms: 180, maxResponseMs: 100 },
    'takes/a.input-sequence.json',
    'high',
  ),
];

type Doc = ReturnType<typeof mixedSession>;

/** A mocked backend with one finished run that has an Input Sequence result; AI is set up unless `ai` is false. */
function sequenceApi(tag = 'en', document: Doc = mixedSession()) {
  const api = new MockApi();
  api.settings.language = tag;
  const run = api.addRun(STARFALL, { findings: FINDINGS, artifacts: 9 });
  api.setModuleResult(run.id, 'input_sequence', document, 'input_sequence.summary/1');
  return { api, run };
}

async function start(
  page: Page,
  origin: string,
  api: MockApi,
  path: string,
  ready = 'main h1',
  pickers = false,
): Promise<void> {
  const tag = api.settings.language;
  await installFakeDesktop(page, undefined, pickers);
  await routeBackend(page, api);
  await page.goto(`${origin}${path}`);
  await expect(page.locator('html')).toHaveAttribute('lang', tag);
  await expect(page.locator(ready)).toBeVisible();
}

/**
 * Axe after every animated section has played its entrance: the sections below the fold animate when they scroll
 * into view (AOS), and axe would read colors that are mid-transition.
 */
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
async function tabTo(page: Page, selector: string, max = 200): Promise<void> {
  for (let press = 0; press < max; press++) {
    await page.keyboard.press('Tab');
    if (await page.evaluate((sel) => document.activeElement?.matches(sel) ?? false, selector))
      return;
  }
  throw new Error(`the keyboard never reached ${selector}`);
}

test.describe('F4 acceptance: Input Sequence under the strict CSP', () => {
  test('given a finished run with recordings, when the user reads the panel and the findings, then there is no CSP violation, no console error, no foreign request and the text of the recordings is plain text', async ({
    page,
    server,
  }) => {
    const observed = await observe(page);
    const dialogs: string[] = [];
    page.on('dialog', (dialog) => {
      dialogs.push(dialog.message());
      void dialog.dismiss();
    });
    const { api, run } = sequenceApi();
    api.requireToken = SESSION_TOKEN;
    await start(page, server.origin, api, `/runs/${run.id}`);
    await expect(page.locator('#input-sequence-title')).toBeVisible();
    await expect(page.locator('#input-sequence-found')).toHaveText('8');
    await expect(page.locator('#input-sequence-not-analyzed')).toContainText('Only 3 of 8');
    await expect(page.locator('li[data-recording]')).toHaveCount(3);
    await expect(page.locator('#findings-title ~ ul')).toContainText(
      '<img src=x onerror=alert(1)>',
    );
    await expect(page.locator('#findings-title ~ ul')).toContainText('the whole recording');

    const injected = await page.evaluate(
      () => document.querySelectorAll('main script, main img, main iframe, main b').length,
    );
    expect(injected).toBe(0);
    // The only drawings are the charts the fixture has: one timeline and one curve, none from the text of a file.
    expect(await page.locator('main svg').count()).toBe(2);
    expect(await page.locator('main svg[data-chart]').count()).toBe(2);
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
});

test.describe('F4 acceptance: accessibility of Input Sequence and the module choice (WCAG 2.1 A and AA)', () => {
  for (const tag of tags) {
    test(`given recordings in every state in ${tag}, when axe checks the panel and the focus ring of the button, then there is no violation`, async ({
      page,
      server,
    }) => {
      await observe(page);
      const { api, run } = sequenceApi(tag);
      await start(page, server.origin, api, `/runs/${run.id}`);
      await expect(page.locator('li[data-recording]').first()).toBeVisible();
      expect(await axe(page)).toEqual([]);
      await page.locator('#input-sequence button').first().focus();
      expect(await axe(page)).toEqual([]);
    });

    test(`given the statistics of B11 and the structure of B10 in ${tag}, when axe checks each, then there is no violation`, async ({
      page,
      server,
    }) => {
      await observe(page);
      const states: [string, Doc][] = [
        ['with statistics', recordedSession()],
        ['structure only', structureOnly()],
        [
          'none found',
          { sequencesTotal: 0, sequencesAnalyzed: 0, thresholds: null, sequences: [] },
        ],
      ];
      for (const [name, document] of states) {
        const { api, run } = sequenceApi(tag, document);
        await start(page, server.origin, api, `/runs/${run.id}`);
        await expect(page.locator('#input-sequence-title')).toBeVisible();
        await expect(page.locator('#input-sequence-found')).toBeVisible();
        expect(await axe(page), name).toEqual([]);
      }
    });

    test(`given the new-run form in ${tag}, when axe checks the module choice, a chosen module and a violation, then there is no violation`, async ({
      page,
      server,
    }) => {
      await observe(page);
      const { api } = sequenceApi(tag);
      await start(page, server.origin, api, `/projects/${STARFALL}`);
      await expect(page.locator('#run-modules')).toBeVisible();
      expect(await axe(page), 'closed').toEqual([]);
      await page.locator('#run-module-input_sequence').check();
      expect(await axe(page), 'chosen').toEqual([]);
      // The backend does not have the module any more: the violation is placed next to the choice.
      api.modules = api.modules.filter((module) => module.id !== 'input_sequence');
      await page.locator('#run-path').fill('/home/dev/recordings/racer');
      await page.locator('form button[type="submit"]').click();
      await expect(page.locator('#run-modules-error')).toBeVisible();
      expect(await axe(page), 'violation').toEqual([]);
    });
  }
});

test.describe('F4 acceptance: keyboard use', () => {
  test('given the new-run form, when the user uses only the keyboard, then the modules are reached before the path, a space chooses one and the run starts with exactly the chosen modules', async ({
    page,
    server,
  }) => {
    await observe(page);
    const { api } = sequenceApi();
    await start(page, server.origin, api, `/projects/${STARFALL}`);
    await expect(page.locator('#run-modules')).toBeVisible();
    await tabTo(page, '#run-module-audio_cues');
    await page.keyboard.press('Tab');
    await expect(page.locator('#run-module-build_integrity')).toBeFocused();
    await page.keyboard.press('Tab');
    await expect(page.locator('#run-module-input_sequence')).toBeFocused();
    await page.keyboard.press('Space');
    await expect(page.locator('#run-module-input_sequence')).toBeChecked();
    await expect(page.locator('#run-module-build_integrity')).not.toBeChecked();
    await page.keyboard.press('Tab');
    await expect(page.locator('#run-module-layout_stress')).toBeFocused();
    await expect(page.locator('#run-module-layout_stress')).not.toBeChecked();
    await page.keyboard.press('Tab');
    await expect(page.locator('#run-module-performance_budget')).toBeFocused();
    await expect(page.locator('#run-module-performance_budget')).not.toBeChecked();
    await page.keyboard.press('Tab');
    await expect(page.locator('#run-module-session_stability')).toBeFocused();
    await expect(page.locator('#run-module-session_stability')).not.toBeChecked();
    await page.keyboard.press('Tab');
    await expect(page.locator('#run-module-ui_contrast')).toBeFocused();
    await expect(page.locator('#run-module-ui_contrast')).not.toBeChecked();
    await page.keyboard.press('Tab');
    await expect(page.locator('#run-path')).toBeFocused();
    await page.keyboard.type('/home/dev/recordings/racer');
    await page.keyboard.press('Enter');
    await expect(page.locator('#runs-title ~ ul > li').first()).toContainText(
      '/home/dev/recordings/racer',
    );
    const posts = api.requests.filter((request) => request.method === 'POST');
    expect(posts).toHaveLength(1);
    expect(JSON.parse(posts[0]?.body ?? '')).toEqual({
      input: { kind: 'folder', path: '/home/dev/recordings/racer' },
      moduleIds: ['input_sequence'],
    });
  });

  test('given no module chosen, when the run starts, then the request has no moduleIds and every module runs', async ({
    page,
    server,
  }) => {
    await observe(page);
    const { api } = sequenceApi();
    await start(page, server.origin, api, `/projects/${STARFALL}`);
    await page.locator('#run-path').fill('/home/dev/builds/starfall');
    await page.locator('form button[type="submit"]').click();
    await expect(page.locator('#runs-title ~ ul > li').first()).toContainText(
      '/home/dev/builds/starfall',
    );
    const posts = api.requests.filter((request) => request.method === 'POST');
    expect(JSON.parse(posts[0]?.body ?? '')).toEqual({
      input: { kind: 'folder', path: '/home/dev/builds/starfall' },
    });
  });

  test('given the show-findings button, when the user presses it with the keyboard, then the list is filtered by the module and the focus moves to the filters', async ({
    page,
    server,
  }) => {
    await observe(page);
    const { api, run } = sequenceApi();
    await start(page, server.origin, api, `/runs/${run.id}`);
    await expect(page.locator('#input-sequence-title')).toBeVisible();
    await tabTo(page, '#input-sequence button');
    await page.keyboard.press('Enter');
    await expect(page.locator('#filter-module')).toHaveValue('input_sequence');
    await expect(page.locator('#findings-filters')).toBeFocused();
  });

  test('given a table that is wider than the window, when the user tabs, then the scrollable region of the table is reached', async ({
    page,
    server,
  }) => {
    await observe(page);
    await page.setViewportSize({ width: 960, height: 600 });
    const { api, run } = sequenceApi();
    await start(page, server.origin, api, `/runs/${run.id}`);
    await expect(page.locator('li[data-recording]').first()).toBeVisible();
    await tabTo(page, '#input-sequence div.overflow-x-auto[role="region"]');
    expect(
      await page.evaluate(() => document.activeElement?.getAttribute('aria-label') ?? ''),
    ).toContain('Measurements per control of');
  });
});

test.describe('F4 acceptance: the minimum window size 960 x 600', () => {
  for (const tag of tags) {
    test(`given long paths and every state in ${tag}, when the run page and the new-run form show at 960 x 600, then nothing but the table regions overflows horizontally`, async ({
      page,
      server,
    }) => {
      await observe(page);
      await page.setViewportSize({ width: 960, height: 600 });
      const { api, run } = sequenceApi(tag);
      await start(page, server.origin, api, `/runs/${run.id}`);
      await expect(page.locator('li[data-recording]').first()).toBeVisible();
      expect(await overflow(page)).toEqual({ page: 0, elements: [] });

      await page.goto(`${server.origin}/projects/${STARFALL}`);
      await expect(page.locator('#run-modules')).toBeVisible();
      expect(await overflow(page)).toEqual({ page: 0, elements: [] });
    });
  }
});

test.describe('F4 acceptance: the desktop shell', () => {
  test('given the choosers of the desktop, when the user chooses a folder and a module, then both reach the request', async ({
    page,
    server,
  }) => {
    await observe(page);
    const { api } = sequenceApi();
    await start(page, server.origin, api, `/projects/${STARFALL}`, 'main h1', true);
    await page.evaluate(() => {
      (window as unknown as Record<string, unknown>)['__pickResult'] = '/home/dev/recordings/racer';
    });
    await page.locator('form button[type="button"]').first().click();
    await expect(page.locator('#run-path')).toHaveValue('/home/dev/recordings/racer');
    await page.locator('#run-module-input_sequence').check();
    await page.locator('form button[type="submit"]').click();
    await expect(page.locator('#runs-title ~ ul > li').first()).toContainText(
      '/home/dev/recordings/racer',
    );
    const posts = api.requests.filter((request) => request.method === 'POST');
    expect(JSON.parse(posts[0]?.body ?? '').moduleIds).toEqual(['input_sequence']);
  });
});

test.describe('F4 acceptance, stage 2: the charts of the Input Sequence panel', () => {
  test('given the golden result of B11, when the panel shows, then each recording has its timeline and each axis its curve, as images with a text alternative, drawn without a CSP violation', async ({
    page,
    server,
  }) => {
    const observed = await observe(page);
    const { api, run } = sequenceApi('en', goldenBroken());
    await start(page, server.origin, api, `/runs/${run.id}`);
    await expect(page.locator('svg[data-chart="timeline"]')).toHaveCount(2);
    await expect(page.locator('svg[data-chart="curve"]')).toHaveCount(4);
    for (const svg of await page.locator('svg[data-chart]').all()) {
      await expect(svg).toHaveAttribute('role', 'img');
      expect(((await svg.getAttribute('aria-label')) ?? '').length).toBeGreaterThan(20);
      const box = await svg.boundingBox();
      expect(box?.width ?? 0).toBeGreaterThan(50);
      expect(box?.height ?? 0).toBeGreaterThan(30);
    }
    // the hole of session-a, left_y: 12 dots, and the line stops where the data stops
    const hole = page.locator('li[data-recording="0"] [data-curve]').nth(1);
    await expect(hole.locator('circle')).toHaveCount(12);
    await expect(hole.locator('polyline')).toHaveCount(1);
    expect(observed.violations).toEqual([]);
    expect(observed.failedRequests).toEqual([]);
  });

  test('given a chart, when the user uses only the keyboard, then the summary opens the table, Enter and Space both work and the table region can be scrolled by the keyboard', async ({
    page,
    server,
  }) => {
    await observe(page);
    await page.setViewportSize({ width: 960, height: 600 });
    const { api, run } = sequenceApi('en', goldenBroken());
    await start(page, server.origin, api, `/runs/${run.id}`);
    await tabTo(page, 'app-activity-timeline summary');
    await page.keyboard.press('Enter');
    await expect(page.locator('app-activity-timeline details').first()).toHaveJSProperty(
      'open',
      true,
    );
    await tabTo(page, 'app-activity-timeline [role="region"]');
    await expect(page.locator('app-activity-timeline [role="region"]').first()).toBeFocused();
    await page.keyboard.press('PageDown');
    await tabTo(page, 'app-curve-chart summary');
    await page.keyboard.press('Space');
    await expect(page.locator('app-curve-chart details').first()).toHaveJSProperty('open', true);
  });

  for (const tag of tags) {
    test(`given the charts and their tables opened in ${tag}, when axe checks the page, then there is no violation, and at 960 x 600 nothing but the table regions overflows`, async ({
      page,
      server,
    }) => {
      await observe(page);
      await page.setViewportSize({ width: 960, height: 600 });
      const { api, run } = sequenceApi(tag, goldenBroken());
      await start(page, server.origin, api, `/runs/${run.id}`);
      await expect(page.locator('svg[data-chart="curve"]').first()).toBeVisible();
      expect(await axe(page), 'closed').toEqual([]);
      expect(await overflow(page), 'closed').toEqual({ page: 0, elements: [] });
      for (const summary of await page.locator('#input-sequence summary').all()) {
        await summary.click();
      }
      expect(await axe(page), 'open').toEqual([]);
      expect(await overflow(page), 'open').toEqual({ page: 0, elements: [] });
    });
  }

  test('given a user who prefers reduced motion, when the charts show, then nothing in them is animated', async ({
    page,
    server,
  }) => {
    await observe(page);
    await page.emulateMedia({ reducedMotion: 'reduce' });
    const { api, run } = sequenceApi('en', goldenBroken());
    await start(page, server.origin, api, `/runs/${run.id}`);
    await expect(page.locator('svg[data-chart]').first()).toBeVisible();
    const animated = await page.evaluate(
      () =>
        Array.from(document.querySelectorAll('svg[data-chart], svg[data-chart] *')).filter(
          (element) =>
            getComputedStyle(element).animationName !== 'none' ||
            element.getAnimations().length > 0,
        ).length,
    );
    expect(animated).toBe(0);
  });
});
