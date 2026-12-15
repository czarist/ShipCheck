import { _electron as electron, test, type ElectronApplication, type Page } from '@playwright/test';
import { spawn, type ChildProcess } from 'node:child_process';
import * as fs from 'node:fs';
import * as os from 'node:os';
import * as path from 'node:path';
import type { BackendConnection, BackendStatus } from '../../src/shared/types';
import type { HarnessConfig, RecordedCall } from '../harness/main';
import { frontendBuildGate, MISSING_BUILD_FAILURE, MISSING_BUILD_SKIP } from './frontend-gate';

// Playwright runs with the lane folder (/opt/desktop in the container) as its working directory.
const LANE = process.cwd();
const HARNESS = path.join(LANE, 'dist-test', 'harness.cjs');
/** The `electron` npm package exports the path of the Electron binary when required from Node. */
const ELECTRON_BINARY = require('electron') as unknown as string;

/** `--no-sandbox` is what a container needs; the `webPreferences` are still asserted by the tests. */
const CHROMIUM_FLAGS = ['--no-sandbox', '--disable-gpu', '--disable-dev-shm-usage'];

export const FIXTURE_RENDERER = path.join(LANE, 'tests', 'fixtures', 'renderer');
export const FRONTEND_BUILD = path.join(LANE, 'renderer');
export const hasFrontendBuild = (): boolean => fs.existsSync(path.join(FRONTEND_BUILD, 'index.html'));

/**
 * Call at the top of a spec or inside a `describe` whose tests need the real frontend build: the
 * tests are skipped when the build is missing and the build is optional, and they FAIL when it is
 * missing and required (SHIPCHECK_REQUIRE_FRONTEND_BUILD=1, tests/support/frontend-gate.ts).
 */
export function requireFrontendBuild(): void {
  const gate = frontendBuildGate(process.env, hasFrontendBuild());
  if (gate === 'fail') {
    test.beforeEach(() => {
      throw new Error(MISSING_BUILD_FAILURE);
    });
  } else {
    test.skip(gate === 'skip', MISSING_BUILD_SKIP);
  }
}

export interface AppOptions {
  /** Default true: the `isPackaged` value passed to the start sequence. */
  packaged?: boolean;
  platform?: NodeJS.Platform;
  env?: Record<string, string>;
  /** Which build goes in `<appPath>/renderer`; default `fixture`. */
  renderer?: 'fixture' | 'frontend' | 'none';
  /**
   * `fake` is the scriptable supervisor (default); `stub` starts nothing (`backend.not_found`);
   * `real` is the production factory driven by `env` (docs/desktop.md 2.1).
   */
  supervisor?: 'fake' | 'stub' | 'real';
  /** Only for `real`: shortened contract numbers (the production entry never gets any). */
  timings?: HarnessConfig['timings'];
  /** `process.resourcesPath` of the app under test (the packaged layout of section 2.6). */
  resourcesPath?: string;
  status?: BackendStatus;
  connection?: BackendConnection;
  origin?: string;
  /** Reuse the user-data folder of a running instance (single-instance lock tests). */
  shareWith?: Workspace;
  /** Called with the assembled application folder before the app starts (to damage it on purpose). */
  prepare?: (appPath: string) => void;
}

export interface Workspace {
  dir: string;
  appPath: string;
  userData: string;
  logsDir: string;
  logFile: string;
  recordFile: string;
  config: HarnessConfig;
  cleanup(): void;
}

function copy(source: string, target: string): void {
  fs.cpSync(source, target, { recursive: true });
}

/** An application folder shaped like the installed app: locales, build-info.json, dist, renderer. */
function assembleApp(appPath: string, renderer: 'fixture' | 'frontend' | 'none'): void {
  fs.mkdirSync(path.join(appPath, 'dist'), { recursive: true });
  copy(path.join(LANE, 'locales'), path.join(appPath, 'locales'));
  copy(path.join(LANE, 'build-info.json'), path.join(appPath, 'build-info.json'));
  copy(path.join(LANE, 'dist', 'preload.js'), path.join(appPath, 'dist', 'preload.js'));
  if (renderer === 'fixture') copy(FIXTURE_RENDERER, path.join(appPath, 'renderer'));
  if (renderer === 'frontend') copy(FRONTEND_BUILD, path.join(appPath, 'renderer'));
}

export function createWorkspace(options: AppOptions = {}): Workspace {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'shipcheck-desktop-'));
  const appPath = path.join(dir, 'app');
  assembleApp(appPath, options.renderer ?? 'fixture');
  options.prepare?.(appPath);
  const userData = options.shareWith?.userData ?? path.join(dir, 'user-data');
  fs.mkdirSync(userData, { recursive: true });
  const recordFile = path.join(dir, 'recorded.jsonl');
  fs.writeFileSync(recordFile, '');
  const config: HarnessConfig = {
    appPath,
    isPackaged: options.packaged ?? true,
    ...(options.platform ? { platform: options.platform } : {}),
    env: options.env ?? {},
    supervisor: options.supervisor ?? 'fake',
    ...(options.timings ? { timings: options.timings } : {}),
    ...(options.resourcesPath ? { resourcesPath: options.resourcesPath } : {}),
    ...(options.status ? { status: options.status } : {}),
    ...(options.connection ? { connection: options.connection } : {}),
    ...(options.origin ? { origin: options.origin } : {}),
    recordFile,
  };
  const logsDir = path.join(userData, 'logs');
  return {
    dir,
    appPath,
    userData,
    logsDir,
    logFile: path.join(logsDir, 'desktop.log'),
    recordFile,
    config,
    cleanup: () => fs.rmSync(dir, { recursive: true, force: true }),
  };
}

function flags(ws: Workspace): string[] {
  return [...CHROMIUM_FLAGS, `--user-data-dir=${ws.userData}`];
}

/** The host environment without any SHIPCHECK_* variable, plus the harness configuration. */
function environment(config: HarnessConfig | undefined): Record<string, string> {
  const env: Record<string, string> = {};
  for (const [name, value] of Object.entries(process.env)) {
    if (value !== undefined && !name.startsWith('SHIPCHECK_')) env[name] = value;
  }
  if (config) env['SHIPCHECK_TEST_HARNESS'] = JSON.stringify(config);
  return env;
}

export function readRecords(ws: Workspace): RecordedCall[] {
  return fs
    .readFileSync(ws.recordFile, 'utf8')
    .split('\n')
    .filter((line) => line !== '')
    .map((line) => JSON.parse(line) as RecordedCall);
}

export function readLog(ws: Workspace): string {
  return fs.existsSync(ws.logFile) ? fs.readFileSync(ws.logFile, 'utf8') : '';
}

const sleep = (ms: number) => new Promise<void>((resolve) => setTimeout(resolve, ms));

/** Polls the log file until `text` appears; throws with the log when it does not. */
export async function waitForLog(ws: Workspace, text: string, timeoutMs = 20_000): Promise<void> {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    if (readLog(ws).includes(text)) return;
    await sleep(100);
  }
  throw new Error(`"${text}" never appeared in ${ws.logFile}:\n${readLog(ws)}`);
}

export interface Running {
  ws: Workspace;
  app: ElectronApplication;
  /** The pid of the Electron main process. */
  pid: number;
  /** Resolves with the exit code of the Electron process. */
  exited: Promise<number | null>;
  /** The app window, once its document has been parsed. */
  window(): Promise<Page>;
  records(): RecordedCall[];
  log(): string;
  setStatus(status: BackendStatus): Promise<void>;
  setOrigin(origin: string | undefined): Promise<void>;
  supervisorCalls(): Promise<{ start: number; restart: number; stop: string[] }>;
  close(): Promise<void>;
}

async function connect(
  app: ElectronApplication,
  ws: Workspace,
  extraCleanup: () => void = () => undefined,
): Promise<Running> {
  // Taken once, here: Playwright disposes the application object when the app has quit, and
  // `app.process()` throws from then on, which a late `close()` would otherwise hit.
  const child = app.process();
  const exited = new Promise<number | null>((resolve) => {
    child.once('exit', (code) => resolve(code));
  });
  return {
    ws,
    app,
    pid: child.pid ?? -1,
    exited,
    async window() {
      const page = await app.firstWindow();
      await page.waitForLoadState('domcontentloaded');
      return page;
    },
    records: () => readRecords(ws),
    log: () => readLog(ws),
    setStatus: (status) =>
      app.evaluate((_electron, value) => {
        __shipcheck.supervisor?.setStatus(value);
      }, status),
    setOrigin: (origin) =>
      app.evaluate((_electron, value) => {
        __shipcheck.supervisor?.setOrigin(value);
      }, origin),
    supervisorCalls: () =>
      app.evaluate(() => ({
        start: __shipcheck.supervisor?.startCalls ?? 0,
        restart: __shipcheck.supervisor?.restartCalls ?? 0,
        stop: [...(__shipcheck.supervisor?.stopReasons ?? [])],
      })),
    async close() {
      if (child.exitCode === null && child.signalCode === null) {
        await Promise.race([
          app.close().catch(() => undefined),
          sleep(10_000).then(() => {
            child.kill('SIGKILL');
          }),
        ]);
      }
      await exited;
      ws.cleanup();
      extraCleanup();
    },
  };
}

/** Starts the real app through the test harness with Playwright attached. */
export async function launch(options: AppOptions = {}): Promise<Running> {
  const ws = createWorkspace(options);
  const app = await electron.launch({
    args: [HARNESS, ...flags(ws)],
    env: environment(ws.config),
    cwd: LANE,
    timeout: 60_000,
  });
  return connect(app, ws);
}

/**
 * Starts the production entry (`dist/main.js`, no harness): the folder is shaped like the
 * installed app, with a package.json whose `main` is the bundle. The real stub supervisor runs.
 */
export async function launchProduction(
  options: {
    env?: Record<string, string>;
    /** `frontend` loads the real Angular build instead of the fixture page. */
    renderer?: 'fixture' | 'frontend';
    /** Reuse the user-data folder of a running instance (single-instance tests). */
    shareWith?: Workspace;
  } = {},
): Promise<Running> {
  const ws = createWorkspace({
    renderer: options.renderer ?? 'fixture',
    ...(options.shareWith ? { shareWith: options.shareWith } : {}),
  });
  copy(path.join(LANE, 'package.json'), path.join(ws.appPath, 'package.json'));
  copy(path.join(LANE, 'dist', 'main.js'), path.join(ws.appPath, 'dist', 'main.js'));
  const app = await electron.launch({
    args: [ws.appPath, ...flags(ws)],
    env: { ...environment(undefined), ...options.env },
    cwd: LANE,
    timeout: 60_000,
  });
  return connect(app, ws);
}

export interface Spawned {
  ws: Workspace;
  child: ChildProcess;
  /** Resolves with the exit code (null when killed by a signal). */
  exited: Promise<number | null>;
  output(): string;
  cleanup(): void;
}

/**
 * Starts the harness as a plain child process, without Playwright, for the cases where Electron
 * exits on its own (a second instance, a fatal error) before a debugger could attach.
 */
export function spawnHarness(options: AppOptions = {}): Spawned {
  const ws = createWorkspace(options);
  const child = spawn(ELECTRON_BINARY, [HARNESS, ...flags(ws)], {
    env: environment(ws.config),
    cwd: LANE,
    stdio: ['ignore', 'pipe', 'pipe'],
  });
  let output = '';
  child.stdout?.on('data', (chunk: Buffer) => (output += chunk.toString()));
  child.stderr?.on('data', (chunk: Buffer) => (output += chunk.toString()));
  const exited = new Promise<number | null>((resolve) => child.once('exit', (code) => resolve(code)));
  return {
    ws,
    child,
    exited,
    output: () => output,
    cleanup: () => {
      if (child.exitCode === null && child.signalCode === null) child.kill('SIGKILL');
      ws.cleanup();
    },
  };
}

/** Rejects when the process does not exit in time (a hang is a failure, not a timeout of the test). */
export async function exitWithin(exited: Promise<number | null>, ms: number): Promise<number | null> {
  return Promise.race([
    exited,
    sleep(ms).then(() => {
      throw new Error(`the process did not exit within ${ms} ms`);
    }),
  ]);
}

/** A second window with the production web preferences and a test-only preload (harness). */
export async function openProbe(
  running: Running,
  preload: 'probe-preload.cjs' | 'raw-ipc-preload.cjs',
  pageName = 'probe.html',
): Promise<Page> {
  const opened = running.app.waitForEvent('window');
  await running.app.evaluate(
    (_electron, args) => __shipcheck.openWindow(args.preload, args.url),
    { preload, url: `app://shipcheck/${pageName}` },
  );
  const page = await opened;
  await page.waitForLoadState('domcontentloaded');
  return page;
}

export { sleep };
