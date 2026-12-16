// F3 acceptance, browser part (docs/testing.md layers 6 and 10): the Build Integrity view, the AI report with its
// preview and the native choosers of the new-run form in the production build under the strict CSP of
// docs/desktop.md 5.3, in every shipped language: zero CSP violations, WCAG 2.1 A and AA with axe in every state,
// keyboard use, no horizontal overflow at 960 x 600, and text of the analyzed build and of the AI answer shown as
// plain text. The API is the mocked one (the real one for these endpoints is B8 and B9).
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import type { Page } from '@playwright/test';
import { API_EXAMPLES } from '../../src/testing/generated/api-examples.ts';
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
const RESULTS = API_EXAMPLES.getModuleResult['200'];
const HOSTILE_PATH = `Data/${'a-very-long-folder-name/'.repeat(5)}<img src=x onerror=alert(1)>\u{202E}fdp.bin`;
const HOSTILE_ANSWER = '<script>alert(1)</script> and <b>bold</b>\nsecond line';

const biFinding = (
  code: string,
  params: Record<string, unknown>,
  path: string | null,
  severity: PlannedFinding['severity'] = 'high',
): PlannedFinding =>
  ({
    moduleId: 'build_integrity',
    code,
    severity,
    params,
    location: { path, line: null },
    evidence: { excerpt: null },
  }) as PlannedFinding;

/** Findings of Build Integrity of every kind, one of them with a long and hostile path. */
const FINDINGS: PlannedFinding[] = [
  biFinding('build_integrity.file_missing', { fileGroup: 'audio' }, HOSTILE_PATH),
  biFinding(
    'build_integrity.file_size_mismatch',
    { fileGroup: 'default', expectedBytes: 1048576, actualBytes: 1024 },
    'Data/core.bin',
    'medium',
  ),
  biFinding(
    'build_integrity.file_hash_mismatch',
    { fileGroup: 'default', expectedSha256: 'a'.repeat(64), actualSha256: 'b'.repeat(64) },
    'Data/hash.bin',
  ),
  biFinding(
    'build_integrity.file_case_mismatch',
    { fileGroup: 'audio', foundPath: 'Data/Music.OGG' },
    'Data/music.ogg',
    'low',
  ),
  biFinding(
    'build_integrity.broken_reference',
    { referenceTarget: 'Data/missing.bin' },
    'Data/a.json',
  ),
  biFinding('build_integrity.unexpected_file', {}, 'Data/extra.bin', 'low'),
  biFinding('build_integrity.hash_not_checked', { fileGroup: 'default' }, 'Data/big.bin', 'info'),
  biFinding(
    'build_integrity.hashing_limited',
    { limitedBy: 'bytes', maxHashedBytes: 8589934592, notChecked: 12 },
    null,
    'medium',
  ),
];

type Doc = unknown;

/** A mocked backend with one finished run that has a Build Integrity result; AI is set up unless `ai` is false. */
function buildApi(tag = 'en', document: Doc = RESULTS.brokenBuild.document, ai = true) {
  const api = new MockApi();
  api.settings = structuredClone(
    ai ? API_EXAMPLES.getSettings['200'].aiEnabled : API_EXAMPLES.getSettings['200'].fresh,
  ) as never;
  api.settings.language = tag;
  const run = api.addRun(STARFALL, { findings: FINDINGS, artifacts: 7 });
  api.setModuleResult(run.id, 'build_integrity', document);
  api.aiReportText = HOSTILE_ANSWER;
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
        .filter((element) => !element.closest('[hidden], .sr-only'))
        .filter((element) => element.getBoundingClientRect().right > width + 0.5)
        .map((element) => `${element.tagName.toLowerCase()}.${String(element.className)}`),
    };
  });
}

test.describe('F3 acceptance: Build Integrity and the AI report under the strict CSP', () => {
  test('given a finished run, when the user reads the summary, previews and confirms an AI report, then there is no CSP violation, no console error, no foreign request, no dialog and the answer is plain text', async ({
    page,
    server,
  }) => {
    const observed = await observe(page);
    const dialogs: string[] = [];
    page.on('dialog', (dialog) => {
      dialogs.push(dialog.message());
      void dialog.dismiss();
    });
    const { api, run } = buildApi();
    api.requireToken = SESSION_TOKEN;
    api.aiReportPolls = 1;
    await start(page, server.origin, api, `/runs/${run.id}`);
    await expect(page.locator('#integrity-title')).toBeVisible();
    await expect(page.locator('#integrity-state')).toHaveText('Manifest valid');
    await expect(page.locator('#integrity-status-title ~ ul > li').first()).toBeVisible();
    await expect(page.locator('#findings-title ~ ul')).toContainText(
      '<img src=x onerror=alert(1)>',
    );

    // Nothing is sent before the confirmation.
    await page.locator('#ai-report-preview-button-build_integrity').click();
    await expect(page.locator('#ai-report-confirm-build_integrity')).toBeVisible();
    await expect(page.locator('#ai-report-instruction-build_integrity')).toHaveAttribute(
      'lang',
      'en',
    );
    expect(api.requests.filter((request) => request.method === 'POST')).toHaveLength(0);
    await page.locator('#ai-report-confirm-build_integrity').click();
    await expect(page.locator('#ai-report-text-build_integrity')).toBeVisible({ timeout: 15_000 });
    expect(api.requests.filter((request) => request.method === 'POST')).toHaveLength(1);
    await expect(page.locator('#ai-report-text-build_integrity')).toContainText(
      '<script>alert(1)</script>',
    );
    await expect(page.locator('[aria-live="polite"]')).toContainText('AI report: Ready.');

    const injected = await page.evaluate(
      () =>
        document.querySelectorAll('main script, main img, main iframe, main svg, main b').length,
    );
    expect(injected).toBe(0);
    // The line break of the answer comes from CSS, not from markup.
    expect(
      await page
        .locator('#ai-report-text-build_integrity')
        .evaluate((el) => getComputedStyle(el).whiteSpace),
    ).toBe('pre-wrap');
    expect(
      await page
        .locator('#ai-report-text-build_integrity')
        .evaluate((el) => el.querySelector('br')),
    ).toBeNull();
    const isolated = await page.evaluate(() =>
      Array.from(document.querySelectorAll('main bdi')).every(
        (element) => getComputedStyle(element).unicodeBidi === 'isolate',
      ),
    );
    expect(isolated).toBe(true);

    expect(dialogs).toEqual([]);
    expect(observed.violations).toEqual([]);
    // The one message of the console is the browser's own note of the 404 that the contract defines as the answer
    // to "no AI report was requested yet" (`ai_report.not_found`): it is not an error of the page.
    expect(observed.consoleErrors).toEqual([
      'Failed to load resource: the server responded with a status of 404 (Not Found)',
    ]);
    expect(
      api.requests.filter(
        (request) => request.method === 'GET' && request.path.endsWith('/ai-report'),
      ),
    ).not.toHaveLength(0);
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

  test('given a backend that does not have the AI operations, when the run opens, then the summary and findings work and the panel says what failed', async ({
    page,
    server,
  }) => {
    const observed = await observe(page);
    const { api, run } = buildApi();
    api.aiOperations = 'unimplemented';
    await start(page, server.origin, api, `/runs/${run.id}`);
    await expect(page.locator('#integrity-title')).toBeVisible();
    await expect(
      page.locator('#ai-report-title-build_integrity ~ app-failure-alert [role="alert"]'),
    ).toBeVisible();
    await expect(page.locator('#findings-title ~ ul li').first()).toBeVisible();
    expect(await axe(page)).toEqual([]);
    expect(observed.violations).toEqual([]);
  });
});

test.describe('F3 acceptance: accessibility of Build Integrity and the AI report (WCAG 2.1 A and AA)', () => {
  for (const tag of tags) {
    test(`given a run with a broken build in ${tag}, when axe checks the summary, the findings and the focus ring of the button, then there is no violation`, async ({
      page,
      server,
    }) => {
      await observe(page);
      const { api, run } = buildApi(tag);
      await start(page, server.origin, api, `/runs/${run.id}`);
      await expect(page.locator('#integrity-title')).toBeVisible();
      await expect(page.locator('#integrity-status-title ~ ul > li').first()).toBeVisible();
      expect(await axe(page)).toEqual([]);
      await page.locator('section[aria-labelledby="integrity-title"] button').first().focus();
      expect(await axe(page)).toEqual([]);
    });

    test(`given the other states of the manifest in ${tag}, when axe checks each, then there is no violation`, async ({
      page,
      server,
    }) => {
      await observe(page);
      for (const [name, document] of [
        ['invalid', RESULTS.invalidManifest.document],
        ['missing', RESULTS.noManifest.document],
        [
          'not checked',
          {
            ...structuredClone(RESULTS.brokenBuild.document),
            unexpectedChecked: false,
            unexpected: 0,
          },
        ],
      ] as const) {
        const { api, run } = buildApi(tag, document);
        await start(page, server.origin, api, `/runs/${run.id}`);
        await expect(page.locator('#integrity-title')).toBeVisible();
        expect(await axe(page), name).toEqual([]);
      }
    });

    test(`given the AI report in ${tag}, when axe checks the preview, the wait, the answer and a failed report, then there is no violation`, async ({
      page,
      server,
    }) => {
      await observe(page);
      const { api, run } = buildApi(tag);
      api.aiReportPolls = 2;
      await start(page, server.origin, api, `/runs/${run.id}`);
      await expect(page.locator('#ai-report-preview-button-build_integrity')).toBeEnabled();
      expect(await axe(page), 'closed').toEqual([]);

      await page.locator('#ai-report-preview-button-build_integrity').click();
      await expect(page.locator('#ai-report-confirm-build_integrity')).toBeVisible();
      expect(await axe(page), 'preview').toEqual([]);

      await page.locator('#ai-report-confirm-build_integrity').click();
      await expect(page.locator('#ai-report-pending-build_integrity')).toBeVisible();
      expect(await axe(page), 'pending').toEqual([]);
      await expect(page.locator('#ai-report-text-build_integrity')).toBeVisible({
        timeout: 15_000,
      });
      expect(await axe(page), 'ready').toEqual([]);

      api.aiReportOutcome = 'failed';
      await page.locator('#ai-report-preview-button-build_integrity').click();
      await page.locator('#ai-report-confirm-build_integrity').click();
      await expect(page.locator('#ai-report-failure-build_integrity')).toBeVisible({
        timeout: 15_000,
      });
      expect(await axe(page), 'failed').toEqual([]);
    });

    test(`given AI that is off in ${tag}, when the report is requested, then the refusal and the link to the settings have no violation`, async ({
      page,
      server,
    }) => {
      await observe(page);
      const { api, run } = buildApi(tag, RESULTS.brokenBuild.document, false);
      await start(page, server.origin, api, `/runs/${run.id}`);
      await page.locator('#ai-report-preview-button-build_integrity').click();
      await page.locator('#ai-report-confirm-build_integrity').click();
      await expect(page.locator('#ai-report-unavailable-build_integrity')).toBeVisible();
      expect(await axe(page)).toEqual([]);
      await page.locator('#ai-report-unavailable-build_integrity a').click();
      await expect(page).toHaveURL(/\/settings$/);
    });

    test(`given the new-run form of the desktop in ${tag}, when axe checks the choosers and a rejected chooser, then there is no violation`, async ({
      page,
      server,
    }) => {
      await observe(page);
      const { api } = buildApi(tag);
      await start(page, server.origin, api, `/projects/${STARFALL}`, 'main h1', true);
      await expect(page.locator('#run-pick-hint')).toBeVisible();
      expect(await axe(page)).toEqual([]);
      await page.evaluate(() => {
        (window as unknown as Record<string, unknown>)['__pickResult'] = { error: 'desktop.busy' };
      });
      await page.locator('form button[type="button"]').first().click();
      await expect(page.locator('#run-pick-error')).toBeVisible();
      expect(await axe(page)).toEqual([]);
    });
  }
});

/**
 * Presses Tab, as a keyboard user does, until the focus is on an element that matches `selector`; the test never
 * calls `focus()` itself, so what it proves is where the keyboard really is. Fails after `max` presses.
 */
async function tabTo(page: Page, selector: string, max = 200): Promise<void> {
  for (let press = 0; press < max; press++) {
    await page.keyboard.press('Tab');
    if (await page.evaluate((sel) => document.activeElement?.matches(sel) ?? false, selector))
      return;
  }
  throw new Error(`the keyboard never reached ${selector}`);
}

/** The id of the element that has the focus now (empty when it has none, or is the body). */
const focusedId = (page: Page): Promise<string> =>
  page.evaluate(() => document.activeElement?.id ?? '');

test.describe('F3 acceptance: keyboard use', () => {
  test('given the run page, when the user uses only the keyboard, then the focus follows the preview, the confirmation and the report, and never falls back to the page', async ({
    page,
    server,
  }) => {
    await observe(page);
    const { api, run } = buildApi();
    api.aiReportPolls = 1;
    await start(page, server.origin, api, `/runs/${run.id}`);
    await expect(page.locator('#ai-report-preview-button-build_integrity')).toBeEnabled();

    await tabTo(page, '#ai-report-preview-button-build_integrity');
    await page.keyboard.press('Enter');
    // Right after the key: the focus is on the heading of the preview, which was not on the page a moment ago.
    await expect(page.locator('#ai-report-preview-title-build_integrity')).toBeFocused();
    await expect(page.locator('#ai-report-confirm-build_integrity')).toBeVisible();
    await expect(page.locator('[aria-live="polite"]')).toContainText('Preview open');

    await tabTo(page, '#ai-report-confirm-build_integrity');
    await page.keyboard.press('Enter');
    await expect(page.locator('#ai-report-pending-build_integrity')).toBeFocused();
    await expect(page.locator('#ai-report-text-build_integrity')).toBeVisible({ timeout: 15_000 });
    // The status the focus was on is gone: the focus moves to the report, it is not lost to the page.
    await expect(page.locator('#ai-report-result-build_integrity')).toBeFocused();
    await expect(page.locator('[aria-live="polite"]')).toContainText('AI report: Ready.');
    await page.keyboard.press('Tab');
    await expect(page.locator('#ai-report-text-build_integrity')).toBeFocused();
  });

  test('given the open preview, when the user hides it with the keyboard, then the focus goes back to the button that opened it', async ({
    page,
    server,
  }) => {
    await observe(page);
    const { api, run } = buildApi();
    await start(page, server.origin, api, `/runs/${run.id}`);
    await expect(page.locator('#ai-report-preview-button-build_integrity')).toBeEnabled();
    await tabTo(page, '#ai-report-preview-button-build_integrity');
    await page.keyboard.press('Enter');
    await expect(page.locator('#ai-report-confirm-build_integrity')).toBeVisible();
    await tabTo(page, '#ai-report-confirm-build_integrity');
    await page.keyboard.press('Tab');
    expect(await page.evaluate(() => document.activeElement?.textContent?.trim() ?? '')).toBe(
      'Hide the preview',
    );
    await page.keyboard.press('Enter');
    await expect(page.locator('#ai-report-preview-button-build_integrity')).toBeFocused();
    expect(await focusedId(page)).toBe('ai-report-preview-button-build_integrity');
  });

  test('F7 given the preview opened on the run page, when the user goes to the projects page, then the status line no longer says the preview is open', async ({
    page,
    server,
  }) => {
    await observe(page);
    const { api, run } = buildApi();
    await start(page, server.origin, api, `/runs/${run.id}`);
    await expect(page.locator('#ai-report-preview-button-build_integrity')).toBeEnabled();
    await page.locator('#ai-report-preview-button-build_integrity').click();
    const status = page.locator('div[role="status"].sr-only');
    await expect(status).toHaveText(
      'Preview open. Read what would be sent, then confirm or hide it.',
    );
    await page.getByRole('link', { name: 'Projects', exact: true }).first().click();
    await expect(page).toHaveURL(/\/projects$/);
    await expect(status).toHaveText('');
  });

  test('given AI that is off, when the user confirms with the keyboard, then the focus moves to the message that says why', async ({
    page,
    server,
  }) => {
    await observe(page);
    const { api, run } = buildApi('en', RESULTS.brokenBuild.document, false);
    await start(page, server.origin, api, `/runs/${run.id}`);
    await expect(page.locator('#ai-report-preview-button-build_integrity')).toBeEnabled();
    await tabTo(page, '#ai-report-preview-button-build_integrity');
    await page.keyboard.press('Enter');
    await expect(page.locator('#ai-report-confirm-build_integrity')).toBeVisible();
    await tabTo(page, '#ai-report-confirm-build_integrity');
    await page.keyboard.press('Enter');
    await expect(page.locator('#ai-report-unavailable-build_integrity')).toBeFocused();
  });

  test('given the show-findings button, when the user presses it with the keyboard, then the list is filtered by the module and the focus moves to the filters', async ({
    page,
    server,
  }) => {
    await observe(page);
    const { api, run } = buildApi();
    await start(page, server.origin, api, `/runs/${run.id}`);
    await expect(page.locator('#integrity-title')).toBeVisible();
    await tabTo(page, 'section[aria-labelledby="integrity-title"] button');
    await page.keyboard.press('Enter');
    await expect(page.locator('#filter-module')).toHaveValue('build_integrity');
    await expect(page.locator('#findings-filters')).toBeFocused();
  });
});

test.describe('F3 acceptance: choosers of the desktop', () => {
  test('given a plain browser, when the new-run form shows, then there is no chooser', async ({
    page,
    server,
  }) => {
    await observe(page);
    const { api } = buildApi();
    await start(page, server.origin, api, `/projects/${STARFALL}`);
    await expect(page.locator('#run-path')).toBeVisible();
    await expect(page.locator('#run-pick-hint')).toHaveCount(0);
  });

  test('given the desktop shell, when the user chooses a folder and then a zip, then the field and the kind follow, the path stays editable and nothing starts by itself', async ({
    page,
    server,
  }) => {
    await observe(page);
    const { api } = buildApi();
    await start(page, server.origin, api, `/projects/${STARFALL}`, 'main h1', true);
    const calls = () =>
      page.evaluate(() => (window as unknown as { __pickCalls?: number }).__pickCalls ?? 0);
    expect(await calls()).toBe(0);
    await page.evaluate(() => {
      (window as unknown as Record<string, unknown>)['__pickResult'] = '/home/dev/builds/starfall';
    });
    await page.locator('form button[type="button"]').first().click();
    await expect(page.locator('#run-path')).toHaveValue('/home/dev/builds/starfall');
    await expect(page.locator('#run-path')).toBeFocused();
    await expect(page.locator('#run-kind')).toHaveValue('folder');
    await page.evaluate(() => {
      (window as unknown as Record<string, unknown>)['__pickResult'] = '/home/dev/builds/s.zip';
    });
    await page.locator('form button[type="button"]').nth(1).click();
    await expect(page.locator('#run-path')).toHaveValue('/home/dev/builds/s.zip');
    await expect(page.locator('#run-kind')).toHaveValue('zip');
    await page.locator('#run-path').fill('/home/dev/builds/typed.zip');
    expect(await calls()).toBe(2);
    expect(api.requests.filter((request) => request.method === 'POST')).toHaveLength(0);
  });
});

test.describe('F3 acceptance: the minimum window size 960 x 600', () => {
  for (const tag of tags) {
    test(`given long paths and the preview open in ${tag}, when the run page and the new-run form show at 960 x 600, then nothing overflows horizontally`, async ({
      page,
      server,
    }) => {
      await observe(page);
      await page.setViewportSize({ width: 960, height: 600 });
      const { api, run } = buildApi(tag);
      await start(page, server.origin, api, `/runs/${run.id}`);
      await expect(page.locator('#integrity-status-title ~ ul > li').first()).toBeVisible();
      expect(await overflow(page)).toEqual({ page: 0, elements: [] });
      await page.locator('#ai-report-preview-button-build_integrity').click();
      await expect(page.locator('#ai-report-confirm-build_integrity')).toBeVisible();
      expect(await overflow(page)).toEqual({ page: 0, elements: [] });
      await page.locator('#ai-report-confirm-build_integrity').click();
      await expect(page.locator('#ai-report-text-build_integrity')).toBeVisible({
        timeout: 15_000,
      });
      expect(await overflow(page)).toEqual({ page: 0, elements: [] });

      await page.goto(`${server.origin}/projects/${STARFALL}`);
      await expect(page.locator('#run-path')).toBeVisible();
      expect(await overflow(page)).toEqual({ page: 0, elements: [] });
    });
  }
});
