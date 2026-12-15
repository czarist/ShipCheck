// Test-only entry of the Electron main process (bundled to dist-test/harness.cjs, never shipped).
//
// It runs the real start sequence (`run()` from src/main/app.ts) with the real Electron API, and
// substitutes only what a test cannot let happen for real:
//   - the supervisor (a scriptable FakeSupervisor; D2 owns the real one),
//   - `dialog` and `shell`, which record what they were asked instead of opening anything.
// Configuration arrives as JSON in SHIPCHECK_TEST_HARNESS. Every recorded call is also appended to
// a JSON-lines file, so a test can read it after the process has exited.
import * as electron from 'electron';
import * as fs from 'node:fs';
import * as path from 'node:path';
import { run, type AppHandle } from '../../src/main/app';
import { createSupervisor } from '../../src/main/backend/factory';
import type { Timings } from '../../src/main/backend/managed';
import { PARTITION } from '../../src/main/constants';
import { NotConfiguredSupervisor, type SupervisorContext } from '../../src/main/supervisor';
import type { ElectronLike } from '../../src/main/electron-like';
import { buildWebPreferences } from '../../src/main/window';
import type { BackendConnection, BackendStatus } from '../../src/shared/types';
import { FakeSupervisor } from '../support/fake-supervisor';

export interface HarnessConfig {
  /** The application folder the test assembled (locales, build-info.json, dist/preload.js, renderer). */
  appPath: string;
  isPackaged: boolean;
  platform?: NodeJS.Platform;
  env?: Record<string, string>;
  /**
   * `fake` is the scriptable supervisor; `stub` is the supervisor that starts nothing
   * (`backend.not_found`); `real` is the production factory (docs/desktop.md 2.1), driven by `env`.
   */
  supervisor: 'fake' | 'stub' | 'real';
  /** Only for `real`: the contract numbers a test shortens (never the production entry). */
  timings?: Partial<Timings>;
  /** `process.resourcesPath` of the app under test (the packaged layout, section 2.6). */
  resourcesPath?: string;
  status?: BackendStatus;
  connection?: BackendConnection;
  origin?: string;
  /** Every dialog and shell call is appended here as one JSON line. */
  recordFile: string;
}

export interface RecordedCall {
  kind: 'messageBox' | 'errorBox' | 'openExternal' | 'openPath' | 'openDialog';
  payload: unknown;
}

/** What the next `dialog.showOpenDialog` does: answer, never answer yet, or throw. */
export type OpenDialogScript =
  | { canceled: boolean; filePaths: unknown }
  | 'pending'
  | 'throw';

export interface OpenDialogControl {
  /** Consumed one per call; an empty queue answers "cancelled". */
  script: OpenDialogScript[];
  /** Answers of the calls that are still pending, oldest first. */
  waiting: Array<(result: { canceled: boolean; filePaths: unknown }) => void>;
}

export interface HarnessGlobals {
  supervisor: FakeSupervisor | undefined;
  /** The scripted answers of the recording `dialog.showOpenDialog` (section 8.5 tests). */
  openDialog: OpenDialogControl;
  /** Answers the oldest pending open dialog, as the user closing it would. */
  resolvePendingDialog(result: { canceled: boolean; filePaths: unknown }): void;
  handle: AppHandle | undefined;
  /** A hidden window with the production web preferences and a test preload; returns its id. */
  openWindow(preloadFile: string, url: string): Promise<number>;
  /** Loads a URL in a throw-away hidden window; resolves with the load error text, if any. */
  tryLoad(url: string): Promise<{ loaded: boolean; error: string | undefined }>;
  /**
   * `session.fetch` on the app's own session (`persist:shipcheck`): no window, no page, so no CSP
   * is involved. It shows what the egress allowlist alone says about a URL.
   */
  sessionFetch(
    url: string,
    headers?: Record<string, string>,
  ): Promise<{ ok: boolean; status: number | undefined; error: string | undefined }>;
}

declare global {
  // The harness state, read by tests through `electronApp.evaluate`.
  var __shipcheck: HarnessGlobals;
}

const config = JSON.parse(process.env['SHIPCHECK_TEST_HARNESS'] ?? '{}') as HarnessConfig;
const real = electron as unknown as ElectronLike;

function record(kind: RecordedCall['kind'], payload: unknown): void {
  fs.appendFileSync(config.recordFile, `${JSON.stringify({ kind, payload })}\n`);
}

const openDialog: OpenDialogControl = { script: [], waiting: [] };

const recording: ElectronLike = {
  app: real.app,
  protocol: real.protocol,
  session: real.session,
  BrowserWindow: real.BrowserWindow,
  Menu: real.Menu,
  ipcMain: real.ipcMain,
  dialog: {
    showOpenDialog: async (_window, options) => {
      record('openDialog', options);
      const next = openDialog.script.shift() ?? { canceled: true, filePaths: [] };
      if (next === 'throw') throw new Error('the dialog failed');
      if (next === 'pending') {
        return new Promise((resolve) => {
          openDialog.waiting.push(resolve as (result: { canceled: boolean; filePaths: unknown }) => void);
        });
      }
      return next as { canceled: boolean; filePaths: string[] };
    },
    showMessageBox: async (_window, options) => {
      record('messageBox', options);
      return { response: 0 };
    },
    showErrorBox: (title, content) => record('errorBox', { title, content }),
  },
  shell: {
    openExternal: async (url) => record('openExternal', url),
    openPath: async (target) => {
      record('openPath', target);
      return '';
    },
  },
};

const supervisor =
  config.supervisor === 'fake'
    ? new FakeSupervisor({
        ...(config.status ? { status: config.status } : {}),
        ...(config.connection ? { connection: config.connection } : {}),
        ...(config.origin ? { origin: config.origin } : {}),
      })
    : undefined;

const globals: HarnessGlobals = {
  supervisor,
  openDialog,
  resolvePendingDialog(result) {
    openDialog.waiting.shift()?.(result);
  },
  handle: undefined,
  async openWindow(preloadFile, url) {
    const window = new electron.BrowserWindow({
      show: false,
      webPreferences: buildWebPreferences({
        isPackaged: config.isPackaged,
        preloadPath: path.join(__dirname, preloadFile),
      }) as unknown as Electron.WebPreferences,
    });
    await window.loadURL(url);
    return window.webContents.id;
  },
  async tryLoad(url) {
    const window = new electron.BrowserWindow({
      show: false,
      webPreferences: buildWebPreferences({
        isPackaged: config.isPackaged,
        preloadPath: path.join(config.appPath, 'dist', 'preload.js'),
      }) as unknown as Electron.WebPreferences,
    });
    try {
      await window.loadURL(url);
      return { loaded: true, error: undefined };
    } catch (error) {
      return { loaded: false, error: String(error) };
    } finally {
      window.destroy();
    }
  },
  async sessionFetch(url, headers = {}) {
    try {
      const response = await electron.session.fromPartition(PARTITION).fetch(url, { headers });
      await response.arrayBuffer();
      return { ok: true, status: response.status, error: undefined };
    } catch (error) {
      return { ok: false, status: undefined, error: String(error) };
    }
  },
};
globalThis.__shipcheck = globals;

const createFor =
  config.supervisor === 'fake'
    ? { createSupervisor: () => supervisor as FakeSupervisor }
    : config.supervisor === 'stub'
      ? { createSupervisor: () => new NotConfiguredSupervisor() }
      : { createSupervisor: (context: SupervisorContext) => createSupervisor(context, { timings: config.timings ?? {} }) };

void run({
  electron: recording,
  appPath: config.appPath,
  ...(config.resourcesPath ? { resourcesPath: config.resourcesPath } : {}),
  isPackaged: config.isPackaged,
  env: config.env ?? {},
  platform: config.platform ?? process.platform,
  process,
  ...createFor,
}).then((handle) => {
  globals.handle = handle;
});
