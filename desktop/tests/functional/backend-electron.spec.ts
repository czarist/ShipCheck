// CP15, CP18, CP19, CP20 and CP21 of docs/desktop.md 10.1 on the real Electron app under Xvfb,
// with the production supervisor starting the fake backend (tests/fixtures/fake-backend/backend.cjs)
// as a real child process. The supervisor-level checks (CP4, CP5, CP9, CP10, CP13, CP17) are in
// backend-lifecycle.spec.ts. Nothing here starts the real backend or PostgreSQL.
import { expect, test, type Page } from '@playwright/test';
import { randomUUID } from 'node:crypto';
import * as fs from 'node:fs';
import * as path from 'node:path';
import { LOG_MAX_BYTES } from '../../src/main/constants';
import {
  exitWithin,
  FIXTURE_RENDERER,
  launch,
  sleep,
  spawnHarness,
  type AppOptions,
  type Running,
} from '../support/launch';
import { FakeWorkspace, filesContaining, listFiles, waitFor, type FakeBehavior } from '../support/process-fixtures';

const apps: Running[] = [];
const fakes: FakeWorkspace[] = [];

/** The environment that makes the production entry run the fake as `spawn-dev` from an unpackaged app. */
function devOptions(ws: FakeWorkspace, extra: AppOptions = {}): AppOptions {
  return {
    supervisor: 'real',
    packaged: false,
    renderer: 'none',
    env: {
      ...ws.devEnv(),
      SHIPCHECK_DESKTOP_RENDERER_DIR: FIXTURE_RENDERER,
      SHIPCHECK_DESKTOP_LOG_LEVEL: 'debug',
    },
    ...extra,
  };
}

function fake(behavior: FakeBehavior = {}): FakeWorkspace {
  const ws = FakeWorkspace.create(behavior);
  fakes.push(ws);
  return ws;
}

async function start(ws: FakeWorkspace, extra: AppOptions = {}): Promise<Running> {
  const running = await launch(devOptions(ws, extra));
  apps.push(running);
  return running;
}

async function ready(running: Running): Promise<Page> {
  const page = await running.window();
  await page.waitForFunction(() => window.__fixture?.statuses.at(-1)?.state === 'ready', undefined, { timeout: 30_000 });
  return page;
}

const gone = (ws: FakeWorkspace, timeoutMs = 20_000): Promise<unknown> =>
  waitFor(() => ws.processes().length === 0, 'the backend processes to be gone', timeoutMs);

/** Only the backend processes (not the PostgreSQL stand-in) of this workspace. */
const backends = (ws: FakeWorkspace) => ws.processes().filter((row) => !row.args.includes('--role=postgres'));

/** Clicks the application-menu item with this role (File > Quit is the `quit` role). */
const clickRole = (running: Running, role: string) =>
  running.app.evaluate(({ Menu }, wanted) => {
    const find = (items: Electron.MenuItem[]): Electron.MenuItem | undefined => {
      for (const item of items) {
        if (item.role === wanted) return item;
        const inner = item.submenu ? find(item.submenu.items) : undefined;
        if (inner) return inner;
      }
      return undefined;
    };
    find(Menu.getApplicationMenu()?.items ?? [])?.click();
  }, role);

test.afterEach(async () => {
  while (apps.length > 0) await (apps.pop() as Running).close();
  while (fakes.length > 0) fakes.pop()?.dispose();
});

test.describe('CP18: a second launch never starts a second backend', () => {
  test('two real launches on the same user data: the second exits 0, exactly one backend runs', async () => {
    const ws = fake({ postgres: true });
    const first = await start(ws);
    await ready(first);
    expect(backends(ws)).toHaveLength(1);

    const second = spawnHarness(devOptions(ws, { shareWith: first.ws }));
    try {
      expect(await exitWithin(second.exited, 30_000)).toBe(0);
    } finally {
      second.cleanup();
    }
    expect(ws.spawns()).toBe(1);
    expect(backends(ws)).toHaveLength(1);
    expect(ws.processes()).toHaveLength(2); // the backend and its PostgreSQL stand-in
    expect(await first.window().then((page) => page.evaluate(() => window.__fixture?.statuses.at(-1)?.state))).toBe('ready');
  });
});

test.describe('CP19: no backend and no PostgreSQL is left after the app is gone', () => {
  const quits: [string, (running: Running) => Promise<unknown>][] = [
    ['app.quit()', (running) => running.app.evaluate(({ app }) => app.quit()).catch(() => undefined)],
    ['closing the window', async (running) => (await running.window()).close()],
    ['File > Quit', (running) => clickRole(running, 'quit').catch(() => undefined)],
    ['SIGTERM', async (running) => void running.app.process().kill('SIGTERM')],
    ['SIGINT', async (running) => void running.app.process().kill('SIGINT')],
  ];
  for (const [name, quit] of quits) {
    test(`${name}: Electron exits 0 after the ladder, and nothing of the backend remains`, async () => {
      const ws = fake({ postgres: true });
      const running = await start(ws);
      await ready(running);
      expect(ws.processes()).toHaveLength(2);

      await quit(running);
      expect(await exitWithin(running.exited, 30_000)).toBe(0);
      await gone(ws);
      expect(ws.events().some((line) => line.startsWith('shutdown'))).toBe(true);
      expect(running.log()).toContain('shutting down');
    });
  }

  test('a backend that ignores stdin and SIGTERM does not stop the quit: the ladder kills it, Electron exits 0', async () => {
    test.setTimeout(60_000);
    const ws = fake({ postgres: true, postgresIgnoresTerm: true, ignoreStdinEof: true, ignoreSigterm: true });
    const running = await start(ws, {
      // Shortened only for this run: the contract numbers themselves are asserted in backend-lifecycle.spec.ts.
      timings: { graceMs: 800, killWaitMs: 3000 },
    });
    await ready(running);
    await running.app.evaluate(({ app }) => app.quit()).catch(() => undefined);
    expect(await exitWithin(running.exited, 30_000)).toBe(0);
    await gone(ws);
  });

  test('a second trigger during the ladder (SIGINT, app.quit(), the window closing) is ignored: the kill step still runs and nothing is left (section 6.1)', async () => {
    test.setTimeout(60_000);
    // A backend that ignores stdin and SIGTERM keeps the ladder in its grace period for a while.
    const ws = fake({ postgres: true, postgresIgnoresTerm: true, ignoreStdinEof: true, ignoreSigterm: true });
    const running = await start(ws, { timings: { graceMs: 4000, killWaitMs: 3000 } });
    await ready(running);

    process.kill(running.pid, 'SIGTERM');
    await waitFor(() => ws.events().includes('sigterm ignored spawn=1'), 'the ladder to reach the backend');
    // The second triggers, all while the backend is still alive and the grace period has not passed.
    // (Not a second SIGTERM: on Linux Chromium restores the default action after the first one, so the
    // operating system ends Electron at once; what then stops a backend is the stdin lifeline.)
    process.kill(running.pid, 'SIGINT');
    await running.app.evaluate(({ app }) => app.quit()).catch(() => undefined);
    await running.app
      .evaluate(({ BrowserWindow }) => BrowserWindow.getAllWindows().forEach((window) => window.close()))
      .catch(() => undefined);
    await sleep(1500);
    expect(() => process.kill(running.pid, 0)).not.toThrow(); // Electron has not quit from under the ladder
    expect(ws.processes().length).toBeGreaterThan(0);

    expect(await exitWithin(running.exited, 30_000)).toBe(0);
    await gone(ws); // the ladder went on to the kill step and took the whole group
    expect(running.log().split('\n').filter((line) => line.includes(' INFO main shutting down '))).toHaveLength(1);
  });

  test('SIGKILL of the Electron process: the stdin lifeline stops the backend and its PostgreSQL', async () => {
    const ws = fake({ postgres: true });
    const running = await start(ws);
    await ready(running);
    expect(ws.processes()).toHaveLength(2);

    running.app.process().kill('SIGKILL');
    expect(await running.exited).toBeNull(); // killed by the signal, no orderly exit
    await gone(ws, 25_000);
    expect(ws.events()).toContain('shutdown stdin-eof spawn=1');
  });
});

test.describe('CP20: logs', () => {
  test('desktop.log and backend.log are under <userData>/logs, one line per event, without the token', async () => {
    const ws = fake({ printToken: true });
    const running = await start(ws);
    await ready(running);
    const token = ws.tokenOf(1);
    const desktopLog = path.join(running.ws.userData, 'logs', 'desktop.log');
    const backendLog = path.join(running.ws.userData, 'logs', 'backend.log');
    await waitFor(() => fs.existsSync(backendLog) && fs.readFileSync(backendLog, 'utf8').includes('listening on'), 'backend.log');

    const desktop = fs.readFileSync(desktopLog, 'utf8').trimEnd().split('\n');
    expect(desktop.every((line) => /^\d{4}-\d\d-\d\dT[\d:.]+Z (ERROR|WARN|INFO|DEBUG) \S+ /.test(line))).toBe(true);
    expect(desktop.some((line) => line.includes(' INFO main start ') && line.includes('mode=spawn-dev'))).toBe(true);

    const backend = fs.readFileSync(backendLog, 'utf8').trimEnd().split('\n');
    expect(backend.every((line) => /^\d{4}-\d\d-\d\dT[\d:.]+Z (stdout|stderr) \S/.test(line))).toBe(true);
    expect(backend.some((line) => line.endsWith(`listening on 127.0.0.1:${ws.info(1)?.address?.port}`))).toBe(true);
    expect(backend.some((line) => line.includes('[redacted]'))).toBe(true);
    expect(backend.some((line) => line.includes('héllo ünïcode ✓'))).toBe(true);

    await running.app.evaluate(({ app }) => app.quit()).catch(() => undefined);
    await exitWithin(running.exited, 30_000);
    expect(filesContaining(running.ws.userData, [token, token.slice(0, 20), token.slice(20)])).toEqual([]);
  });

  test('backend.log rotates at the size limit and keeps the older file as backend.log.1', async () => {
    const ws = fake({ floodBytes: 6 * 1024 * 1024 });
    const running = await start(ws);
    await ready(running);
    const logs = path.join(running.ws.userData, 'logs');
    await waitFor(
      () => fs.existsSync(path.join(logs, 'backend.log')) && fs.readFileSync(path.join(logs, 'backend.log'), 'utf8').includes('started'),
      'the line printed after the flood',
      30_000,
    );
    expect(fs.existsSync(path.join(logs, 'backend.log.1'))).toBe(true);
    expect(fs.statSync(path.join(logs, 'backend.log')).size).toBeLessThanOrEqual(LOG_MAX_BYTES);
    expect(fs.statSync(path.join(logs, 'backend.log.1')).size).toBeLessThanOrEqual(LOG_MAX_BYTES);
    expect(listFiles(logs).filter((name) => name.startsWith('backend.log'))).toEqual(['backend.log', 'backend.log.1']);
  });
});

test.describe('CP21: the token and the settings never reach the disk', () => {
  const fetchSettings = (page: Page) =>
    page.evaluate(async () => {
      const connection = await window.shipcheckDesktop?.getBackendConnection();
      const answer = await fetch(`${connection?.baseUrl}/settings`, {
        headers: { Authorization: `Bearer ${connection?.token}` },
      });
      return { status: answer.status, body: await answer.text(), cacheControl: answer.headers.get('cache-control') };
    });
  const settingsRequests = (ws: FakeWorkspace) => ws.requests().filter((q) => q.method === 'GET' && q.url === '/api/v1/settings');
  const quit = async (running: Running): Promise<void> => {
    await running.app.evaluate(({ app }) => app.quit()).catch(() => undefined);
    expect(await exitWithin(running.exited, 30_000)).toBe(0);
  };

  test('with Cache-Control: no-store, a recursive scan of <userData> finds neither the token nor a settings body', async () => {
    const marker = `SETTINGS-${randomUUID()}`;
    const ws = fake({ settingsMarker: marker });
    const running = await start(ws);
    const page = await ready(running);
    const first = await fetchSettings(page);
    const second = await fetchSettings(page);
    expect(first).toMatchObject({ status: 200, cacheControl: 'no-store' });
    expect(first.body).toContain(marker);
    expect(second.body).toContain(marker);
    expect(settingsRequests(ws)).toHaveLength(2); // nothing was served from a cache
    await quit(running);

    const token = ws.tokenOf(1);
    expect(listFiles(running.ws.userData).length).toBeGreaterThan(0); // there is a profile to scan
    expect(filesContaining(running.ws.userData, [token, marker])).toEqual([]);
  });

  test('with a fake that omits no-store, the next start has cleared the cache and the scan is clean again', async () => {
    const marker = `SETTINGS-${randomUUID()}`;
    const firstFake = fake({ settingsMarker: marker, cacheable: true });
    const first = await start(firstFake);
    const page = await ready(first);
    await fetchSettings(page);
    await fetchSettings(page);
    // The premise: without no-store Chromium does keep the response (the second GET never left it).
    expect(settingsRequests(firstFake)).toHaveLength(1);
    await quit(first);
    // The premise of the scan below: the cacheable response really is on disk, in the partition's HTTP
    // cache, so that "clean after the next start" proves the cache was cleared and not just empty.
    const premise = filesContaining(first.ws.userData, [marker]).map((file) => path.relative(first.ws.userData, file));
    test.info().annotations.push({ type: 'cache premise', description: JSON.stringify(premise) });
    expect(premise.length).toBeGreaterThan(0);
    expect(premise.every((file) => file.split(path.sep).includes('Cache'))).toBe(true);

    const secondFake = fake({ settingsMarker: marker });
    const second = await start(secondFake, { shareWith: first.ws });
    await ready(second);
    expect(filesContaining(second.ws.userData, [marker, firstFake.tokenOf(1)])).toEqual([]);
    await quit(second);
    expect(filesContaining(second.ws.userData, [marker, firstFake.tokenOf(1), secondFake.tokenOf(1)])).toEqual([]);
  });
});

test.describe('CP15: the packaged layout under <resources>/backend', () => {
  test('the packaged app runs java from there with an allowlisted environment and QUARKUS_PROFILE=desktop', async () => {
    const ws = fake({});
    const resourcesPath = ws.packagedResources();
    const running = await launch({
      supervisor: 'real',
      packaged: true,
      resourcesPath,
      env: {
        PATH: process.env['PATH'] ?? '/usr/bin',
        HOME: process.env['HOME'] ?? '/tmp',
        LC_ALL: 'C.UTF-8',
        LANG: 'C.UTF-8',
        JAVA_TOOL_OPTIONS: '-Xmx1m',
        NODE_OPTIONS: '--max-old-space-size=64',
        SHIPCHECK_ALLOWED_HOSTS: 'evil.example',
        SHIPCHECK_DESKTOP_BACKEND_COMMAND: JSON.stringify(['/bin/false']),
        ELECTRON_RUN_AS_NODE: '1',
      },
    });
    apps.push(running);
    await ready(running);

    const info = ws.info(1);
    expect(info?.env['QUARKUS_PROFILE']).toBe('desktop');
    expect(info?.env['SHIPCHECK_ALLOWED_HOSTS']).toBeNull();
    expect(info?.env['SHIPCHECK_ALLOWED_ORIGINS']).toBe('app://shipcheck');
    expect(info?.envNames).toEqual(expect.arrayContaining(['PATH', 'HOME', 'LANG', 'LC_ALL']));
    for (const name of ['JAVA_TOOL_OPTIONS', 'NODE_OPTIONS', 'ELECTRON_RUN_AS_NODE', 'SHIPCHECK_DESKTOP_BACKEND_COMMAND']) {
      expect(info?.envNames, name).not.toContain(name);
    }
    expect(fs.realpathSync(info?.cwd as string)).toBe(fs.realpathSync(path.join(resourcesPath, 'backend')));
    expect(running.log()).toContain('mode=packaged');
  });
});

test.describe('the restart button (section 4.2) with the real supervisor', () => {
  test('a restart after a failure goes through starting and reaches ready on the next spawn', async () => {
    const ws = fake({ failFirstSpawns: 3, failExitCode: 1 });
    const running = await start(ws);
    const page = await running.window();
    await page.waitForFunction(() => window.__fixture?.statuses.at(-1)?.state === 'failed', undefined, { timeout: 30_000 });
    expect(await page.evaluate(() => window.__fixture?.statuses.at(-1))).toEqual({
      state: 'failed',
      code: 'backend.exited_early',
      params: { exitCode: 1, attempts: 3 },
    });

    await page.evaluate(() => window.shipcheckDesktop?.restartBackend());
    await page.waitForFunction(() => window.__fixture?.statuses.at(-1)?.state === 'ready', undefined, { timeout: 30_000 });
    const states = await page.evaluate(() => window.__fixture?.statuses.map((status) => status.state));
    expect(states?.slice(-3)).toEqual(['failed', 'starting', 'ready']);
    expect(ws.spawns()).toBe(4);
    const connection = await page.evaluate(() => window.shipcheckDesktop?.getBackendConnection());
    expect(connection?.token).toBe(ws.tokenOf(4));
  });
});
