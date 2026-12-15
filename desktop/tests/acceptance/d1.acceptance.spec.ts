// D1 acceptance (AGENTS.md task D1): "Electron shell loading the Angular build, docs/desktop.md,
// menus from the i18n locale files, headless tests (xvfb) in Docker". One scenario, end to end, on
// the real Electron app under Xvfb, in the words of the task. The details are in tests/functional.
import { expect, test } from '@playwright/test';
import * as fs from 'node:fs';
import * as path from 'node:path';
import { API_MEMBERS } from '../../src/shared/ipc';
import { contractCsp, normalizeNonce } from '../support/contract';
import { FakeBackend } from '../support/fake-backend';
import { exitWithin, FIXTURE_RENDERER, launch } from '../support/launch';

const menuLabels = (menu: Array<{ label: string }>) => menu.map((item) => item.label.replace(/&/g, ''));

test('D1: the shell loads the packaged build under app://shipcheck, hardened, with menus from the locale files, and shuts down cleanly', async () => {
  // Given a packaged-mode shell with the frontend build in <app>/renderer and a fake backend
  const backend = await FakeBackend.start();
  const running = await launch({
    status: { state: 'starting' },
    connection: { baseUrl: backend.baseUrl, token: backend.token },
    origin: backend.origin,
  });

  try {
    // When it starts
    const page = await running.window();
    await page.waitForFunction(() => window.__fixture !== undefined);

    await test.step('Then the build is served from the stable origin app://shipcheck', async () => {
      expect(page.url()).toBe('app://shipcheck/index.html');
      expect(await page.evaluate(() => location.origin)).toBe('app://shipcheck');
    });

    await test.step('And the window and the renderer are hardened (CP16)', async () => {
      const preferences = await running.app.evaluate(({ webContents }) =>
        (webContents.getAllWebContents()[0] as unknown as { getLastWebPreferences(): Record<string, unknown> }).getLastWebPreferences(),
      );
      expect(preferences).toMatchObject({
        contextIsolation: true,
        nodeIntegration: false,
        sandbox: true,
        webSecurity: true,
      });
      const onPartition = await running.app.evaluate(
        ({ session, webContents }) => webContents.getAllWebContents()[0]!.session === session.fromPartition('persist:shipcheck'),
      );
      expect(onPartition).toBe(true);
      const globals = await page.evaluate(() => ({
        require: typeof (globalThis as Record<string, unknown>)['require'],
        process: typeof (globalThis as Record<string, unknown>)['process'],
        Buffer: typeof (globalThis as Record<string, unknown>)['Buffer'],
        keys: Object.keys(window.shipcheckDesktop ?? {}).sort(),
      }));
      expect(globals).toEqual({ require: 'undefined', process: 'undefined', Buffer: 'undefined', keys: [...API_MEMBERS] });
    });

    await test.step('And the strict CSP is served exactly, with zero violations', async () => {
      const served = await page.evaluate(async () => ({
        csp: (await fetch('/index.html')).headers.get('content-security-policy'),
        violations: window.__violations,
      }));
      expect(normalizeNonce(served.csp as string).csp).toBe(contractCsp(backend.origin));
      expect(served.violations).toEqual([]);
    });

    await test.step('And navigation, new windows and remote requests are blocked', async () => {
      await page.evaluate(() => {
        location.href = 'https://example.org/';
      });
      await expect.poll(() => running.log()).toContain('navigation blocked');
      expect(page.url()).toBe('app://shipcheck/index.html');
      expect(await page.evaluate(() => window.open('https://example.org/') === null)).toBe(true);
      const load = await running.app.evaluate((_electron, target) => __shipcheck.tryLoad(target), 'https://example.org/');
      expect(load.error).toContain('ERR_BLOCKED_BY_CLIENT');
      // The probe window of tryLoad is destroyed right after the load; Playwright drops its page a
      // moment later, so wait for the list to settle. A window opened by the shell would stay.
      await expect.poll(() => running.app.windows().length).toBe(1);
    });

    await test.step('And the page learns the backend status and the connection through the preload API', async () => {
      await expect.poll(() => page.evaluate(() => window.__fixture?.statuses.at(-1)?.state)).toBe('starting');
      expect(await page.evaluate(() => window.shipcheckDesktop?.getBackendConnection().catch((e: Error) => e.message))).toBe(
        'desktop.not_ready',
      );
      await running.setStatus({ state: 'ready' });
      // page.evaluate rather than a locator: a navigation that main cancelled (the step above) leaves
      // Playwright's frame believing one is still pending, and locators wait for it ("waiting for
      // navigation to finish"). The page itself is fine.
      await expect.poll(() => page.evaluate(() => document.getElementById('status')?.dataset['state'])).toBe('ready');
      const response = await page.evaluate(async () => {
        const connection = await window.shipcheckDesktop?.getBackendConnection();
        const answer = await fetch(`${connection?.baseUrl}/health`, {
          headers: { Authorization: `Bearer ${connection?.token}` },
        });
        return { status: answer.status, body: (await answer.json()) as unknown };
      });
      expect(response).toEqual({ status: 200, body: { status: 'UP' } });
    });

    await test.step('And the menu comes from the locale files and follows the language', async () => {
      const readTop = () =>
        running.app.evaluate(({ Menu }) => (Menu.getApplicationMenu()?.items ?? []).map((item) => ({ label: item.label })));
      expect(menuLabels(await readTop())).toEqual(['File', 'Edit', 'View', 'Help']);

      await page.evaluate(() => window.shipcheckDesktop?.setLanguage('pt-BR'));
      const portuguese = JSON.parse(
        fs.readFileSync(path.join(FIXTURE_RENDERER, 'locales', 'pt-BR.json'), 'utf8'),
      ) as { menu: Record<string, { title: string }> };
      await expect
        .poll(async () => menuLabels(await readTop()))
        .toEqual(['file', 'edit', 'view', 'help'].map((key) => (portuguese.menu[key]?.title ?? '').replace(/&/g, '')));
      await page.evaluate(() => window.shipcheckDesktop?.setLanguage('en'));
    });

    await test.step('When the window is closed, then the stop ladder runs once and the app exits 0', async () => {
      await page.close();
      expect(await exitWithin(running.exited, 30_000)).toBe(0);
      const log = running.log();
      expect(log).toContain(' INFO main start ');
      expect(log.split('shutting down reason=window-all-closed').length - 1).toBe(1);
      expect(log).not.toContain(backend.token);
    });
  } finally {
    await running.close();
    await backend.stop();
  }
});
