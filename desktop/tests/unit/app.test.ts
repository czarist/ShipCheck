import * as fs from 'node:fs';
import * as os from 'node:os';
import * as path from 'node:path';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { resolveRendererDir, run, signalsFor, type AppHandle, type SupervisorContext } from '../../src/main/app';
import {
  APP_ENTRY_URL,
  PARTITION,
  RENDERER_CRASH_LIMIT,
  SCHEME_PRIVILEGES,
} from '../../src/main/constants';
import { KEYS } from '../../src/main/i18n/keys';
import { buildWebPreferences } from '../../src/main/window';
import { NOT_FOUND_STATUS } from '../../src/main/supervisor';
import { CHANNELS } from '../../src/shared/ipc';
import { FakeFrame, FakeWindow, createFakeElectron, trustedEvent, type FakeElectron } from '../support/fake-electron';
import { FakeSupervisor } from '../support/fake-supervisor';

const FIXTURE_RENDERER = path.resolve(import.meta.dirname, '../fixtures/renderer');
const BOOTSTRAP_LOCALES = path.resolve(import.meta.dirname, '../../locales');
const bootstrap = (tag: string) =>
  (JSON.parse(fs.readFileSync(path.join(BOOTSTRAP_LOCALES, `${tag}.json`), 'utf8')) as {
    dialog: { fatal: Record<string, string> };
  }).dialog.fatal;

class FakeProcess {
  handlers = new Map<string, (...args: any[]) => void>();
  on(event: string, listener: (...args: any[]) => void): this {
    this.handlers.set(event, listener);
    return this;
  }
  fire(event: string, ...args: unknown[]): void {
    const handler = this.handlers.get(event);
    if (handler === undefined) throw new Error(`no handler for ${event}`);
    handler(...args);
  }
}

interface MenuItem {
  id?: string;
  role?: string;
  label?: string;
  checked?: boolean;
  submenu?: MenuItem[];
  click?: () => void;
}

function findItem(items: MenuItem[], predicate: (item: MenuItem) => boolean): MenuItem | undefined {
  for (const item of items) {
    if (predicate(item)) return item;
    const inner = item.submenu === undefined ? undefined : findItem(item.submenu, predicate);
    if (inner !== undefined) return inner;
  }
  return undefined;
}

interface Options {
  packaged?: boolean;
  platform?: NodeJS.Platform;
  env?: Record<string, string | undefined>;
  /** `false` uses the built-in stub supervisor. */
  supervisor?: FakeSupervisor | false;
  renderer?: boolean;
  buildInfo?: boolean;
  bootstrapCatalogue?: boolean;
}

const cleanup: string[] = [];
afterEach(() => {
  vi.restoreAllMocks();
  for (const dir of cleanup.splice(0)) fs.rmSync(dir, { recursive: true, force: true });
});

const flush = () => new Promise<void>((resolve) => setImmediate(resolve));

async function prepare(options: Options = {}) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'shipcheck-app-'));
  cleanup.push(dir);
  const appPath = path.join(dir, 'app');
  const logsDir = path.join(dir, 'logs');
  fs.mkdirSync(appPath, { recursive: true });
  fs.mkdirSync(logsDir, { recursive: true });
  if (options.bootstrapCatalogue !== false) {
    fs.cpSync(BOOTSTRAP_LOCALES, path.join(appPath, 'locales'), { recursive: true });
  }
  if (options.buildInfo !== false) {
    fs.writeFileSync(path.join(appPath, 'build-info.json'), '{"version":"0.1.0.0"}');
  }
  if (options.renderer !== false) {
    fs.cpSync(FIXTURE_RENDERER, path.join(appPath, 'renderer'), { recursive: true });
  }
  const fake = createFakeElectron(logsDir);
  const proc = new FakeProcess();
  const supervisor = options.supervisor === false ? undefined : (options.supervisor ?? new FakeSupervisor());
  const contexts: SupervisorContext[] = [];
  const isPackaged = options.packaged ?? true;
  if (!isPackaged) vi.spyOn(console, 'log').mockImplementation(() => undefined);
  const handle = await run({
    electron: fake.electron,
    appPath,
    isPackaged,
    env: options.env ?? {},
    platform: options.platform ?? 'linux',
    process: proc,
    createSupervisor:
      supervisor === undefined
        ? undefined
        : (context) => {
            contexts.push(context);
            return supervisor;
          },
    randomBytes: (size) => new Uint8Array(size).fill(9),
  });
  const logFile = path.join(logsDir, 'desktop.log');
  return {
    appPath,
    logsDir,
    logFile,
    fake,
    proc,
    supervisor,
    contexts,
    handle: handle as AppHandle,
    log: () => (fs.existsSync(logFile) ? fs.readFileSync(logFile, 'utf8') : ''),
    start: async () => {
      fake.app.makeReady();
      await (handle as AppHandle).ready;
    },
  };
}

async function boot(options: Options = {}) {
  const t = await prepare(options);
  await t.start();
  const win = t.fake.windows[0] as FakeWindow;
  return { ...t, win, contents: win.webContents };
}

type Booted = Awaited<ReturnType<typeof boot>>;

const lastMenu = (t: { fake: FakeElectron }) => t.fake.menus[t.fake.menus.length - 1] as MenuItem[];

describe('before ready (section 2.2 step 1)', () => {
  it('sets the name, registers the scheme and takes the lock, before the app is ready', async () => {
    const t = await prepare();
    expect(t.fake.app.name).toBe('ShipCheck');
    expect(t.fake.privilegedSchemes).toEqual([{ scheme: 'app', privileges: { ...SCHEME_PRIVILEGES } }]);
    expect(t.fake.windows).toHaveLength(0);
    expect(t.fake.partitions).toEqual([]);
    expect(t.fake.partitionSession.protocolHandlers.size).toBe(0);
  });

  it('privileges are exactly standard, secure, supportFetchAPI and corsEnabled', () => {
    expect(SCHEME_PRIVILEGES).toEqual({
      standard: true,
      secure: true,
      supportFetchAPI: true,
      corsEnabled: true,
    });
  });

  it('a second instance exits at once with code 0 and starts nothing', async () => {
    const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'shipcheck-app-lock-'));
    cleanup.push(dir);
    const fake = createFakeElectron(dir);
    fake.app.lock = false;
    const proc = new FakeProcess();
    const created = vi.fn();
    const handle = await run({
      electron: fake.electron,
      appPath: dir,
      isPackaged: true,
      env: {},
      platform: 'linux',
      process: proc,
      createSupervisor: () => {
        created();
        return new FakeSupervisor();
      },
    });
    expect(handle).toBeUndefined();
    expect(fake.app.exitCodes).toEqual([0]);
    expect(created).not.toHaveBeenCalled();
    expect(proc.handlers.size).toBe(0);
    expect(fake.windows).toHaveLength(0);
    expect(fs.readdirSync(dir)).toEqual([]); // not even a log file
  });

  it('a fatal error before ready uses the plain error box and exits 1', async () => {
    const t = await prepare();
    t.proc.fire('uncaughtException', new Error('early'));
    await flush();
    expect(t.fake.dialog.errorBoxes).toHaveLength(1);
    expect(t.fake.dialog.errorBoxes[0]?.title).toBe(bootstrap('en')['title']);
    expect(t.fake.dialog.messageBoxes).toHaveLength(0);
    expect(t.fake.app.exitCodes).toEqual([1]);
  });
});

describe('start sequence (section 2.2)', () => {
  it('prepares the session, protocol and cache, then the window, then the backend', async () => {
    const t = await prepare();
    const seen: Array<{ windows: number; handlers: number }> = [];
    t.fake.partitionSession.clearCache = async () => {
      seen.push({ windows: t.fake.windows.length, handlers: t.fake.partitionSession.protocolHandlers.size });
    };
    await t.start();
    expect(seen).toEqual([{ windows: 0, handlers: 1 }]); // protocol first, window after the cache is cleared
    expect(t.fake.windows).toHaveLength(1);
    expect(t.fake.windows[0]?.loadedUrl).toBe(APP_ENTRY_URL);
    expect(t.supervisor?.startCalls).toBe(1);
    expect(t.fake.partitions).toEqual([PARTITION]);
  });

  it('serves the app scheme on the partition session only', async () => {
    const t = await boot();
    expect([...t.fake.partitionSession.protocolHandlers.keys()]).toEqual(['app']);
    expect(t.fake.defaultSession.protocolHandlers.size).toBe(0);
  });

  it('hardens both sessions: deny-all permissions, no spellcheck, egress filter', async () => {
    const t = await boot();
    for (const session of [t.fake.partitionSession, t.fake.defaultSession]) {
      expect(session.permissionRequest).toBeTypeOf('function');
      expect(session.permissionCheck?.(null, 'media')).toBe(false);
      expect(session.devicePermission?.({})).toBe(false);
      expect(session.beforeRequest).toBeTypeOf('function');
      expect(session.spellChecker).toBe(false);
    }
  });

  it('creates exactly one hidden window with the contract web preferences and the preload path', async () => {
    const t = await boot();
    expect(t.fake.windows).toHaveLength(1);
    expect(t.win.options.show).toBe(false);
    expect(t.win.options.webPreferences).toEqual(
      buildWebPreferences({ isPackaged: true, preloadPath: path.join(t.appPath, 'dist', 'preload.js') }),
    );
  });

  it('shows the window on ready-to-show and forgets it when closed', async () => {
    const t = await boot();
    expect(t.win.visible).toBe(false);
    t.win.emit('ready-to-show');
    expect(t.win.visible).toBe(true);
    t.win.emit('closed');
    expect(t.handle.getWindow()).toBeUndefined();
  });

  it('registers the five invoke channels and builds the menu in English', async () => {
    const t = await boot();
    expect([...t.fake.ipcMain.handlers.keys()].sort()).toEqual(
      [
        CHANNELS.getConnection,
        CHANNELS.pickFile,
        CHANNELS.pickFolder,
        CHANNELS.restartBackend,
        CHANNELS.setLanguage,
      ].sort(),
    );
    expect(t.fake.menus).toHaveLength(1);
    expect(lastMenu(t)[0]?.label).toBe('&File');
  });

  it('writes the start line to desktop.log with the four-part version', async () => {
    const t = await boot();
    const line = t.log().split('\n').find((candidate) => candidate.includes(' INFO main start ')) as string;
    expect(line).toMatch(/^\d{4}-\d\d-\d\dT[\d:.]+Z INFO main start /);
    expect(line).toContain('version=0.1.0.0');
    expect(line).toContain('mode=fake');
    expect(line).toContain('platform=linux');
    expect(line).toContain('packaged=true');
  });

  it('falls back to the unknown version when build-info.json is missing, and still starts', async () => {
    const t = await boot({ buildInfo: false });
    expect(t.log()).toContain('version=0.0.0.0');
    expect(t.fake.windows).toHaveLength(1);
  });

  it('passes the supervisor factory its context: mode inputs, resources, user data and logs folders', async () => {
    const withFactory = await boot({ platform: 'win32', env: { A: 'b' } });
    expect(withFactory.contexts).toHaveLength(1);
    expect(withFactory.contexts[0]).toMatchObject({
      isPackaged: true,
      platform: 'win32',
      env: { A: 'b' },
      resourcesPath: path.dirname(withFactory.appPath), // the default when `run` gets none
      logsDir: withFactory.logsDir,
      userDataDir: path.dirname(withFactory.logsDir),
    });
    expect(withFactory.contexts[0]?.logger).toBe(withFactory.handle.logger);
  });

  it('uses the stub when no backend mode is configured, and pushes its failure to the page', async () => {
    const stub = await boot({ supervisor: false, packaged: false, env: { SHIPCHECK_DESKTOP_RENDERER_DIR: FIXTURE_RENDERER } });
    expect(stub.handle.supervisor.mode).toBe('none');
    expect(stub.handle.supervisor.getStatus()).toEqual(NOT_FOUND_STATUS);
    const pushed = stub.contents.mainFrame.sent.filter((entry) => entry.channel === CHANNELS.backendStatus);
    expect(pushed).toEqual([{ channel: CHANNELS.backendStatus, args: [NOT_FOUND_STATUS] }]);
  });

  it('chooses the real supervisor of the configured mode (docs/desktop.md 2.1)', async () => {
    const renderer = { SHIPCHECK_DESKTOP_RENDERER_DIR: FIXTURE_RENDERER };
    const invalid = await boot({
      supervisor: false,
      packaged: false,
      env: { ...renderer, SHIPCHECK_DESKTOP_BACKEND_COMMAND: '["x"]', SHIPCHECK_DESKTOP_BACKEND_URL: 'http://b:1' },
    });
    expect(invalid.handle.supervisor.mode).toBe('invalid');
    expect(invalid.handle.supervisor.getStatus()).toMatchObject({ state: 'failed', code: 'backend.config_invalid' });
    expect(invalid.log()).toContain('the backend configuration is invalid');

    const spawnDev = await boot({
      supervisor: false,
      packaged: false,
      env: { ...renderer, SHIPCHECK_DESKTOP_BACKEND_COMMAND: '["/definitely/not/a/command"]' },
    });
    expect(spawnDev.handle.supervisor.mode).toBe('spawn-dev');
    await vi.waitFor(() => expect(spawnDev.handle.supervisor.getStatus()).toMatchObject({ code: 'backend.start_failed' }));

    const packaged = await boot({ supervisor: false });
    expect(packaged.handle.supervisor.mode).toBe('packaged');
    await vi.waitFor(() => expect(packaged.handle.supervisor.getStatus()).toMatchObject({ code: 'backend.not_found' }));
  });

  it('prepares the backend (token, port, origin) before the window exists, so the first CSP already names the origin', async () => {
    const supervisor = new FakeSupervisor();
    const order: string[] = [];
    supervisor.prepare = async () => {
      order.push(`prepare windows=${t.fake.windows.length}`);
    };
    const t = await prepare({ supervisor });
    await t.start();
    expect(order).toEqual(['prepare windows=0']);
    expect(t.fake.windows).toHaveLength(1);
  });

  it('a supervisor that fails to prepare is an unexpected fatal error', async () => {
    const supervisor = new FakeSupervisor();
    supervisor.prepare = async () => {
      throw new Error('no entropy');
    };
    const t = await prepare({ supervisor });
    await t.start();
    await flush();
    expect(t.fake.dialog.messageBoxes[0]?.options.message).toBe(bootstrap('en')['unexpected']);
    expect(t.fake.app.exitCodes).toEqual([1]);
    expect(t.fake.windows).toHaveLength(0);
    expect(t.log()).toContain('start-up failed');
  });

  it('an unpackaged run mirrors the log to the console and enables Reload and developer tools', async () => {
    // prepare() installs the console.log spy for an unpackaged run.
    const t = await boot({ packaged: false, env: { SHIPCHECK_DESKTOP_RENDERER_DIR: FIXTURE_RENDERER } });
    expect(console.log).toHaveBeenCalled();
    expect(findItem(lastMenu(t), (item) => item.role === 'toggleDevTools')).toBeDefined();
    expect(t.win.options.webPreferences['devTools']).toBe(true);
  });

  it('a packaged run has no developer-tools item and ignores SHIPCHECK_DESKTOP_RENDERER_DIR', async () => {
    const t = await boot({ env: { SHIPCHECK_DESKTOP_RENDERER_DIR: '/nonexistent' } });
    expect(findItem(lastMenu(t), (item) => item.role === 'toggleDevTools')).toBeUndefined();
    expect(t.win.options.webPreferences['devTools']).toBe(false);
    expect(t.fake.windows).toHaveLength(1);
  });

  it('SHIPCHECK_DESKTOP_LOG_LEVEL filters the log', async () => {
    const quiet = await boot({ env: { SHIPCHECK_DESKTOP_LOG_LEVEL: 'error' } });
    expect(quiet.log()).not.toContain(' INFO ');
  });

  it('the protocol handler reads the backend origin from the supervisor at every request', async () => {
    const t = await boot();
    const handler = t.fake.partitionSession.protocolHandlers.get('app') as (request: Request) => Promise<Response>;
    const first = await handler(new Request('app://shipcheck/'));
    expect(first.status).toBe(200);
    expect(first.headers.get('content-security-policy')).toContain("connect-src 'self';");
    (t.supervisor as FakeSupervisor).origin = 'http://127.0.0.1:5555';
    const second = await handler(new Request('app://shipcheck/'));
    expect(second.headers.get('content-security-policy')).toContain("connect-src 'self' http://127.0.0.1:5555;");
  });

  it('the egress filter reads the backend origin from the supervisor at every request', async () => {
    const t = await boot();
    const decide = (url: string) => {
      let cancelled: boolean | undefined;
      t.fake.partitionSession.beforeRequest?.({ url }, (response) => (cancelled = response.cancel));
      return cancelled;
    };
    expect(decide('http://127.0.0.1:5555/api/v1/health')).toBe(true);
    (t.supervisor as FakeSupervisor).origin = 'http://127.0.0.1:5555';
    expect(decide('http://127.0.0.1:5555/api/v1/health')).toBe(false);
    expect(decide('https://example.org/')).toBe(true);
  });

  it('swallows a rejected loadURL (the did-fail-load handler reports it)', async () => {
    vi.spyOn(FakeWindow.prototype, 'loadURL').mockRejectedValue(new Error('ERR_FAILED'));
    const t = await boot({ env: { SHIPCHECK_DESKTOP_LOG_LEVEL: 'debug' } });
    await flush();
    expect(t.log()).toContain('loadURL rejected');
    expect(t.fake.app.exitCodes).toEqual([]);
  });
});

describe('the renderer cannot be used (section 8.1)', () => {
  async function expectFatal(t: Booted | Awaited<ReturnType<typeof prepare>>, reason: string) {
    await flush();
    expect(t.fake.dialog.messageBoxes).toHaveLength(1);
    const box = t.fake.dialog.messageBoxes[0]?.options;
    expect(box?.type).toBe('error');
    expect(box?.title).toBe(bootstrap('en')['title']);
    expect(box?.message).toBe(bootstrap('en')[reason]);
    expect(box?.buttons).toEqual([bootstrap('en')['close']]);
    expect(t.fake.app.exitCodes).toEqual([1]);
    expect(t.supervisor?.stopReasons).toEqual([`fatal:${reason}`]);
  }

  it('no renderer folder: renderer_missing, no window, backend never started', async () => {
    const t = await prepare({ renderer: false });
    await t.start();
    await expectFatal(t, 'renderer_missing');
    expect(t.fake.windows).toHaveLength(0);
    expect(t.supervisor?.startCalls).toBe(0);
    expect(t.fake.partitionSession.protocolHandlers.size).toBe(0);
  });

  it('a build without index.html is renderer_missing', async () => {
    const t = await prepare();
    fs.rmSync(path.join(t.appPath, 'renderer', 'index.html'));
    await t.start();
    await expectFatal(t, 'renderer_missing');
    expect(t.fake.windows).toHaveLength(0);
  });

  it('a build without locales/en.json is renderer_missing', async () => {
    const t = await prepare();
    fs.rmSync(path.join(t.appPath, 'renderer', 'locales', 'en.json'));
    await t.start();
    await expectFatal(t, 'renderer_missing');
  });

  it('a damaged locale manifest is renderer_missing', async () => {
    const t = await prepare();
    fs.writeFileSync(path.join(t.appPath, 'renderer', 'locales', 'index.json'), '{"version":2,"locales":[]}');
    await t.start();
    await expectFatal(t, 'renderer_missing');
  });

  it('an unpackaged run points at SHIPCHECK_DESKTOP_RENDERER_DIR, and a packaged run does not', async () => {
    const unpackaged = await prepare({
      packaged: false,
      renderer: false,
      env: { SHIPCHECK_DESKTOP_RENDERER_DIR: FIXTURE_RENDERER },
    });
    await unpackaged.start();
    expect(unpackaged.fake.windows).toHaveLength(1);

    const packaged = await prepare({
      renderer: false,
      env: { SHIPCHECK_DESKTOP_RENDERER_DIR: FIXTURE_RENDERER },
    });
    await packaged.start();
    expect(packaged.fake.windows).toHaveLength(0);
    await expectFatal(packaged, 'renderer_missing');
  });

  it('did-fail-load of the main frame is renderer_missing; sub frames and aborted loads are ignored', async () => {
    const t = await boot();
    t.contents.emit('did-fail-load', {}, -6, 'ERR_FILE_NOT_FOUND', 'app://shipcheck/x', false);
    t.contents.emit('did-fail-load', {}, -3, 'ERR_ABORTED', 'app://shipcheck/x', true);
    await flush();
    expect(t.fake.dialog.messageBoxes).toHaveLength(0);

    t.contents.emit('did-fail-load', {}, -6, 'ERR_FILE_NOT_FOUND', 'app://shipcheck/index.html?secret=1', true);
    await expectFatal(t, 'renderer_missing');
    expect(t.log()).toContain('url=app://shipcheck/index.html');
    expect(t.log()).not.toContain('secret=1');
  });

  it('the fatal dialog speaks the active language', async () => {
    const t = await boot();
    await t.fake.ipcMain.invoke(CHANNELS.setLanguage, trustedEvent(t.contents), 'pt-BR');
    t.contents.emit('did-fail-load', {}, -6, 'ERR', 'app://shipcheck/index.html', true);
    await flush();
    expect(t.fake.dialog.messageBoxes[0]?.options.title).toBe(bootstrap('pt-BR')['title']);
    expect(t.fake.dialog.messageBoxes[0]?.options.title).not.toBe(bootstrap('en')['title']);
  });

  it('the fatal dialog is shown once however many errors follow', async () => {
    const t = await boot();
    t.contents.emit('did-fail-load', {}, -6, 'ERR', 'app://shipcheck/index.html', true);
    t.contents.emit('did-fail-load', {}, -6, 'ERR', 'app://shipcheck/index.html', true);
    t.proc.fire('uncaughtException', new Error('again'));
    await flush();
    expect(t.fake.dialog.messageBoxes).toHaveLength(1);
    expect(t.fake.app.exitCodes).toEqual([1]);
  });

  it('exits 1 even when the dialog itself fails', async () => {
    const t = await boot();
    t.fake.dialog.failMessageBox = true;
    t.contents.emit('did-fail-load', {}, -6, 'ERR', 'app://shipcheck/index.html', true);
    await flush();
    expect(t.fake.app.exitCodes).toEqual([1]);
    expect(t.log()).toContain('fatal dialog failed');
  });

  it('without the bootstrap catalogue the last-resort box names the product and the key', async () => {
    const t = await prepare({ renderer: false, bootstrapCatalogue: false });
    await t.start();
    await flush();
    expect(t.fake.dialog.errorBoxes).toEqual([{ title: 'ShipCheck', content: 'dialog.fatal.renderer_missing' }]);
    expect(t.fake.app.exitCodes).toEqual([1]);
  });

  it('a failure while starting is an unexpected fatal error', async () => {
    const supervisor = new FakeSupervisor();
    supervisor.start = async () => {
      throw new Error('boom');
    };
    const t = await boot({ supervisor });
    await expectFatal(t, 'unexpected');
    expect(t.log()).toContain('start-up failed');
  });
});

describe('renderer crashes (section 6.2)', () => {
  it(`reloads after a crash and is fatal at the ${RENDERER_CRASH_LIMIT}rd inside the window`, async () => {
    const t = await boot();
    for (let crash = 1; crash < RENDERER_CRASH_LIMIT; crash += 1) {
      t.contents.emit('render-process-gone', {}, { reason: 'crashed' });
      expect(t.contents.reloads).toBe(crash);
    }
    await flush();
    expect(t.fake.dialog.messageBoxes).toHaveLength(0);
    t.contents.emit('render-process-gone', {}, { reason: 'crashed' });
    await flush();
    expect(t.contents.reloads).toBe(RENDERER_CRASH_LIMIT - 1);
    expect(t.fake.dialog.messageBoxes[0]?.options.message).toBe(bootstrap('en')['renderer_crashed']);
    expect(t.fake.app.exitCodes).toEqual([1]);
    expect(t.log()).toContain('reason=crashed');
  });
});

describe('backend status and origin', () => {
  it('pushes the current status on dom-ready and every change afterwards', async () => {
    const supervisor = new FakeSupervisor({ status: { state: 'starting' } });
    const t = await boot({ supervisor });
    t.contents.emit('dom-ready');
    supervisor.setStatus({ state: 'ready' });
    supervisor.setStatus({ state: 'restarting', attempt: 1 });
    expect(t.contents.mainFrame.sent).toEqual([
      { channel: CHANNELS.backendStatus, args: [{ state: 'starting' }] },
      { channel: CHANNELS.backendStatus, args: [{ state: 'ready' }] },
      { channel: CHANNELS.backendStatus, args: [{ state: 'restarting', attempt: 1 }] },
    ]);
    expect(t.log()).toContain('supervisor status state=restarting');
  });

  it('logs the failure code of a failed status', async () => {
    const supervisor = new FakeSupervisor();
    const t = await boot({ supervisor });
    supervisor.setStatus({ state: 'failed', code: 'backend.start_failed', params: { exitCode: 1 } });
    expect(t.log()).toContain('state=failed code=backend.start_failed');
  });

  it('reloads the window when the backend origin changes', async () => {
    const supervisor = new FakeSupervisor();
    const t = await boot({ supervisor });
    supervisor.setOrigin('http://127.0.0.1:6000');
    expect(t.contents.reloads).toBe(1);
  });

  it('answers get-connection from the supervisor through the sender check', async () => {
    const supervisor = new FakeSupervisor({
      status: { state: 'ready' },
      connection: { baseUrl: 'http://127.0.0.1:6000/api/v1', token: 'T'.repeat(43) },
    });
    const t = await boot({ supervisor });
    expect(await t.fake.ipcMain.invoke(CHANNELS.getConnection, trustedEvent(t.contents))).toEqual({
      ok: true,
      value: { baseUrl: 'http://127.0.0.1:6000/api/v1', token: 'T'.repeat(43) },
    });
    const foreign = { sender: { id: 99 }, senderFrame: new FakeFrame() };
    expect(await t.fake.ipcMain.invoke(CHANNELS.getConnection, foreign)).toEqual({
      ok: false,
      code: 'desktop.forbidden_sender',
    });
  });

  it('restart-backend reaches the supervisor only from the failed state', async () => {
    const supervisor = new FakeSupervisor();
    const t = await boot({ supervisor });
    expect(await t.fake.ipcMain.invoke(CHANNELS.restartBackend, trustedEvent(t.contents))).toMatchObject({
      ok: false,
      code: 'desktop.not_applicable',
    });
    supervisor.setStatus({ state: 'failed', code: 'backend.start_failed', params: {} });
    expect(await t.fake.ipcMain.invoke(CHANNELS.restartBackend, trustedEvent(t.contents))).toEqual({
      ok: true,
      value: null,
    });
    expect(supervisor.restartCalls).toBe(1);
  });
});

describe('the pickers (section 8.5)', () => {
  it('open the system dialog on the app window, with the home folder and the texts of the current language', async () => {
    const t = await boot();
    t.fake.dialog.openScript.push({ canceled: false, filePaths: ['/srv/games/build'] });
    expect(await t.fake.ipcMain.invoke(CHANNELS.pickFolder, trustedEvent(t.contents))).toEqual({
      ok: true,
      value: '/srv/games/build',
    });
    await t.fake.ipcMain.invoke(CHANNELS.setLanguage, trustedEvent(t.contents), 'pt-BR');
    await t.fake.ipcMain.invoke(CHANNELS.pickFile, trustedEvent(t.contents));
    expect(t.fake.dialog.openDialogs.map((call) => call.window)).toEqual([t.win, t.win]);
    expect(t.fake.dialog.openDialogs[0]?.options).toMatchObject({
      title: 'Choose the build folder',
      defaultPath: '/home/fake',
    });
    expect(t.fake.dialog.openDialogs[1]?.options).toMatchObject({
      title: 'Escolher o arquivo zip do build',
      defaultPath: '/srv/games',
    });
  });

  it('CP25: a call during the shutdown ladder is desktop.not_applicable and opens nothing', async () => {
    const supervisor = new FakeSupervisor();
    const t = await boot({ supervisor });
    const release = supervisor.holdStop();
    t.fake.app.emit('before-quit', { preventDefault: vi.fn() });
    await flush();
    expect(await t.fake.ipcMain.invoke(CHANNELS.pickFolder, trustedEvent(t.contents))).toEqual({
      ok: false,
      code: 'desktop.not_applicable',
    });
    expect(t.fake.dialog.openDialogs).toEqual([]);
    release();
    await flush();
    expect(t.fake.app.exitCodes).toEqual([0]);
  });

  it('CP25: a dialog that is still open adds no wait to the ladder: the exit is gated by the stop alone', async () => {
    const supervisor = new FakeSupervisor();
    const t = await boot({ supervisor });
    t.fake.dialog.openScript.push(() => undefined); // never answers
    void t.fake.ipcMain.invoke(CHANNELS.pickFile, trustedEvent(t.contents));
    await flush();
    expect(t.fake.dialog.openDialogs).toHaveLength(1);

    const release = supervisor.holdStop(); // the ladder of 6.1, still running
    t.fake.app.emit('before-quit', { preventDefault: vi.fn() });
    await flush();
    expect(supervisor.stopReasons).toEqual(['quit']);
    expect(t.fake.app.exitCodes).toEqual([]); // waiting for the stop, not for the dialog
    release();
    await flush();
    expect(t.fake.app.exitCodes).toEqual([0]); // the dialog is still open, and the app has exited
  });

  it('CP25: once a fatal dialog is shown, a call is desktop.not_applicable and opens nothing', async () => {
    const t = await boot();
    let close: () => void = () => undefined;
    t.fake.dialog.messageBoxHold = new Promise<void>((resolve) => {
      close = resolve;
    });
    t.proc.fire('uncaughtException', new Error('boom'));
    await flush();
    expect(t.fake.app.exitCodes).toEqual([]); // the fatal dialog is open
    expect(await t.fake.ipcMain.invoke(CHANNELS.pickFolder, trustedEvent(t.contents))).toEqual({
      ok: false,
      code: 'desktop.not_applicable',
    });
    expect(t.fake.dialog.openDialogs).toEqual([]);
    close();
    await flush();
    expect(t.fake.app.exitCodes).toEqual([1]);
  });
});

describe('menu and language (section 8)', () => {
  const text = (t: Booted, key: string) => t.handle.getLocalizer()?.t(key) as string;

  it('setLanguage from the page switches the menu text and moves the radio check', async () => {
    const t = await boot();
    expect(await t.fake.ipcMain.invoke(CHANNELS.setLanguage, trustedEvent(t.contents), 'pt-BR')).toEqual({
      ok: true,
      value: null,
    });
    expect(t.handle.getLocalizer()?.tag).toBe('pt-BR');
    expect(t.fake.menus).toHaveLength(2);
    expect(lastMenu(t)[0]?.label).toBe(t.handle.getLocalizer()?.t(KEYS.fileTitle));
    expect(lastMenu(t)[0]?.label).not.toBe('&File');
    expect(findItem(lastMenu(t), (item) => item.id === 'language:pt-BR')?.checked).toBe(true);
    expect(findItem(lastMenu(t), (item) => item.id === 'language:en')?.checked).toBe(false);
  });

  it('a tag outside the manifest resolves with the i18n rule and falls back to English', async () => {
    const t = await boot();
    await t.fake.ipcMain.invoke(CHANNELS.setLanguage, trustedEvent(t.contents), 'fr-CA');
    expect(t.handle.getLocalizer()?.tag).toBe('en');
    await t.fake.ipcMain.invoke(CHANNELS.setLanguage, trustedEvent(t.contents), 'pt');
    expect(t.handle.getLocalizer()?.tag).toBe('pt-BR');
  });

  it('an invalid tag does not touch the language or the menu', async () => {
    const t = await boot();
    await t.fake.ipcMain.invoke(CHANNELS.setLanguage, trustedEvent(t.contents), 'not a tag');
    expect(t.handle.getLocalizer()?.tag).toBe('en');
    expect(t.fake.menus).toHaveLength(1);
  });

  it('clicking a language asks the page, and the check follows setLanguage only', async () => {
    const t = await boot();
    findItem(lastMenu(t), (item) => item.id === 'language:pt-BR')?.click?.();
    expect(t.contents.mainFrame.sent).toContainEqual({ channel: CHANNELS.languageRequested, args: ['pt-BR'] });
    await flush();
    expect(t.fake.menus).toHaveLength(2); // rebuilt, undoing the native flip of the radio item
    expect(findItem(lastMenu(t), (item) => item.id === 'language:en')?.checked).toBe(true);
    expect(findItem(lastMenu(t), (item) => item.id === 'language:pt-BR')?.checked).toBe(false);
  });

  it('Help > About shows the native dialog with the four-part version, modal to the window', async () => {
    const t = await boot();
    findItem(lastMenu(t), (item) => item.label === text(t, KEYS.helpAbout))?.click?.();
    await flush();
    expect(t.fake.dialog.messageBoxes).toHaveLength(1);
    expect(t.fake.dialog.messageBoxes[0]?.window).toBe(t.win);
    expect(t.fake.dialog.messageBoxes[0]?.options).toMatchObject({
      type: 'info',
      title: 'About ShipCheck',
      message: 'ShipCheck 0.1.0.0',
      noLink: true,
    });
  });

  it('a failing About dialog is logged, not thrown', async () => {
    const t = await boot();
    t.fake.dialog.failMessageBox = true;
    findItem(lastMenu(t), (item) => item.label === text(t, KEYS.helpAbout))?.click?.();
    await flush();
    expect(t.log()).toContain('about failed');
  });

  it('Help > Open logs opens the logs folder and logs a refusal', async () => {
    const t = await boot();
    const openLogs = () =>
      findItem(lastMenu(t), (item) => item.label === text(t, KEYS.helpOpenLogs))?.click?.();
    openLogs();
    await flush();
    expect(t.fake.pathsOpened).toEqual([t.logsDir]);
    t.fake.openPathResult.value = 'no application';
    openLogs();
    await flush();
    expect(t.log()).toContain('open logs failed');
  });
});

describe('lifecycle (section 6)', () => {
  it('closing the last window runs the stop ladder once, then exits 0', async () => {
    const t = await boot();
    t.fake.app.emit('window-all-closed');
    t.fake.app.emit('window-all-closed');
    await flush();
    expect(t.supervisor?.stopReasons).toEqual(['window-all-closed']);
    expect(t.fake.app.exitCodes).toEqual([0]);
    expect(t.win.hiddenCount).toBe(1);
  });

  it('a quit request is held until the supervisor has stopped, then the app exits 0', async () => {
    const t = await boot();
    const first = { preventDefault: vi.fn() };
    t.fake.app.emit('before-quit', first);
    expect(first.preventDefault).toHaveBeenCalledTimes(1);
    await flush();
    expect(t.supervisor?.stopReasons).toEqual(['quit']);
    expect(t.fake.app.exitCodes).toEqual([0]);
  });

  it('a second quit trigger during the ladder is ignored and held, so the kill step is never skipped (section 6.1)', async () => {
    const t = await boot();
    const release = t.supervisor?.holdStop() as () => void;
    const first = { preventDefault: vi.fn() };
    t.fake.app.emit('before-quit', first);
    await flush();
    expect(t.supervisor?.stopReasons).toEqual(['quit']);
    expect(t.fake.app.exitCodes).toEqual([]); // the ladder is still running

    const second = { preventDefault: vi.fn() };
    const third = { preventDefault: vi.fn() };
    t.fake.app.emit('before-quit', second);
    t.proc.fire('SIGTERM');
    t.fake.app.emit('window-all-closed');
    t.fake.app.emit('before-quit', third);
    await flush();
    // Not let through (the app would quit before the kill step), and no second ladder.
    expect(second.preventDefault).toHaveBeenCalledTimes(1);
    expect(third.preventDefault).toHaveBeenCalledTimes(1);
    expect(t.supervisor?.stopReasons).toEqual(['quit']);
    expect(t.fake.app.exitCodes).toEqual([]);

    release();
    await flush();
    expect(t.fake.app.exitCodes).toEqual([0]);
  });

  it('shutdown takes an exit code and ignores later calls', async () => {
    const t = await boot();
    await t.handle.shutdown('test', 3);
    await t.handle.shutdown('again', 4);
    expect(t.supervisor?.stopReasons).toEqual(['test']);
    expect(t.fake.app.exitCodes).toEqual([3]);
  });

  it('exits even when the stop ladder throws', async () => {
    const supervisor = new FakeSupervisor();
    supervisor.stop = async () => {
      throw new Error('stuck');
    };
    const t = await boot({ supervisor });
    await t.handle.shutdown('test');
    expect(t.fake.app.exitCodes).toEqual([0]);
    expect(t.log()).toContain('stop failed');
  });

  it('does not touch a destroyed window while shutting down', async () => {
    const t = await boot();
    t.win.destroyed = true;
    await t.handle.shutdown('test');
    expect(t.win.hiddenCount).toBe(0);
    expect(t.fake.app.exitCodes).toEqual([0]);
  });

  it.each([
    ['linux', ['SIGINT', 'SIGTERM']],
    ['darwin', ['SIGINT', 'SIGTERM']],
    ['win32', ['SIGINT', 'SIGBREAK']],
  ] as const)('on %s the signals are %j', async (platform, signals) => {
    expect(signalsFor(platform)).toEqual(signals);
    const t = await boot({ platform });
    for (const signal of signals) expect(t.proc.handlers.has(signal), signal).toBe(true);
    t.proc.fire(signals[1]);
    await flush();
    expect(t.supervisor?.stopReasons).toEqual([`signal:${signals[1]}`]);
    expect(t.fake.app.exitCodes).toEqual([0]);
  });

  it('SIGTERM is not handled on win32 and SIGBREAK is not handled on Linux', async () => {
    expect((await boot({ platform: 'win32' })).proc.handlers.has('SIGTERM')).toBe(false);
    expect((await boot({ platform: 'linux' })).proc.handlers.has('SIGBREAK')).toBe(false);
  });

  it('session-end is handled on Windows only', async () => {
    const windows = await boot({ platform: 'win32' });
    expect(windows.win.listenerCount('session-end')).toBe(1);
    windows.win.emit('session-end');
    await flush();
    expect(windows.supervisor?.stopReasons).toEqual(['session-end']);

    const linux = await boot({ platform: 'linux' });
    expect(linux.win.listenerCount('session-end')).toBe(0);
  });

  it('an uncaught exception shows the fatal dialog and exits 1; an unhandled rejection only logs', async () => {
    const t = await boot();
    t.proc.fire('unhandledRejection', new Error('quiet'));
    await flush();
    expect(t.log()).toContain('unhandled rejection');
    expect(t.fake.dialog.messageBoxes).toHaveLength(0);
    expect(t.fake.app.exitCodes).toEqual([]);

    t.proc.fire('uncaughtException', new Error('loud'));
    await flush();
    expect(t.fake.dialog.messageBoxes[0]?.options.message).toBe(bootstrap('en')['unexpected']);
    expect(t.fake.app.exitCodes).toEqual([1]);
    expect(t.supervisor?.stopReasons).toEqual(['fatal:unexpected']);
  });

  it('a second launch brings the existing window to the front', async () => {
    const t = await boot();
    t.win.minimized = true;
    t.fake.app.emit('second-instance');
    expect(t.win.restored).toBe(true);
    expect(t.win.visible).toBe(true);
    expect(t.win.focused).toBe(true);
  });

  it('a second launch does not restore a window that is not minimized', async () => {
    const t = await boot();
    t.fake.app.emit('second-instance');
    expect(t.win.restored).toBe(false);
    expect(t.win.focused).toBe(true);
  });

  it('a second launch before the window exists or after it is destroyed does nothing', async () => {
    const early = await prepare();
    expect(() => early.fake.app.emit('second-instance')).not.toThrow();
    const t = await boot();
    t.win.destroyed = true;
    expect(() => t.fake.app.emit('second-instance')).not.toThrow();
    expect(t.win.focused).toBe(false);
  });

  it('hardens every web contents that is created', async () => {
    const t = await boot();
    t.fake.app.emit('web-contents-created', {}, t.contents);
    expect(t.contents.windowOpenHandler).toBeTypeOf('function');
    expect(t.contents.windowOpenHandler?.({ url: 'https://example.org/docs' })).toEqual({ action: 'deny' });
    await flush();
    expect(t.fake.externalOpened).toEqual(['https://example.org/docs']);
    expect(t.contents.windowOpenHandler?.({ url: 'http://example.org/' })).toEqual({ action: 'deny' });
    expect(t.fake.externalOpened).toHaveLength(1);
  });
});

describe('resolveRendererDir (section 5.2)', () => {
  it('is <appPath>/renderer for a packaged app, whatever the environment says', () => {
    const expected = path.resolve('/opt/app', 'renderer');
    expect(resolveRendererDir('/opt/app', true, {})).toBe(expected);
    expect(resolveRendererDir('/opt/app', true, { SHIPCHECK_DESKTOP_RENDERER_DIR: '/elsewhere' })).toBe(expected);
  });

  it('honors SHIPCHECK_DESKTOP_RENDERER_DIR unpackaged, resolved to an absolute path', () => {
    expect(resolveRendererDir('/opt/app', false, { SHIPCHECK_DESKTOP_RENDERER_DIR: '/elsewhere' })).toBe(
      path.resolve('/elsewhere'),
    );
    expect(path.isAbsolute(resolveRendererDir('/opt/app', false, { SHIPCHECK_DESKTOP_RENDERER_DIR: 'rel' }))).toBe(
      true,
    );
  });

  it('falls back to <appPath>/renderer unpackaged when the variable is unset or empty', () => {
    const expected = path.resolve('/opt/app', 'renderer');
    expect(resolveRendererDir('/opt/app', false, {})).toBe(expected);
    expect(resolveRendererDir('/opt/app', false, { SHIPCHECK_DESKTOP_RENDERER_DIR: '' })).toBe(expected);
  });
});
