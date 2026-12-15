// docs/desktop.md section 4 (the preload API) and section 3's status vocabulary, through the real
// preload, contextBridge and IPC, with the scriptable supervisor behind main's seam.
import { expect, test, type Page } from '@playwright/test';
import type { BackendStatus } from '../../src/shared/types';
import { FakeBackend } from '../support/fake-backend';
import { launch, type Running } from '../support/launch';

const statuses = (page: Page) => page.evaluate(() => window.__fixture?.statuses ?? []);

/** The message of a rejection that crossed the context bridge, or `resolved`. */
const outcome = (page: Page, call: 'getBackendConnection' | 'restartBackend') =>
  page.evaluate(
    (name) =>
      (window.shipcheckDesktop as NonNullable<typeof window.shipcheckDesktop>)[name]().then(
        () => 'resolved',
        (error: Error) => error.message,
      ),
    call,
  );

test.describe('with the scriptable supervisor', () => {
  let backend: FakeBackend;
  let running: Running;
  let page: Page;

  test.beforeAll(async () => {
    backend = await FakeBackend.start();
    running = await launch({
      status: { state: 'starting' },
      connection: { baseUrl: backend.baseUrl, token: backend.token },
      origin: backend.origin,
    });
    page = await running.window();
  });

  test.afterAll(async () => {
    await running?.close();
    await backend?.stop();
  });

  test('the page learns the current status once, then every change in order', async () => {
    await expect.poll(() => statuses(page)).toEqual([{ state: 'starting' }]);
    await expect(page.locator('#status')).toHaveAttribute('data-state', 'starting');

    const sequence: BackendStatus[] = [
      { state: 'ready' },
      { state: 'restarting', attempt: 1 },
      { state: 'ready' },
      { state: 'failed', code: 'backend.start_failed', params: { attempts: 3 } },
    ];
    for (const status of sequence) await running.setStatus(status);
    await expect.poll(() => statuses(page)).toEqual([{ state: 'starting' }, ...sequence]);
    await expect(page.locator('#status')).toHaveAttribute('data-state', 'failed');
    await expect(page.locator('#status')).toHaveText('failed backend.start_failed');
  });

  test('getBackendConnection rejects with desktop.not_ready until the state is ready', async () => {
    for (const status of [
      { state: 'starting' },
      { state: 'restarting', attempt: 1 },
      { state: 'failed', code: 'backend.start_failed', params: {} },
      { state: 'stopping' },
    ] as const) {
      await running.setStatus(status);
      expect(await outcome(page, 'getBackendConnection'), status.state).toBe('desktop.not_ready');
    }
    await running.setStatus({ state: 'ready' });
    const connection = await page.evaluate(() => window.shipcheckDesktop?.getBackendConnection());
    expect(connection).toEqual({ baseUrl: backend.baseUrl, token: backend.token });
  });

  test('restartBackend is valid only in the failed state and then reaches the supervisor', async () => {
    await running.setStatus({ state: 'ready' });
    expect(await outcome(page, 'restartBackend')).toBe('desktop.not_applicable');
    expect((await running.supervisorCalls()).restart).toBe(0);

    await running.setStatus({ state: 'failed', code: 'backend.start_failed', params: {} });
    expect(await outcome(page, 'restartBackend')).toBe('resolved');
    expect((await running.supervisorCalls()).restart).toBe(1);
  });

  test('setLanguage accepts a well-formed tag and rejects anything else with desktop.invalid_argument', async () => {
    const results = await page.evaluate(async () => {
      const api = window.shipcheckDesktop as NonNullable<typeof window.shipcheckDesktop>;
      const message = (promise: Promise<void>) =>
        promise.then(
          () => 'resolved',
          (error: Error) => error.message,
        );
      return {
        valid: await message(api.setLanguage('pt-BR')),
        empty: await message(api.setLanguage('')),
        malformed: await message(api.setLanguage('not a tag')),
        underscore: await message(api.setLanguage('en_US')),
        tooLong: await message(api.setLanguage('a'.repeat(36))),
        notAString: await message(api.setLanguage(42 as unknown as string)),
      };
    });
    expect(results).toEqual({
      valid: 'resolved',
      empty: 'desktop.invalid_argument',
      malformed: 'desktop.invalid_argument',
      underscore: 'desktop.invalid_argument',
      tooLong: 'desktop.invalid_argument',
      notAString: 'desktop.invalid_argument',
    });
  });

  test('a listener that is not a function is refused synchronously', async () => {
    const messages = await page.evaluate(() => {
      const api = window.shipcheckDesktop as unknown as Record<string, (listener: unknown) => unknown>;
      const attempt = (name: string) => {
        try {
          api[name]?.('not a function');
          return 'accepted';
        } catch (error) {
          return (error as Error).message;
        }
      };
      return [attempt('onBackendStatus'), attempt('onLanguageRequested')];
    });
    expect(messages).toEqual(['desktop.invalid_argument', 'desktop.invalid_argument']);
  });

  test('after a reload the page is told the current status again', async () => {
    await running.setStatus({ state: 'ready' });
    await page.reload();
    await expect.poll(() => statuses(page)).toEqual([{ state: 'ready' }]);
    await expect(page.locator('#status')).toHaveAttribute('data-state', 'ready');
  });

  test('an unsubscribed listener hears nothing more', async () => {
    await page.evaluate(() => {
      const api = window.shipcheckDesktop as NonNullable<typeof window.shipcheckDesktop>;
      const seen: string[] = [];
      (window as unknown as { __late: string[] }).__late = seen;
      const stop = api.onBackendStatus((status) => seen.push(status.state));
      (window as unknown as { __stop: () => void }).__stop = stop;
    });
    await running.setStatus({ state: 'restarting', attempt: 1 });
    await expect
      .poll(() => page.evaluate(() => (window as unknown as { __late: string[] }).__late.at(-1)))
      .toBe('restarting');
    await page.evaluate(() => (window as unknown as { __stop: () => void }).__stop());
    await running.setStatus({ state: 'ready' });
    await expect.poll(() => statuses(page).then((all) => all.at(-1)?.state)).toBe('ready'); // the fixture still hears it
    expect(await page.evaluate(() => (window as unknown as { __late: string[] }).__late.at(-1))).toBe('restarting');
  });
});

test.describe('with the production stub (no backend mode configured)', () => {
  let running: Running;
  let page: Page;

  test.beforeAll(async () => {
    running = await launch({ supervisor: 'stub' });
    page = await running.window();
  });

  test.afterAll(async () => {
    await running?.close();
  });

  test('the status is failed backend.not_found, there is no connection, and a restart fails the same way', async () => {
    const failed = { state: 'failed', code: 'backend.not_found', params: {} };
    await expect(page.locator('#status')).toHaveAttribute('data-state', 'failed');
    await expect(page.locator('#status')).toHaveText('failed backend.not_found');
    expect(await statuses(page)).toEqual([failed]);
    expect(await outcome(page, 'getBackendConnection')).toBe('desktop.not_ready');
    expect(await outcome(page, 'restartBackend')).toBe('resolved');
    // The restart announces itself (`starting`) before it fails again: the page hears all three,
    // because the preload drops only a status equal to the previous one.
    await expect.poll(async () => (await statuses(page)).map((s) => s.state)).toEqual(['failed', 'starting', 'failed']);
    await expect(page.locator('#status')).toHaveText('failed backend.not_found');
  });
});
