// F5 acceptance (UX polish and accessibility pass): the audit, as tests. Every screen, in every shipped language:
// a title that names the page, one h1 and no skipped heading level, one main landmark, a visible focus on every stop
// of the keyboard path in a sensible order, no horizontal scroll at 960 x 600 and at 200% zoom (480 x 300 CSS
// pixels), content shown without animation under `prefers-reduced-motion`, and axe (WCAG 2.1 A and AA).
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import type { Page } from '@playwright/test';
import { API_EXAMPLES } from '../../src/testing/generated/api-examples.ts';
import { goldenBroken } from '../../src/testing/input-sequence-fixtures.ts';
import { MockApi } from '../../src/testing/mock-api.ts';
import { axeViolations } from './support/axe.ts';
import {
  BUILD_ROOT,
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
const titlesByTag = Object.fromEntries(
  tags.map((tag) => [
    tag,
    JSON.parse(readFileSync(join(BUILD_ROOT, `locales/${tag}.json`), 'utf8')).page_title as Record<
      string,
      string
    >,
  ]),
);

const STARFALL = '0198f3c2-7b1e-7c3a-9d41-5a6f0e2b8c11';

interface Screen {
  readonly name: string;
  readonly title: 'projects' | 'project' | 'run' | 'settings';
  readonly path: (runId: string) => string;
  readonly empty?: boolean;
}

const SCREENS: Screen[] = [
  { name: 'projects', title: 'projects', path: () => '/projects' },
  { name: 'projects (none yet)', title: 'projects', path: () => '/projects', empty: true },
  { name: 'project and the new-run form', title: 'project', path: () => `/projects/${STARFALL}` },
  { name: 'run with both modules', title: 'run', path: (id) => `/runs/${id}` },
  { name: 'settings', title: 'settings', path: () => '/settings' },
];

function backend(tag: string, screen: Screen) {
  const api = new MockApi(screen.empty ? { empty: true } : undefined);
  api.settings.language = tag;
  const run = api.addRun(STARFALL, { artifacts: 9 });
  api.setModuleResult(
    run.id,
    'build_integrity',
    API_EXAMPLES.getModuleResult['200'].noManifest.document,
  );
  api.setModuleResult(run.id, 'input_sequence', goldenBroken(), 'input_sequence.summary/1');
  return { api, run };
}

async function open(page: Page, origin: string, tag: string, screen: Screen): Promise<void> {
  await observe(page);
  const { api, run } = backend(tag, screen);
  await installFakeDesktop(page, undefined, true);
  await routeBackend(page, api);
  await page.goto(`${origin}${screen.path(run.id)}`);
  await expect(page.locator('html')).toHaveAttribute('lang', tag);
  await expect(page.locator('main h1')).toBeVisible();
  for (const section of await page.locator('main [data-aos]').all()) {
    await section.scrollIntoViewIfNeeded();
  }
  await page.waitForTimeout(700);
  await page.evaluate(() => window.scrollTo(0, 0));
}

/** Elements that hide what does not fit (overflow hidden or clip) while their content is wider than they are. */
const clipped = (page: Page) =>
  page.evaluate(() =>
    Array.from(document.body.querySelectorAll('main *, header *'))
      .filter((el) => {
        const style = getComputedStyle(el);
        const hides = ['hidden', 'clip'].includes(style.overflowX);
        return (
          hides &&
          style.display !== 'inline' &&
          !el.matches('.sr-only, .sr-only *') &&
          el.scrollWidth > el.clientWidth + 1
        );
      })
      .map((el) => `${el.tagName.toLowerCase()}.${String(el.className).slice(0, 60)}`),
  );

const pageOverflow = (page: Page) =>
  page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth);

for (const tag of tags) {
  for (const screen of SCREENS) {
    test.describe(`F5 audit, ${screen.name}, ${tag}`, () => {
      test('given the screen, then it has a title, one h1, ordered headings and one main landmark', async ({
        page,
        server,
      }) => {
        await open(page, server.origin, tag, screen);
        const names = titlesByTag[tag] as Record<string, string>;
        await expect(page).toHaveTitle(`${names[screen.title]} - ShipCheck`);
        const levels = await page.evaluate(() =>
          Array.from(document.querySelectorAll('h1, h2, h3, h4, h5, h6')).map((h) =>
            Number(h.tagName.slice(1)),
          ),
        );
        expect(levels.filter((level) => level === 1)).toHaveLength(1);
        for (let i = 1; i < levels.length; i++) {
          expect(
            (levels[i] as number) - (levels[i - 1] as number),
            `heading ${i} jumps from h${levels[i - 1]} to h${levels[i]}`,
          ).toBeLessThanOrEqual(1);
        }
        await expect(page.locator('main')).toHaveCount(1);
      });

      test('given the keyboard, then every stop shows a focus indicator inside the window', async ({
        page,
        server,
      }) => {
        await open(page, server.origin, tag, screen);
        const stops: { desc: string; indicator: boolean; top: number; inView: boolean }[] = [];
        for (let press = 0; press < 150; press++) {
          await page.keyboard.press('Tab');
          const stop = await page.evaluate(() => {
            const el = document.activeElement as HTMLElement | null;
            if (!el || el === document.body) return null;
            const style = getComputedStyle(el);
            const box = el.getBoundingClientRect();
            return {
              desc: `${el.tagName.toLowerCase()}#${el.id}.${String(el.className).slice(0, 40)}`,
              indicator:
                (style.outlineStyle !== 'none' && parseFloat(style.outlineWidth) >= 2) ||
                style.boxShadow !== 'none',
              top: box.top + window.scrollY,
              inView: box.bottom > 0 && box.top < window.innerHeight,
            };
          });
          if (stop === null) break;
          stops.push(stop);
        }
        expect(stops.length).toBeGreaterThan(3);
        expect(stops.filter((stop) => !stop.indicator).map((stop) => stop.desc)).toEqual([]);
        expect(stops.filter((stop) => !stop.inView).map((stop) => stop.desc)).toEqual([]);
      });

      test('given the viewports 960 x 600 and 480 x 300 (what 200% zoom of the minimum window leaves), then the page never scrolls sideways and no container clips its content', async ({
        page,
        server,
      }) => {
        await open(page, server.origin, tag, screen);
        for (const size of [
          { width: 960, height: 600 },
          { width: 480, height: 300 },
        ]) {
          await page.setViewportSize(size);
          await page.waitForTimeout(200);
          expect(await pageOverflow(page), `${size.width} px wide`).toBeLessThanOrEqual(0);
          expect(await clipped(page), `${size.width} px wide`).toEqual([]);
        }
      });

      for (const theme of ['dark', 'light'] as const) {
        test(`given reduced motion and the ${theme} theme, then every section is shown at once, and axe finds no violation`, async ({
          page,
          server,
        }) => {
          await page.emulateMedia({ reducedMotion: 'reduce' });
          await open(page, server.origin, tag, screen);
          await page.evaluate(
            (name) => document.documentElement.setAttribute('data-theme', name),
            theme,
          );
          const hidden = await page.evaluate(
            () =>
              Array.from(document.querySelectorAll('main [data-aos]')).filter(
                (el) => getComputedStyle(el).opacity !== '1',
              ).length,
          );
          expect(hidden).toBe(0);
          expect(await axeViolations(page)).toEqual([]);
        });
      }
    });
  }
}

// The semantic colours (src/styles.css) are on the severity badges, the failed status and the error texts: axe reads
// their real contrast in both languages.
for (const tag of tags) {
  test(`F5 semantic colours: every severity, a failed run and a violation of a field in ${tag}, when axe checks the page, then there is no violation`, async ({
    page,
    server,
  }) => {
    await observe(page);
    const api = new MockApi();
    api.settings.language = tag;
    const severities = ['critical', 'high', 'medium', 'low', 'info'] as const;
    const run = api.addRun(STARFALL, {
      artifacts: 5,
      findings: severities.map(
        (severity) =>
          ({
            moduleId: 'build_integrity',
            code: 'build_integrity.manifest_missing',
            severity,
            params: {},
            location: { path: null, line: null },
            evidence: { excerpt: null },
          }) as never,
      ),
    });
    api.addRun(STARFALL, { status: 'failed', phase: null } as never);
    await installFakeDesktop(page, undefined, true);
    await routeBackend(page, api);
    await page.goto(`${server.origin}/runs/${run.id}`);
    await expect(page.locator('main h1')).toBeVisible();
    await expect(page.locator('#findings-title ~ ul > li')).toHaveCount(5);
    await page.waitForTimeout(700);
    for (const section of await page.locator('main [data-aos]').all()) {
      await section.scrollIntoViewIfNeeded();
    }
    await page.waitForTimeout(700);
    expect(await axeViolations(page), 'run page').toEqual([]);
    await page.goto(`${server.origin}/projects/${STARFALL}`);
    await expect(page.locator('main h1')).toBeVisible();
    await page.locator('#run-path').fill('/home/dev/builds/aurora');
    await page.locator('#run-kind').selectOption('zip');
    await page.locator('#run-path').fill('relative/path');
    await page.locator('form button[type="submit"]').click();
    await expect(page.locator('#run-path-error')).toBeVisible();
    await page.waitForTimeout(700);
    expect(await axeViolations(page), 'violation').toEqual([]);
  });
}

// The failed states of the run page and the error texts of the settings, in both languages and both themes.
for (const tag of tags) {
  for (const theme of ['dark', 'light'] as const) {
    test.describe(`F5 failed states, ${tag}, ${theme} theme`, () => {
      const settle = async (page: Page) => {
        for (const section of await page.locator('main [data-aos]').all()) {
          await section.scrollIntoViewIfNeeded();
        }
        await page.waitForTimeout(700);
        await page.evaluate(
          (name) => document.documentElement.setAttribute('data-theme', name),
          theme,
        );
        await page.waitForTimeout(100);
      };

      test('given a run that failed, when axe checks the run page itself, then there is no violation', async ({
        page,
        server,
      }) => {
        await observe(page);
        const api = new MockApi();
        api.settings.language = tag;
        const run = api.addRun(STARFALL, { status: 'failed', phase: null, artifacts: 0 } as never);
        await installFakeDesktop(page, undefined, true);
        await routeBackend(page, api);
        await page.goto(`${server.origin}/runs/${run.id}`);
        await expect(page.locator('main h1')).toBeVisible();
        await expect(
          page.locator('main [data-status="failed"], main app-run-status-badge').first(),
        ).toBeVisible();
        await settle(page);
        expect(await axeViolations(page)).toEqual([]);
      });

      test('given a run page that cannot be read, when axe checks the failure alert, then there is no violation', async ({
        page,
        server,
      }) => {
        await observe(page);
        const api = new MockApi();
        api.settings.language = tag;
        const run = api.addRun(STARFALL, { artifacts: 1 });
        api.forceNext('getRun', '404', 'runNotFound');
        await installFakeDesktop(page, undefined, true);
        await routeBackend(page, api);
        await page.goto(`${server.origin}/runs/${run.id}`);
        await expect(page.locator('main [role="alert"]').first()).toBeVisible();
        await settle(page);
        expect(await axeViolations(page)).toEqual([]);
      });

      test('given the settings with their error texts, when axe checks them, then there is no violation', async ({
        page,
        server,
      }) => {
        await observe(page);
        const api = new MockApi();
        api.settings.language = tag;
        await installFakeDesktop(page, undefined, true);
        await routeBackend(page, api);
        await page.goto(`${server.origin}/settings`);
        await expect(page.locator('#ai-base-url')).toBeVisible();
        await expect(page.locator('html')).toHaveAttribute('lang', tag);
        await page.locator('#ai-enabled').check();
        await page.locator('#ai-model').fill('glm');
        await page.locator('#ai-model').fill('');
        // Enter submits the form only while the save button is enabled; the button follows the change after the
        // next render, so wait for that (a disabled submit button blocks implicit submission).
        await expect(page.locator('form button[type="submit"]')).toBeEnabled();
        await page.locator('#ai-model').press('Enter');
        await expect(page.locator('#ai-enabled-error')).toBeVisible();
        await settle(page);
        expect(await axeViolations(page), 'enabled without a model').toEqual([]);
        await page.locator('#ai-base-url').fill('http://insecure.example.com/v1');
        await page.locator('#ai-base-url').press('Enter');
        await expect(page.locator('#ai-base-url-error')).toBeVisible();
        expect(await axeViolations(page), 'insecure address').toEqual([]);
      });
    });
  }
}
