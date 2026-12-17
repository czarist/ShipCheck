// The cross-check of docs/desktop.md 5.6 against the frontend's real production build: it must
// load under exactly the CSP of 5.3 with no violation and no request blocked by the egress
// allowlist, and its locale files must hold what main references (docs/i18n.md, "Keys supplied
// to the desktop").
//
// The build is optional only while frontend/Makefile has no `build` target. Once it has one,
// desktop/Makefile sets SHIPCHECK_REQUIRE_FRONTEND_BUILD=1 and every test below that needs the build
// fails when it is not mounted (`requireFrontendBuild()`, tests/support/frontend-gate.ts), so the
// cross-check can never be skipped silently.
import * as fs from 'node:fs';
import * as path from 'node:path';
import { expect, test } from '@playwright/test';
import { flatten } from '../../src/main/i18n/catalog';
import { REFERENCED_KEYS } from '../../src/main/i18n/keys';
import { Localizer } from '../../src/main/i18n/localizer';
import { parseManifest } from '../../src/main/i18n/tags';
import { createLogger } from '../../src/main/log/logger';
import { contractCsp, normalizeNonce } from '../support/contract';
import { plain, readDoc, section, tableRows } from '../support/docs';
import { FakeBackend } from '../support/fake-backend';
import { FRONTEND_BUILD, hasFrontendBuild, launch, requireFrontendBuild, type Running } from '../support/launch';

const required = process.env['SHIPCHECK_REQUIRE_FRONTEND_BUILD'] === '1';

test.describe('the frontend production build is part of the run once the frontend lane builds one', () => {
  test('is mounted whenever frontend/Makefile has a build target (SHIPCHECK_REQUIRE_FRONTEND_BUILD)', () => {
    test.skip(!required, 'frontend/Makefile has no build target yet, so the build is optional');
    expect(
      hasFrontendBuild(),
      'the frontend production build is required but was not mounted at /frontend-build: run `make -C frontend build`, then `make test-desktop`',
    ).toBe(true);
  });
});

test.describe('the real frontend locale files', () => {
  requireFrontendBuild();

  const read = (...parts: string[]): unknown => JSON.parse(fs.readFileSync(path.join(FRONTEND_BUILD, ...parts), 'utf8'));

  // The normative list of docs/i18n.md: key, arguments, texts. Only keys and arguments are normative.
  const expectedArguments = new Map<string, string[]>();
  for (const cells of tableRows(section(readDoc('i18n.md'), '### Keys supplied to the desktop'))) {
    const key = plain(cells[0] ?? '');
    if (!/^(menu|dialog)\./.test(key)) continue;
    const names = plain(cells[1] ?? '')
      .replace(/\([^)]*\)/g, '')
      .split(',')
      .map((name) => name.trim())
      .filter((name) => name !== '');
    expectedArguments.set(key, names);
  }

  const placeholders = (message: string): string[] =>
    [...message.matchAll(/\{\s*([A-Za-z_]\w*)\s*\}/g)].map((match) => match[1] as string).sort();

  const manifest = (): ReturnType<typeof parseManifest> => parseManifest(read('locales', 'index.json'));

  test('the 27 keys main references are the 27 of the contract list', () => {
    expect(expectedArguments.size).toBe(27);
    expect([...REFERENCED_KEYS].sort()).toEqual([...expectedArguments.keys()].sort());
  });

  test('the labels of the picker buttons hold no "_" or "&" in any locale (a GTK mnemonic, section 8.5)', () => {
    for (const { tag } of manifest().locales) {
      const catalog = flatten(read('locales', `${tag}.json`));
      for (const key of ['dialog.pick_folder.select', 'dialog.pick_file.select']) {
        expect(catalog.get(key) ?? '', `${tag}: ${key}`).not.toMatch(/[_&]/);
      }
    }
  });

  test('every locale of the manifest holds the 27 referenced keys with the expected arguments', () => {
    const locales = manifest().locales.map((entry) => entry.tag);
    expect(locales).toContain('en');
    expect(locales).toContain('pt-BR');
    for (const tag of locales) {
      const catalog = flatten(read('locales', `${tag}.json`));
      for (const [key, names] of expectedArguments) {
        const value = catalog.get(key);
        expect(value, `${tag}: ${key} is missing or empty`).toBeTruthy();
        expect(placeholders(value as string), `${tag}: arguments of ${key}`).toEqual(names);
      }
    }
  });

  test('every locale of the manifest has a bootstrap catalogue file of the same tag in desktop/locales', () => {
    for (const { tag } of manifest().locales) {
      expect(fs.existsSync(path.join(process.cwd(), 'locales', `${tag}.json`)), `${tag} has no bootstrap file`).toBe(true);
    }
  });

  test('no frontend locale file holds a dialog.fatal key: the bootstrap catalogue is the only source (I18N-10)', () => {
    for (const { tag } of manifest().locales) {
      const fatal = [...flatten(read('locales', `${tag}.json`)).keys()].filter((key) => key.startsWith('dialog.fatal'));
      expect(fatal, `${tag} holds dialog.fatal keys`).toEqual([]);
    }
  });

  test("main's own start-up validation accepts the build (index.json, en.json and the 27 keys)", () => {
    const problems: string[] = [];
    const localizer = Localizer.load(FRONTEND_BUILD, createLogger({ sink: { append: (text) => void problems.push(text) } }));
    expect(localizer.locales.map((entry) => entry.tag)).toEqual(manifest().locales.map((entry) => entry.tag));
    expect(problems.filter((line) => /\bWARN\b|\bERROR\b/.test(line))).toEqual([]);
  });
});

test.describe('the real frontend production build, loaded in the app', () => {
  requireFrontendBuild();

  let backend: FakeBackend;
  let running: Running;

  test.beforeAll(async () => {
    backend = await FakeBackend.start();
    running = await launch({
      renderer: 'frontend',
      status: { state: 'ready' },
      connection: { baseUrl: backend.baseUrl, token: backend.token },
      origin: backend.origin,
    });
  });

  test.afterAll(async () => {
    await running?.close();
    await backend?.stop();
  });

  test('loads under the CSP of section 5.3 with zero violations and zero blocked requests', async () => {
    const page = await running.window();
    // Record violations from the very first moment of the next document.
    await running.app.context().addInitScript(() => {
      const found: Array<{ directive: string; blocked: string }> = [];
      (window as unknown as { __cspViolations: typeof found }).__cspViolations = found;
      document.addEventListener('securitypolicyviolation', (event) => {
        found.push({ directive: event.violatedDirective, blocked: event.blockedURI });
      });
    });
    // Let the first load finish before listening: a reload aborts what the old document still has
    // in flight (for example its first call to the backend), and that abort is not a blocked request.
    await page.waitForLoadState('networkidle');
    const failed: string[] = [];
    page.on('requestfailed', (request) => failed.push(`${request.url()} ${request.failure()?.errorText ?? ''}`));
    await page.reload();
    await page.waitForLoadState('networkidle');

    const served = await page.evaluate(async () => {
      const response = await fetch('/index.html');
      return {
        csp: response.headers.get('content-security-policy'),
        violations: (window as unknown as { __cspViolations: unknown[] }).__cspViolations,
        api: typeof window.shipcheckDesktop,
        text: document.body.innerText.trim().length,
      };
    });
    expect(normalizeNonce(served.csp as string).csp).toBe(contractCsp(backend.origin));
    expect(served.violations).toEqual([]);
    expect(served.api).toBe('object');
    expect(served.text).toBeGreaterThan(0);
    expect(failed).toEqual([]);
    expect(running.log()).not.toContain('request blocked by the egress allowlist');
  });
});
