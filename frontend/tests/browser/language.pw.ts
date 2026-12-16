// Runtime language switch in the production build, with the preload API faked (docs/i18n.md).
// Iterates over the manifest, so a language added later is covered without a code change.
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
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
  locales: { tag: string; name: string }[];
}
const manifest = JSON.parse(
  readFileSync(join(BUILD_ROOT, 'locales/index.json'), 'utf8'),
) as Manifest;
const catalog = (
  tag: string,
): {
  app: { title: string };
  page_title: { projects: string };
  projects: { title: string };
} => JSON.parse(readFileSync(join(BUILD_ROOT, `locales/${tag}.json`), 'utf8')) as never;

test.describe('runtime language switch', () => {
  for (const { tag, name } of manifest.locales) {
    test(`given the English page, when the user picks ${tag}, then lang, title and text change without a reload and the desktop is told`, async ({
      page,
      server,
    }) => {
      const observed = await observe(page);
      const api = new MockApi();
      await installFakeDesktop(page);
      await routeBackend(page, api);
      await page.goto(`${server.origin}/`);
      await expect(page.getByText('The local engine is ready.')).toBeVisible();
      await page.evaluate(
        () => ((window as unknown as { __marker: string }).__marker = 'same document'),
      );

      await page.getByLabel('Language').selectOption(tag);

      await expect(page.locator('html')).toHaveAttribute('lang', tag);
      await expect(page).toHaveTitle(`${catalog(tag).page_title.projects} - ShipCheck`);
      await expect(page.getByRole('heading', { level: 1 })).toHaveText(catalog(tag).projects.title);
      expect(await page.evaluate(() => (window as unknown as { __marker: string }).__marker)).toBe(
        'same document',
      );
      expect(observed.setLanguageCalls.at(-1)).toBe(tag);
      expect(observed.setLanguageCalls[0]).toBe('en'); // first render
      if (tag !== 'en') {
        const patch = api.requests.find((request) => request.method === 'PATCH');
        expect(JSON.parse(patch?.body ?? '{}')).toEqual({ language: tag });
        expect(patch?.headers['content-type']).toContain('application/merge-patch+json');
      }
      // The autonym of the picked language is shown as written, in its own language.
      await expect(page.getByRole('option', { name })).toHaveAttribute('lang', tag);
      expect(observed.violations).toEqual([]);
    });
  }

  test('given the language menu of the desktop, when the shell asks for pt-BR, then the same pick flow runs', async ({
    page,
    server,
  }) => {
    const observed = await observe(page);
    const api = new MockApi();
    await installFakeDesktop(page);
    await routeBackend(page, api);
    await page.goto(`${server.origin}/`);
    await expect(page.getByText('The local engine is ready.')).toBeVisible();

    await page.evaluate(() =>
      (window as unknown as { __requestLanguage(tag: string): void }).__requestLanguage('pt-BR'),
    );

    await expect(page.locator('html')).toHaveAttribute('lang', 'pt-BR');
    await expect(page.getByText('O mecanismo local está pronto.')).toBeVisible();
    expect(api.requests.some((request) => request.method === 'PATCH')).toBe(true);
    expect(observed.setLanguageCalls).toContain('pt-BR');
  });

  test('given the backend holds pt-BR, when the page starts in English, then GET /settings wins over the hint', async ({
    page,
    server,
  }) => {
    const observed = await observe(page);
    const api = new MockApi();
    api.settings.language = 'pt-BR';
    await installFakeDesktop(page);
    await routeBackend(page, api);
    await page.goto(`${server.origin}/`);

    await expect(page.locator('html')).toHaveAttribute('lang', 'pt-BR');
    await expect(page.getByText('O mecanismo local está pronto.')).toBeVisible();
    expect(observed.setLanguageCalls).toEqual(['en', 'pt-BR']);
    expect(api.requests.some((request) => request.method === 'PATCH')).toBe(false); // applying GET never sends a PATCH
  });

  test('given a failing PATCH, when the user picks pt-BR, then the language reverts and the failure is shown in the restored language', async ({
    page,
    server,
  }) => {
    const observed = await observe(page);
    const api = new MockApi();
    await installFakeDesktop(page);
    await routeBackend(page, api);
    await page.goto(`${server.origin}/`);
    await expect(page.getByText('The local engine is ready.')).toBeVisible();
    api.forceNext('updateSettings', '500', 'internal');

    await page.getByLabel('Language').selectOption('pt-BR');

    await expect(page.getByRole('alert')).toContainText(
      'The local engine hit an unexpected error.',
    );
    await expect(page.locator('html')).toHaveAttribute('lang', 'en');
    await expect(page.getByLabel('Language')).toHaveValue('en');
    expect(observed.setLanguageCalls).toEqual(['en', 'pt-BR', 'en']);
  });
});
