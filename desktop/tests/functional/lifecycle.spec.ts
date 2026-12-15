// docs/desktop.md sections 6 and 8.4 as far as D1 owns them: the single-instance lock, the shutdown
// triggers that run the stop ladder through the supervisor seam, fatal errors that exit 1, the
// renderer crash policy, and the production entry with its stub supervisor. The real backend
// ladder, orphans and logs of the backend are D2's.
import { expect, test } from '@playwright/test';
import * as fs from 'node:fs';
import * as path from 'node:path';
import { BRAND_BACKGROUND, RENDERER_CRASH_LIMIT, WINDOW_DEFAULT, WINDOW_MIN } from '../../src/main/constants';
import {
  exitWithin,
  launch,
  launchProduction,
  readLog,
  readRecords,
  spawnHarness,
  type Running,
} from '../support/launch';

const bootstrap = (tag: string) =>
  (JSON.parse(fs.readFileSync(path.join(process.cwd(), 'locales', `${tag}.json`), 'utf8')) as {
    dialog: { fatal: Record<string, string> };
  }).dialog.fatal;

const count = (text: string, part: string) => text.split(part).length - 1;

let running: Running | undefined;
test.afterEach(async () => {
  await running?.close();
  running = undefined;
});

test.describe('the window', () => {
  test('is shown once the page is ready, with the contract size, minimum size and brand background', async () => {
    const instance = await launch({ status: { state: 'ready' } });
    running = instance;
    await instance.window();
    const read = () =>
      instance.app.evaluate(({ BrowserWindow }) => {
        const window = BrowserWindow.getAllWindows()[0]!;
        return {
          visible: window.isVisible(),
          size: window.getSize(),
          minimum: window.getMinimumSize(),
          background: window.getBackgroundColor(),
        };
      });
    await expect.poll(async () => (await read()).visible).toBe(true);
    const facts = await read();
    expect(facts.size).toEqual([WINDOW_DEFAULT.width, WINDOW_DEFAULT.height]);
    expect(facts.minimum).toEqual([WINDOW_MIN.width, WINDOW_MIN.height]);
    expect(facts.background.toLowerCase()).toBe(BRAND_BACKGROUND);
  });
});

test.describe('shutdown triggers (section 6.2)', () => {
  test('closing the window runs the stop ladder once and exits 0', async () => {
    running = await launch({ status: { state: 'ready' } });
    const page = await running.window();
    await page.close();
    expect(await exitWithin(running.exited, 30_000)).toBe(0);
    expect(count(running.log(), 'shutting down reason=window-all-closed')).toBe(1);
  });

  // On Linux Chromium turns SIGTERM and SIGINT into a graceful quit of its own, which reaches the
  // ladder through `before-quit` (reason `quit`) before the Node signal handler of main is called.
  // Either reason is the same ladder; what matters is that it runs once and the exit code is 0.
  for (const signal of ['SIGTERM', 'SIGINT'] as const) {
    test(`${signal} runs the stop ladder once and exits 0`, async () => {
      running = await launch({ status: { state: 'ready' } });
      await running.window();
      running.app.process().kill(signal);
      expect(await exitWithin(running.exited, 30_000)).toBe(0);
      expect(count(running.log(), ' INFO main shutting down ')).toBe(1);
      expect(running.log()).toMatch(new RegExp(`shutting down reason=(quit|signal:${signal}) exitCode=0`));
      test.info().annotations.push({
        type: 'assumption',
        description: `${signal} on Linux: ${/reason=(\S+)/.exec(running.log().split('\n').find((line) => line.includes('shutting down')) ?? '')?.[1]}`,
      });
    });
  }

  test('a quit request from the application is held until the supervisor has stopped', async () => {
    running = await launch({ status: { state: 'ready' } });
    await running.window();
    await running.app.evaluate(({ app }) => {
      app.quit();
    }).catch(() => undefined);
    expect(await exitWithin(running.exited, 30_000)).toBe(0);
    expect(count(running.log(), 'shutting down reason=quit')).toBe(1);
  });
});

test.describe('single instance (section 6.2, CP18 desktop half is D2)', () => {
  test('a second launch on the same user data exits 0 at once and starts nothing', async () => {
    running = await launch({ status: { state: 'ready' } });
    await running.window();
    const second = spawnHarness({ shareWith: running.ws });
    try {
      expect(await exitWithin(second.exited, 30_000)).toBe(0);
    } finally {
      second.cleanup();
    }
    const alive = await running.app.evaluate(({ BrowserWindow }) => BrowserWindow.getAllWindows().length);
    expect(alive).toBe(1);
    expect(count(running.log(), ' INFO main start ')).toBe(1); // the second instance never even opened the log
    expect((await running.supervisorCalls()).start).toBe(1);
  });
});

test.describe('fatal errors (section 8.4)', () => {
  test('a missing frontend build shows the bootstrap dialog in English and exits 1 without a window', async () => {
    const spawned = spawnHarness({ renderer: 'none' });
    try {
      expect(await exitWithin(spawned.exited, 45_000)).toBe(1);
      const boxes = readRecords(spawned.ws).filter((record) => record.kind === 'messageBox');
      expect(boxes).toHaveLength(1);
      expect(boxes[0]?.payload).toEqual({
        type: 'error',
        title: bootstrap('en')['title'],
        message: bootstrap('en')['renderer_missing'],
        buttons: [bootstrap('en')['close']],
        noLink: true,
      });
      const log = readLog(spawned.ws);
      expect(log).toContain('the frontend build is unusable');
      expect(log).toContain('shutting down reason=fatal:renderer_missing exitCode=1');
      expect(log).not.toContain('INFO supervisor');
    } finally {
      spawned.cleanup();
    }
  });

  test('a frontend build whose locale manifest is damaged is the same fatal error', async () => {
    const spawned = spawnHarness({
      prepare: (appPath) => fs.writeFileSync(path.join(appPath, 'renderer', 'locales', 'index.json'), '{ not json'),
    });
    try {
      expect(await exitWithin(spawned.exited, 45_000)).toBe(1);
      const boxes = readRecords(spawned.ws).filter((record) => record.kind === 'messageBox');
      expect(boxes.map((box) => (box.payload as { message: string }).message)).toEqual([
        bootstrap('en')['renderer_missing'],
      ]);
    } finally {
      spawned.cleanup();
    }
  });

  test(`the renderer is reloaded after a crash and the ${RENDERER_CRASH_LIMIT}rd crash in a minute is fatal`, async () => {
    const instance = await launch({ status: { state: 'ready' } });
    running = instance;
    await instance.window();
    const crash = () =>
      instance.app.evaluate(({ webContents }) => {
        webContents.getAllWebContents()[0]?.forcefullyCrashRenderer();
      });
    const alive = () =>
      instance.app.evaluate(({ webContents }) => {
        const contents = webContents.getAllWebContents()[0];
        return contents !== undefined && !contents.isCrashed() && !contents.isLoading();
      });

    for (let n = 1; n < RENDERER_CRASH_LIMIT; n += 1) {
      await crash();
      await expect.poll(() => count(instance.log(), 'renderer process gone')).toBe(n);
      await expect.poll(alive).toBe(true);
    }
    await crash().catch(() => undefined); // the process may exit before it answers
    expect(await exitWithin(instance.exited, 30_000)).toBe(1);
    const boxes = instance.records().filter((record) => record.kind === 'messageBox');
    expect(boxes.map((box) => (box.payload as { message: string }).message)).toEqual([
      bootstrap('en')['renderer_crashed'],
    ]);
    expect(count(instance.log(), 'renderer process gone')).toBe(RENDERER_CRASH_LIMIT);
  });
});

test.describe('the production entry (dist/main.js, no harness)', () => {
  test('starts with the stub supervisor: failed backend.not_found, version and mode in the log', async () => {
    running = await launchProduction();
    const page = await running.window();
    await expect(page.locator('#status')).toHaveAttribute('data-state', 'failed');
    await expect(page.locator('#status')).toHaveText('failed backend.not_found');
    expect(await page.evaluate(() => location.origin)).toBe('app://shipcheck');

    const version = (JSON.parse(fs.readFileSync(path.join(process.cwd(), 'build-info.json'), 'utf8')) as { version: string }).version;
    const start = running.log().split('\n').find((line) => line.includes(' INFO main start ')) as string;
    expect(start).toContain(`version=${version}`);
    expect(start).toContain('mode=none');
    expect(start).toContain('platform=linux');

    await page.close();
    expect(await exitWithin(running.exited, 30_000)).toBe(0);
  });
});
