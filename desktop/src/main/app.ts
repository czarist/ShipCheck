import { randomBytes as nodeRandomBytes } from 'node:crypto';
import * as fs from 'node:fs';
import * as path from 'node:path';
import { readVersion } from './build-info';
import { APP_ENTRY_URL, APP_NAME, APP_SCHEME, PARTITION, SCHEME_PRIVILEGES } from './constants';
import { showAboutDialog, showFatalDialog } from './dialogs';
import type {
  BrowserWindowLike,
  ElectronLike,
  EventLike,
  ProcessLike,
} from './electron-like';
import type { FatalReason } from './i18n/keys';
import { Localizer, RendererUnusableError } from './i18n/localizer';
import { registerIpc, type Ipc } from './ipc';
import { createPicker } from './picker';
import { createLogger, describeError, parseLogLevel, stripUrl, type Logger } from './log/logger';
import { RotatingLogFile } from './log/rotating-file';
import { buildMenuTemplate } from './menu';
import { attachContentsHardening } from './navigation';
import { createAppHandler } from './protocol';
import { hardenSession } from './session-hardening';
import { createSupervisor as createDefaultSupervisor } from './backend/factory';
import type { BackendSupervisor, SupervisorContext } from './supervisor';
import { CrashTracker, createMainWindow } from './window';

export type { SupervisorContext } from './supervisor';

/** Chromium's net error for an aborted load (a superseded navigation); not a missing renderer. */
const ERR_ABORTED = -3;

export interface RunOptions {
  electron: ElectronLike;
  /** `app.getAppPath()`: holds `dist/preload.js`, `locales/`, `build-info.json` and `renderer/`. */
  appPath: string;
  /** `process.resourcesPath`: holds `backend/` when packaged; default the folder of `appPath`. */
  resourcesPath?: string;
  /** `app.isPackaged`; a parameter so both branches are testable in the Linux container. */
  isPackaged: boolean;
  env: Readonly<Record<string, string | undefined>>;
  platform: NodeJS.Platform;
  process: ProcessLike;
  /** Tests pass their own; the default picks the supervisor of the configured mode (section 2.1). */
  createSupervisor?: (context: SupervisorContext) => BackendSupervisor;
  randomBytes?: (size: number) => Uint8Array;
}

export interface AppHandle {
  readonly logger: Logger;
  readonly supervisor: BackendSupervisor;
  /** Resolves when start-up has finished (the window was created, or a fatal error was handled). */
  readonly ready: Promise<void>;
  /** The stop ladder (section 6.1); runs once, later calls are ignored. */
  shutdown(reason: string, exitCode?: number): Promise<void>;
  getWindow(): BrowserWindowLike | undefined;
  getLocalizer(): Localizer | undefined;
}

/** Signals that start the stop ladder: Linux SIGINT and SIGTERM, Windows SIGINT and SIGBREAK. */
export function signalsFor(platform: NodeJS.Platform): string[] {
  return platform === 'win32' ? ['SIGINT', 'SIGBREAK'] : ['SIGINT', 'SIGTERM'];
}

/** `<appPath>/renderer`, or SHIPCHECK_DESKTOP_RENDERER_DIR in an unpackaged run (section 5.2). */
export function resolveRendererDir(
  appPath: string,
  isPackaged: boolean,
  env: Readonly<Record<string, string | undefined>>,
): string {
  const override = isPackaged ? undefined : env.SHIPCHECK_DESKTOP_RENDERER_DIR;
  return path.resolve(override ? override : path.join(appPath, 'renderer'));
}

/**
 * The start sequence of docs/desktop.md section 2.2, steps 1 to 8, with the supervisor behind a
 * seam (`supervisor.prepare()` is step 3, `supervisor.start()` step 5). Everything the Electron API
 * provides comes in through `options.electron`.
 */
export async function run(options: RunOptions): Promise<AppHandle | undefined> {
  const { electron, appPath, isPackaged, env, platform } = options;
  const { app } = electron;
  const randomBytes = options.randomBytes ?? ((size: number) => nodeRandomBytes(size));

  // Step 1, before `ready`: the app name, the privileged scheme, the single-instance lock.
  app.setName(APP_NAME);
  electron.protocol.registerSchemesAsPrivileged([
    { scheme: APP_SCHEME, privileges: { ...SCHEME_PRIVILEGES } },
  ]);
  if (!app.requestSingleInstanceLock()) {
    app.exit(0);
    return undefined;
  }

  const logger = createLogger({
    sink: new RotatingLogFile(path.join(app.getPath('logs'), 'desktop.log')),
    level: parseLogLevel(env.SHIPCHECK_DESKTOP_LOG_LEVEL),
    mirror: isPackaged ? undefined : (line) => console.log(line),
  });
  const supervisor = (options.createSupervisor ?? createDefaultSupervisor)({
    logger,
    env,
    isPackaged,
    platform,
    resourcesPath: options.resourcesPath ?? path.dirname(appPath),
    userDataDir: app.getPath('userData'),
    logsDir: app.getPath('logs'),
  });

  let mainWindow: BrowserWindowLike | undefined;
  let localizer: Localizer | undefined;
  let ipc: Ipc | undefined;
  let ready = false;
  let shuttingDown = false;
  let fatalShown = false;
  let version = '';

  async function shutdown(reason: string, exitCode = 0): Promise<void> {
    if (shuttingDown) return;
    shuttingDown = true;
    logger.info('main', 'shutting down', { reason, exitCode });
    try {
      if (mainWindow && !mainWindow.isDestroyed()) mainWindow.hide();
      await supervisor.stop(reason);
    } catch (error) {
      logger.error('main', 'stop failed', { error: describeError(error) });
    }
    app.exit(exitCode);
  }

  async function fatal(reason: FatalReason): Promise<void> {
    if (fatalShown) return;
    fatalShown = true;
    try {
      await showFatalDialog({
        dialog: electron.dialog,
        window: mainWindow && !mainWindow.isDestroyed() ? mainWindow : undefined,
        ready,
        appPath,
        tag: localizer?.tag ?? 'en',
        reason,
        logger,
      });
    } catch (error) {
      logger.error('main', 'fatal dialog failed', { error: describeError(error) });
    }
    await shutdown(`fatal:${reason}`, 1);
  }

  function rebuildMenu(): void {
    const active = localizer;
    if (active === undefined) return;
    const template = buildMenuTemplate({
      t: (key) => active.t(key),
      locales: active.locales,
      activeTag: active.tag,
      isPackaged,
      actions: {
        about: () => {
          void showAboutDialog({
            dialog: electron.dialog,
            window: mainWindow,
            t: (key, args) => active.t(key, args),
            version,
          }).catch((error: unknown) => logger.error('menu', 'about failed', { error: describeError(error) }));
        },
        openLogs: () => {
          void electron.shell.openPath(app.getPath('logs')).then((problem) => {
            if (problem !== '') logger.warn('menu', 'open logs failed', { problem });
          });
        },
        requestLanguage: (tag) => {
          ipc?.sendLanguageRequested(tag);
          // A click flips the radio item by itself; the check must follow setLanguage only.
          setImmediate(rebuildMenu);
        },
      },
    });
    electron.Menu.setApplicationMenu(electron.Menu.buildFromTemplate(template));
  }

  function setLanguage(tag: string): void {
    const resolved = localizer?.setLanguage(tag);
    logger.debug('menu', 'language set', { requested: tag, resolved });
    rebuildMenu();
  }

  options.process.on('uncaughtException', (error: unknown) => {
    logger.error('main', 'uncaught exception', { error: describeError(error) });
    void fatal('unexpected');
  });
  options.process.on('unhandledRejection', (reason: unknown) => {
    logger.error('main', 'unhandled rejection', { reason: describeError(reason) });
  });
  for (const signal of signalsFor(platform)) {
    options.process.on(signal, () => {
      void shutdown(`signal:${signal}`);
    });
  }

  app.on('second-instance', () => {
    if (mainWindow === undefined || mainWindow.isDestroyed()) return;
    if (mainWindow.isMinimized()) mainWindow.restore();
    mainWindow.show();
    mainWindow.focus();
  });
  app.on('window-all-closed', () => {
    void shutdown('window-all-closed');
  });
  app.on('before-quit', (event: EventLike) => {
    // A second trigger during the ladder is ignored (section 6.1): letting it through would quit
    // the app before the kill step and could leave the backend behind. `app.exit()` ends the run.
    event.preventDefault();
    if (!shuttingDown) void shutdown('quit');
  });
  app.on('web-contents-created', (_event: unknown, contents: Parameters<typeof attachContentsHardening>[0]) => {
    attachContentsHardening(contents, { shell: electron.shell, logger });
  });

  async function start(): Promise<void> {
    try {
      await app.whenReady();
      ready = true;
      version = readVersion(appPath, logger);
      logger.info('main', 'start', { version, mode: supervisor.mode, platform, packaged: isPackaged });

      // Step 2: the frontend locale manifest and en.json, the session, the protocol, the menu.
      const rendererDir = resolveRendererDir(appPath, isPackaged, env);
      try {
        localizer = Localizer.load(rendererDir, logger);
        if (!fs.existsSync(path.join(rendererDir, 'index.html'))) {
          throw new RendererUnusableError('index.html is missing');
        }
      } catch (error) {
        if (!(error instanceof RendererUnusableError)) throw error;
        logger.error('main', 'the frontend build is unusable', { rendererDir, reason: error.message });
        await fatal('renderer_missing');
        return;
      }

      const session = electron.session.fromPartition(PARTITION);
      const hardening = { getBackendOrigin: () => supervisor.getOrigin(), isPackaged, logger };
      hardenSession(session, hardening);
      hardenSession(electron.session.defaultSession, hardening);
      session.protocol.handle(
        APP_SCHEME,
        createAppHandler({
          rendererRoot: rendererDir,
          getBackendOrigin: () => supervisor.getOrigin(),
          randomBytes,
          logger,
        }),
      );
      await session.clearCache();
      rebuildMenu();

      // Step 3: the token, the port and so the backend origin, before the window exists, so the CSP
      // of the first document already names it (section 5.3).
      await supervisor.prepare();

      // Step 4: IPC, then the window, created hidden, loading the packaged page.
      ipc = registerIpc({
        ipcMain: electron.ipcMain,
        getContents: () =>
          mainWindow && !mainWindow.isDestroyed() ? mainWindow.webContents : undefined,
        supervisor,
        setLanguage,
        picker: createPicker({
          dialog: electron.dialog,
          getWindow: () => mainWindow,
          isQuitting: () => shuttingDown || fatalShown,
          t: (key) => localizer?.t(key) ?? key,
          homeDir: () => app.getPath('home'),
          platform,
          logger,
        }),
        logger,
      });
      const win = createMainWindow(electron, {
        isPackaged,
        preloadPath: path.join(appPath, 'dist', 'preload.js'),
      });
      mainWindow = win;
      const crashes = new CrashTracker();
      win.on('ready-to-show', () => win.show());
      win.on('closed', () => {
        mainWindow = undefined;
      });
      if (platform === 'win32') {
        win.on('session-end', () => {
          void shutdown('session-end');
        });
      }
      win.webContents.on('dom-ready', () => ipc?.sendStatus(supervisor.getStatus()));
      win.webContents.on(
        'did-fail-load',
        (_event: unknown, errorCode: number, _description: string, url: string, isMainFrame: boolean) => {
          if (!isMainFrame || errorCode === ERR_ABORTED) return;
          logger.error('main', 'the window could not load the page', { errorCode, url: stripUrl(url) });
          void fatal('renderer_missing');
        },
      );
      win.webContents.on('render-process-gone', (_event: unknown, details: { reason?: string }) => {
        logger.error('main', 'renderer process gone', { reason: details.reason });
        if (crashes.record()) void fatal('renderer_crashed');
        else win.webContents.reload();
      });
      supervisor.onStatus((status) => {
        logger.info('supervisor', 'status', {
          state: status.state,
          code: status.state === 'failed' ? status.code : undefined,
        });
        ipc?.sendStatus(status);
      });
      supervisor.onOriginChange(() => {
        logger.info('supervisor', 'backend origin changed, reloading the window');
        win.webContents.reload();
      });

      void win
        .loadURL(APP_ENTRY_URL)
        .catch((error: unknown) => logger.debug('main', 'loadURL rejected', { error: describeError(error) }));
      await supervisor.start();
    } catch (error) {
      logger.error('main', 'start-up failed', { error: describeError(error) });
      await fatal('unexpected');
    }
  }

  return {
    logger,
    supervisor,
    ready: start(),
    shutdown,
    getWindow: () => mainWindow,
    getLocalizer: () => localizer,
  };
}
