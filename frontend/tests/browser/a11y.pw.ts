// WCAG 2.1 A and AA with axe on the shell page, in every shipped language, on the start and failure screen of the
// desktop (restarting and failed) and on the picker alert of a failed language change, plus keyboard use of the
// skip link and the language picker and no horizontal overflow at the minimum window size (docs/i18n.md "Other
// tests"; docs/testing.md layer 10; F2 extends it to every screen).
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import AxeBuilder from '@axe-core/playwright';
import type { Page } from '@playwright/test';
import { MockApi } from '../../src/testing/mock-api.ts';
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

/** Axe on the whole page after the entrance animations have finished (mid-transition colors would be read). */
async function violationsOf(page: Page): Promise<string[]> {
  await expect(page.locator('main [data-aos]').first()).toHaveClass(/aos-animate/);
  await page.waitForTimeout(700);
  const results = await new AxeBuilder({ page })
    .withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa'])
    .analyze();
  return results.violations.map(
    (v) => `${v.id}: ${v.nodes.map((n) => n.target.join(' ')).join(', ')}`,
  );
}

async function emitStatus(page: Page, status: unknown): Promise<void> {
  await page.evaluate(
    (value) => (window as unknown as { __emitStatus(s: unknown): void }).__emitStatus(value),
    status,
  );
}

/** Opens the page with a fake desktop, ready, in the given language (picked in the picker). */
async function openIn(page: Page, origin: string, tag: string, api = new MockApi()): Promise<void> {
  await observe(page);
  await installFakeDesktop(page);
  await routeBackend(page, api);
  await page.goto(`${origin}/`);
  await expect(page.getByText('The local engine is ready.')).toBeVisible();
  await page.locator('#app-language').selectOption(tag);
  await expect(page.locator('html')).toHaveAttribute('lang', tag);
}

const FAILED = {
  state: 'failed',
  code: 'backend.exited_early',
  params: { exitCode: 1, attempts: 3 },
};

test.describe('accessibility of the shell page', () => {
  for (const tag of tags) {
    test(`given the page in ${tag}, when axe checks WCAG 2.1 A and AA, then there is no violation`, async ({
      page,
      server,
    }) => {
      await observe(page);
      await installFakeDesktop(page);
      await routeBackend(page, new MockApi());
      await page.goto(`${server.origin}/`);
      await expect(page.getByText('The local engine is ready.')).toBeVisible();
      await page.getByLabel('Language').selectOption(tag);
      await expect(page.locator('html')).toHaveAttribute('lang', tag);
      // Entrance animations must have finished, or the colors axe reads are mid-transition.
      await expect(page.locator('main [data-aos]').first()).toHaveClass(/aos-animate/);
      await page.waitForTimeout(700);

      const results = await new AxeBuilder({ page })
        .withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa'])
        .analyze();
      expect(
        results.violations.map(
          (v) => `${v.id}: ${v.nodes.map((n) => n.target.join(' ')).join(', ')}`,
        ),
      ).toEqual([]);
    });
  }

  test('given the page, when the user presses Tab, then the skip link shows first and moves the focus to the main region', async ({
    page,
    server,
  }) => {
    await observe(page);
    await installFakeDesktop(page);
    await routeBackend(page, new MockApi());
    await page.goto(`${server.origin}/`);
    await expect(page.getByText('The local engine is ready.')).toBeVisible();

    await page.keyboard.press('Tab');
    const skip = page.getByRole('link', { name: 'Skip to main content' });
    await expect(skip).toBeFocused();
    await expect(skip).toBeVisible();
    await page.keyboard.press('Enter');
    await expect(page.locator('#main')).toBeFocused();
    expect(new URL(page.url()).hash).toBe(''); // the skip link did not navigate
  });

  test('given the language picker, when the user changes it with the keyboard, then the page switches language', async ({
    page,
    server,
  }) => {
    await observe(page);
    await installFakeDesktop(page);
    await routeBackend(page, new MockApi());
    await page.goto(`${server.origin}/`);
    await expect(page.getByText('The local engine is ready.')).toBeVisible();

    await page.getByLabel('Language').focus();
    await page.keyboard.press('ArrowDown');
    await expect(page.locator('html')).toHaveAttribute('lang', 'pt-BR');
    await expect(
      page.getByRole('status').filter({ hasText: 'Idioma alterado para Português (Brasil).' }),
    ).toHaveCount(1);
  });

  for (const tag of tags) {
    test(`given the start and failure screen of the desktop in ${tag}, when axe checks the restarting and failed states, then there is no violation`, async ({
      page,
      server,
    }) => {
      await openIn(page, server.origin, tag);

      await emitStatus(page, { state: 'restarting', attempt: 2 });
      await expect(page.locator('app-backend-status [role="status"]')).toBeVisible();
      expect(await violationsOf(page)).toEqual([]);

      await emitStatus(page, FAILED);
      await expect(page.locator('app-backend-status [role="alert"]')).toBeVisible();
      await expect(page.locator('app-backend-status button')).toBeVisible();
      expect(await violationsOf(page)).toEqual([]);
    });

    test(`given a failed language change in ${tag}, when axe checks the picker alert, then there is no violation`, async ({
      page,
      server,
    }) => {
      const api = new MockApi();
      api.settings.language = tag;
      await observe(page);
      await installFakeDesktop(page);
      await routeBackend(page, api);
      await page.goto(`${server.origin}/`);
      await expect(page.locator('html')).toHaveAttribute('lang', tag);
      await expect(
        page.locator('section[aria-labelledby="health-title"] i.fa-circle-check'),
      ).toBeVisible();

      const other = tags.find((candidate) => candidate !== tag) ?? tag;
      api.forceNext('updateSettings', '500', 'internal');
      await page.locator('#app-language').selectOption(other);
      await expect(page.locator('app-language-picker [role="alert"]')).toBeVisible();
      await expect(page.locator('html')).toHaveAttribute('lang', tag); // reverted
      expect(await violationsOf(page)).toEqual([]);
    });

    test(`given the minimum window size of docs/desktop.md (960 x 600), when the page and the failure screen show in ${tag}, then nothing overflows horizontally`, async ({
      page,
      server,
    }) => {
      await page.setViewportSize({ width: 960, height: 600 });
      await openIn(page, server.origin, tag);
      await emitStatus(page, FAILED);
      await expect(page.locator('app-backend-status [role="alert"]')).toBeVisible();

      const overflow = await page.evaluate(() => {
        const width = document.documentElement.clientWidth;
        return {
          page: document.documentElement.scrollWidth - width,
          elements: Array.from(document.body.querySelectorAll('*'))
            .filter((element) => element.getBoundingClientRect().right > width + 0.5)
            .map((element) => element.tagName.toLowerCase()),
        };
      });
      expect(overflow).toEqual({ page: 0, elements: [] });
    });
  }
});
