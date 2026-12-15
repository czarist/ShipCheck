// The narrow slice of the Electron API that the main-process code uses. Type-only file.
// The code depends on these shapes, not on `electron` itself, so every module is unit-tested
// with plain fakes under Node. index.ts casts the real `electron` module to ElectronLike once.

// Electron overloads `on` per event name; `any` keeps these shapes assignable by structure.
export type Listener = (...args: any[]) => void;

export interface EventLike {
  preventDefault(): void;
}

export interface FrameLike {
  readonly url: string;
  readonly processId: number;
  readonly routingId: number;
  readonly parent: FrameLike | null;
  send(channel: string, ...args: unknown[]): void;
}

export interface WebContentsLike {
  readonly id: number;
  readonly mainFrame: FrameLike;
  isDestroyed(): boolean;
  on(event: string, listener: Listener): unknown;
  reload(): void;
  setWindowOpenHandler(
    handler: (details: { url: string }) => { action: 'allow' | 'deny' },
  ): void;
}

export interface WindowOptions {
  width: number;
  height: number;
  minWidth: number;
  minHeight: number;
  show: boolean;
  backgroundColor: string;
  autoHideMenuBar: boolean;
  webPreferences: Record<string, unknown>;
}

export interface BrowserWindowLike {
  readonly webContents: WebContentsLike;
  loadURL(url: string): Promise<void>;
  show(): void;
  hide(): void;
  focus(): void;
  restore(): void;
  isMinimized(): boolean;
  isDestroyed(): boolean;
  on(event: string, listener: Listener): unknown;
}

export interface SessionLike {
  readonly protocol: {
    handle(scheme: string, handler: (request: Request) => Response | Promise<Response>): void;
  };
  readonly webRequest: {
    onBeforeRequest(
      listener: (details: { url: string }, callback: (response: { cancel: boolean }) => void) => void,
    ): void;
  };
  setPermissionRequestHandler(
    handler: (webContents: unknown, permission: string, callback: (granted: boolean) => void) => void,
  ): void;
  setPermissionCheckHandler(handler: (webContents: unknown, permission: string) => boolean): void;
  setDevicePermissionHandler(handler: (details: unknown) => boolean): void;
  setSpellCheckerEnabled(enabled: boolean): void;
  clearCache(): Promise<void>;
}

export interface AppLike {
  setName(name: string): void;
  requestSingleInstanceLock(): boolean;
  exit(exitCode?: number): void;
  quit(): void;
  whenReady(): Promise<void>;
  getPath(name: string): string;
  on(event: string, listener: Listener): unknown;
}

export interface IpcEventLike {
  readonly sender: { readonly id: number };
  readonly senderFrame: FrameLike | null;
}

export interface IpcMainLike {
  handle(channel: string, listener: (event: IpcEventLike, ...args: unknown[]) => unknown): void;
  removeHandler(channel: string): void;
}

export interface MessageBoxOptionsLike {
  type: 'info' | 'error';
  title: string;
  message: string;
  detail?: string;
  buttons: string[];
  noLink: boolean;
}

/** The options main passes to the open dialog (docs/desktop.md section 8.5), nothing else. */
export interface OpenDialogOptionsLike {
  title: string;
  buttonLabel: string;
  defaultPath: string;
  properties: string[];
  filters?: Array<{ name: string; extensions: string[] }>;
}

export interface OpenDialogResultLike {
  canceled: boolean;
  filePaths: string[];
}

export interface DialogLike {
  showOpenDialog(
    window: BrowserWindowLike,
    options: OpenDialogOptionsLike,
  ): Promise<OpenDialogResultLike>;
  showMessageBox(
    window: BrowserWindowLike | undefined,
    options: MessageBoxOptionsLike,
  ): Promise<unknown>;
  showErrorBox(title: string, content: string): void;
}

export interface ShellLike {
  openExternal(url: string): Promise<void>;
  openPath(path: string): Promise<string>;
}

export interface MenuLike {
  buildFromTemplate(template: unknown[]): unknown;
  setApplicationMenu(menu: unknown): void;
}

export interface ProtocolLike {
  registerSchemesAsPrivileged(
    schemes: Array<{ scheme: string; privileges: Record<string, boolean> }>,
  ): void;
}

export interface ElectronLike {
  readonly app: AppLike;
  readonly protocol: ProtocolLike;
  readonly session: {
    fromPartition(partition: string): SessionLike;
    readonly defaultSession: SessionLike;
  };
  readonly BrowserWindow: new (options: WindowOptions) => BrowserWindowLike;
  readonly Menu: MenuLike;
  readonly ipcMain: IpcMainLike;
  readonly dialog: DialogLike;
  readonly shell: ShellLike;
}

/** The slice of Node's `process` used for fatal-error and signal handling. */
export interface ProcessLike {
  on(event: string, listener: Listener): unknown;
}
