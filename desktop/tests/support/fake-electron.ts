import { EventEmitter } from 'node:events';
import { dirname } from 'node:path';
import type {
  BrowserWindowLike,
  DialogLike,
  ElectronLike,
  FrameLike,
  IpcEventLike,
  IpcMainLike,
  MessageBoxOptionsLike,
  OpenDialogOptionsLike,
  OpenDialogResultLike,
  SessionLike,
  WebContentsLike,
  WindowOptions,
} from '../../src/main/electron-like';

/** Plain fakes of the Electron API slice in src/main/electron-like.ts, with recorders. */

export class FakeFrame implements FrameLike {
  readonly processId = 100;
  readonly routingId = 1;
  readonly parent: FrameLike | null = null;
  sent: Array<{ channel: string; args: unknown[] }> = [];
  throwOnSend = false;

  constructor(public url = 'app://shipcheck/index.html') {}

  send(channel: string, ...args: unknown[]): void {
    if (this.throwOnSend) throw new Error('Render frame was disposed');
    this.sent.push({ channel, args });
  }
}

export class FakeContents extends EventEmitter implements WebContentsLike {
  readonly id = 7;
  readonly mainFrame = new FakeFrame();
  destroyed = false;
  reloads = 0;
  windowOpenHandler: ((details: { url: string }) => { action: 'allow' | 'deny' }) | undefined;

  isDestroyed(): boolean {
    return this.destroyed;
  }

  reload(): void {
    this.reloads += 1;
  }

  setWindowOpenHandler(handler: (details: { url: string }) => { action: 'allow' | 'deny' }): void {
    this.windowOpenHandler = handler;
  }
}

export class FakeWindow extends EventEmitter implements BrowserWindowLike {
  readonly webContents = new FakeContents();
  loadedUrl: string | undefined;
  loadResult: Promise<void> = Promise.resolve();
  visible = false;
  hiddenCount = 0;
  focused = false;
  minimized = false;
  restored = false;
  destroyed = false;

  constructor(readonly options: WindowOptions) {
    super();
  }

  loadURL(url: string): Promise<void> {
    this.loadedUrl = url;
    return this.loadResult;
  }

  show(): void {
    this.visible = true;
  }

  hide(): void {
    this.visible = false;
    this.hiddenCount += 1;
  }

  focus(): void {
    this.focused = true;
  }

  restore(): void {
    this.restored = true;
    this.minimized = false;
  }

  isMinimized(): boolean {
    return this.minimized;
  }

  isDestroyed(): boolean {
    return this.destroyed;
  }
}

export class FakeSession implements SessionLike {
  protocolHandlers = new Map<string, (request: Request) => Response | Promise<Response>>();
  beforeRequest:
    | ((details: { url: string }, callback: (response: { cancel: boolean }) => void) => void)
    | undefined;
  permissionRequest:
    | ((webContents: unknown, permission: string, callback: (granted: boolean) => void) => void)
    | undefined;
  permissionCheck: ((webContents: unknown, permission: string) => boolean) | undefined;
  devicePermission: ((details: unknown) => boolean) | undefined;
  spellChecker: boolean | undefined;
  cacheCleared = 0;
  /** Order of the calls that matter for the start sequence. */
  calls: string[] = [];

  readonly protocol = {
    handle: (scheme: string, handler: (request: Request) => Response | Promise<Response>): void => {
      this.calls.push('protocol.handle');
      this.protocolHandlers.set(scheme, handler);
    },
  };

  readonly webRequest = {
    onBeforeRequest: (
      listener: (details: { url: string }, callback: (response: { cancel: boolean }) => void) => void,
    ): void => {
      this.beforeRequest = listener;
    },
  };

  setPermissionRequestHandler(
    handler: (webContents: unknown, permission: string, callback: (granted: boolean) => void) => void,
  ): void {
    this.permissionRequest = handler;
  }

  setPermissionCheckHandler(handler: (webContents: unknown, permission: string) => boolean): void {
    this.permissionCheck = handler;
  }

  setDevicePermissionHandler(handler: (details: unknown) => boolean): void {
    this.devicePermission = handler;
  }

  setSpellCheckerEnabled(enabled: boolean): void {
    this.spellChecker = enabled;
  }

  async clearCache(): Promise<void> {
    this.calls.push('clearCache');
    this.cacheCleared += 1;
  }
}

export class FakeApp extends EventEmitter {
  name = '';
  lock = true;
  exitCodes: number[] = [];
  quits = 0;
  paths: Record<string, string> = {};
  private resolveReady: () => void = () => undefined;
  private readonly readyPromise = new Promise<void>((resolve) => {
    this.resolveReady = resolve;
  });

  constructor(logsDir: string) {
    super();
    this.paths['logs'] = logsDir;
    this.paths['userData'] = dirname(logsDir);
    this.paths['home'] = '/home/fake';
  }

  setName(name: string): void {
    this.name = name;
  }

  requestSingleInstanceLock(): boolean {
    return this.lock;
  }

  exit(code = 0): void {
    this.exitCodes.push(code);
  }

  quit(): void {
    this.quits += 1;
  }

  whenReady(): Promise<void> {
    return this.readyPromise;
  }

  getPath(name: string): string {
    const value = this.paths[name];
    if (value === undefined) throw new Error(`no fake path for ${name}`);
    return value;
  }

  /** Fires the `ready` moment. */
  makeReady(): void {
    this.resolveReady();
  }
}

export class FakeIpcMain implements IpcMainLike {
  handlers = new Map<string, (event: IpcEventLike, ...args: unknown[]) => unknown>();
  removed: string[] = [];

  handle(channel: string, listener: (event: IpcEventLike, ...args: unknown[]) => unknown): void {
    this.handlers.set(channel, listener);
  }

  removeHandler(channel: string): void {
    this.removed.push(channel);
    this.handlers.delete(channel);
  }

  async invoke(channel: string, event: IpcEventLike, ...args: unknown[]): Promise<unknown> {
    const handler = this.handlers.get(channel);
    if (handler === undefined) throw new Error(`no handler for ${channel}`);
    return handler(event, ...args);
  }
}

export class FakeDialog implements DialogLike {
  messageBoxes: Array<{ window: BrowserWindowLike | undefined; options: MessageBoxOptionsLike }> = [];
  errorBoxes: Array<{ title: string; content: string }> = [];
  failMessageBox = false;
  openDialogs: Array<{ window: BrowserWindowLike; options: OpenDialogOptionsLike }> = [];
  /** Consumed one per call; an empty queue answers "cancelled". A function answers later. */
  openScript: Array<
    OpenDialogResultLike | Error | ((resolve: (result: OpenDialogResultLike) => void) => void)
  > = [];

  async showOpenDialog(
    window: BrowserWindowLike,
    options: OpenDialogOptionsLike,
  ): Promise<OpenDialogResultLike> {
    this.openDialogs.push({ window, options });
    const next = this.openScript.shift() ?? { canceled: true, filePaths: [] };
    if (next instanceof Error) throw next;
    if (typeof next === 'function') {
      return new Promise<OpenDialogResultLike>((resolve) => next(resolve));
    }
    return next;
  }

  /** When set, a message box stays open until this promise settles (a fatal dialog the user has not closed). */
  messageBoxHold: Promise<void> | undefined;

  async showMessageBox(
    window: BrowserWindowLike | undefined,
    options: MessageBoxOptionsLike,
  ): Promise<unknown> {
    if (this.failMessageBox) throw new Error('dialog failed');
    await this.messageBoxHold;
    this.messageBoxes.push({ window, options });
    return { response: 0 };
  }

  showErrorBox(title: string, content: string): void {
    this.errorBoxes.push({ title, content });
  }
}

export interface FakeElectron {
  electron: ElectronLike;
  app: FakeApp;
  ipcMain: FakeIpcMain;
  dialog: FakeDialog;
  windows: FakeWindow[];
  /** The `persist:shipcheck` session and the default one. */
  partitionSession: FakeSession;
  defaultSession: FakeSession;
  partitions: string[];
  privilegedSchemes: Array<{ scheme: string; privileges: Record<string, boolean> }>;
  menus: unknown[][];
  externalOpened: string[];
  pathsOpened: string[];
  openPathResult: { value: string };
}

/** A complete fake ElectronLike; `logsDir` is what `app.getPath('logs')` returns. */
export function createFakeElectron(logsDir: string): FakeElectron {
  const app = new FakeApp(logsDir);
  const ipcMain = new FakeIpcMain();
  const dialog = new FakeDialog();
  const windows: FakeWindow[] = [];
  const partitionSession = new FakeSession();
  const defaultSession = new FakeSession();
  const partitions: string[] = [];
  const privilegedSchemes: Array<{ scheme: string; privileges: Record<string, boolean> }> = [];
  const menus: unknown[][] = [];
  const externalOpened: string[] = [];
  const pathsOpened: string[] = [];
  const openPathResult = { value: '' };

  class FakeBrowserWindow extends FakeWindow {
    constructor(options: WindowOptions) {
      super(options);
      windows.push(this);
    }
  }

  const electron: ElectronLike = {
    app,
    protocol: {
      registerSchemesAsPrivileged: (schemes) => {
        privilegedSchemes.push(...schemes);
      },
    },
    session: {
      fromPartition: (partition: string) => {
        partitions.push(partition);
        return partitionSession;
      },
      defaultSession,
    },
    BrowserWindow: FakeBrowserWindow,
    Menu: {
      buildFromTemplate: (template: unknown[]) => ({ template }),
      setApplicationMenu: (menu: unknown) => {
        menus.push((menu as { template: unknown[] }).template);
      },
    },
    ipcMain,
    dialog,
    shell: {
      openExternal: async (url: string) => {
        externalOpened.push(url);
      },
      openPath: async (path: string) => {
        pathsOpened.push(path);
        return openPathResult.value;
      },
    },
  };

  return {
    electron,
    app,
    ipcMain,
    dialog,
    windows,
    partitionSession,
    defaultSession,
    partitions,
    privilegedSchemes,
    menus,
    externalOpened,
    pathsOpened,
    openPathResult,
  };
}

/** An IPC event as the app window's main frame would send it. */
export function trustedEvent(contents: FakeContents): IpcEventLike {
  return { sender: { id: contents.id }, senderFrame: contents.mainFrame };
}
