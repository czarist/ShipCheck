// F13 acceptance, browser part (docs/testing.md layers 6 and 10): the Audio Cues results screen and the module
// choice of the new-run form in the production build under the strict CSP of docs/desktop.md 5.3, in every
// shipped language: zero CSP violations, WCAG 2.1 A and AA with axe in every state (judged, not judged, every state
// at once), keyboard use, no horizontal overflow at 960 x 600, text from the logs shown as plain text, and
// nothing animated under `prefers-reduced-motion`. The API is the mocked one.
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import type { Page } from '@playwright/test';
import {
  brokenSession,
  mixedSession,
  structureOnly,
} from '../../src/testing/audio-cues-fixtures.ts';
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
  path: string | null = 'session.audio-cues.json',
): PlannedFinding =>
  ({
    moduleId: 'audio_cues',
    code,
    severity: 'medium',
    params,
    location: { path, line: null },
    evidence: { excerpt: null },
  }) as PlannedFinding;

const FINDINGS: PlannedFinding[] = [
  finding('audio_cues.log_invalid', { logProblem: 'time_order', logPointer: '' }),
  finding('audio_cues.cue_without_alternative', { cueId: 'low_health_beep', occurrences: 4 }),
  finding('audio_cues.cue_direction_lost', {
    cueId: 'enemy_footstep_near',
    windowMs: 200,
    occurrences: 6,
    directionLost: 2,
    maxUncoveredPermille: 0,
    firstOccurrenceIndex: 8,
    firstOccurrenceMs: 20000,
  }),
];

type Doc = ReturnType<typeof brokenSession>;

function audioApi(tag = 'en', document: Doc = brokenSession()) {
  const api = new MockApi();
  api.settings.language = tag;
  const run = api.addRun(STARFALL, { findings: FINDINGS, artifacts: 1 });
  api.setModuleResult(run.id, 'audio_cues', document, 'audio_cues.summary/1');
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

test.describe('F13 acceptance: Audio Cues under the strict CSP', () => {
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
    const { api, run } = audioApi('en', mixedSession());
    api.requireToken = SESSION_TOKEN;
    await start(page, server.origin, api, `/runs/${run.id}`);
    await expect(page.locator('#audio-cues-title')).toBeVisible();
    await expect(page.locator('#audio-cues-found')).toHaveText('9');
    await expect(page.locator('#audio-cues-not-analyzed')).toContainText('Only 3 of 9');
    await expect(page.locator('li[data-log]')).toHaveCount(3);
    await expect(page.locator('li[data-log]').first()).toContainText('<b>Boss fight</b>');
    await expect(page.locator('#findings-title ~ ul')).toContainText('the whole log');
    await expect(page.locator('#findings-title ~ ul')).toContainText(
      'The first one is audio event 8 of the log (counting from 0), at 20,000 ms.',
    );

    const injected = await page.evaluate(
      () => document.querySelectorAll('main script, main img, main iframe, main b').length,
    );
    expect(injected).toBe(0);
    // Only the drawings of the logs: no drawing comes from the text of a file.
    expect(await page.locator('main svg[data-chart]').count()).toBe(
      await page.locator('main svg[role="img"]').count(),
    );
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

test.describe('F13 acceptance: accessibility of Audio Cues (WCAG 2.1 A and AA)', () => {
  for (const tag of tags) {
    test(`given the judged result in ${tag}, when axe checks the screen and the focus ring of the button, then there is no violation`, async ({
      page,
      server,
    }) => {
      await observe(page);
      const { api, run } = audioApi(tag);
      await start(page, server.origin, api, `/runs/${run.id}`);
      await expect(page.locator('li[data-cue]').first()).toBeVisible();
      expect(await axe(page)).toEqual([]);
      await page.locator('#audio-cues-show-findings').focus();
      expect(await axe(page)).toEqual([]);
    });

    for (const [name, make] of [
      ['not judged', (): Doc => structureOnly()],
      ['every state at once', (): Doc => mixedSession()],
      ['no log found', (): Doc => ({ logsTotal: 0, logsAnalyzed: 0, thresholds: null, logs: [] })],
    ] as const) {
      test(`given a result with ${name} in ${tag}, when axe checks the screen, then there is no violation`, async ({
        page,
        server,
      }) => {
        await observe(page);
        const { api, run } = audioApi(tag, make());
        await start(page, server.origin, api, `/runs/${run.id}`);
        await expect(page.locator('#audio-cues-found')).toBeVisible();
        expect(await axe(page)).toEqual([]);
      });
    }

    test(`given the new-run form in ${tag}, when axe checks the module choice with the module chosen, then there is no violation`, async ({
      page,
      server,
    }) => {
      await observe(page);
      const { api } = audioApi(tag);
      await start(page, server.origin, api, `/projects/${STARFALL}`);
      await expect(page.locator('#run-module-audio_cues')).toBeVisible();
      expect(await axe(page), 'closed').toEqual([]);
      await page.locator('#run-module-audio_cues').check();
      expect(await axe(page), 'chosen').toEqual([]);
    });

    test(`given the chart and its table opened in ${tag}, when axe checks the page, then there is no violation, and at 960 x 600 nothing but the table regions overflows`, async ({
      page,
      server,
    }) => {
      await observe(page);
      await page.setViewportSize({ width: 960, height: 600 });
      const { api, run } = audioApi(tag);
      await start(page, server.origin, api, `/runs/${run.id}`);
      await expect(page.locator('svg[data-chart="audio-timeline"]').first()).toBeVisible();
      expect(await axe(page), 'closed').toEqual([]);
      expect(await overflow(page), 'closed').toEqual({ page: 0, elements: [] });
      for (const summary of await page.locator('#audio-cues summary').all()) {
        await summary.click();
      }
      expect(await axe(page), 'open').toEqual([]);
      expect(await overflow(page), 'open').toEqual({ page: 0, elements: [] });
    });
  }

  test('given a user who prefers reduced motion, when the chart shows, then nothing in it is animated', async ({
    page,
    server,
  }) => {
    await observe(page);
    await page.emulateMedia({ reducedMotion: 'reduce' });
    const { api, run } = audioApi();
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

test.describe('F13 acceptance: keyboard use', () => {
  test('given the screen, when the user tabs from the top, then the module choice is first, the chart table is reached and the button shows the findings of the module', async ({
    page,
    server,
  }) => {
    await observe(page);
    const { api, run } = audioApi();
    await start(page, server.origin, api, `/runs/${run.id}`);
    await expect(page.locator('li[data-cue]').first()).toBeVisible();
    await tabTo(page, '#audio-cues summary');
    await page.keyboard.press('Enter');
    await tabTo(page, '#audio-cues [role="region"]');
    await tabTo(page, '#audio-cues-show-findings');
    await page.keyboard.press('Enter');
    await expect(page.locator('#filter-module')).toHaveValue('audio_cues');
  });

  test('given the new-run form, when the user tabs, then the Audio cues module is the first one and a space chooses it', async ({
    page,
    server,
  }) => {
    await observe(page);
    const { api } = audioApi();
    await start(page, server.origin, api, `/projects/${STARFALL}`);
    await expect(page.locator('#run-modules')).toBeVisible();
    await tabTo(page, '#run-module-audio_cues');
    await page.keyboard.press('Space');
    await expect(page.locator('#run-module-audio_cues')).toBeChecked();
    await page.keyboard.press('Tab');
    await expect(page.locator('#run-module-build_integrity')).toBeFocused();
    await expect(page.locator('#run-module-build_integrity')).not.toBeChecked();
  });
});
