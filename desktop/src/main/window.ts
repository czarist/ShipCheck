import {
  BRAND_BACKGROUND,
  PARTITION,
  RENDERER_CRASH_LIMIT,
  RENDERER_CRASH_WINDOW_MS,
  WINDOW_DEFAULT,
  WINDOW_MIN,
} from './constants';
import type { BrowserWindowLike, ElectronLike } from './electron-like';

export interface WebPreferencesOptions {
  isPackaged: boolean;
  /** Absolute path of the single-file sandboxed preload. */
  preloadPath: string;
}

/** The `webPreferences` of the one window (docs/desktop.md section 5.4). */
export function buildWebPreferences(options: WebPreferencesOptions): Record<string, unknown> {
  return {
    partition: PARTITION,
    contextIsolation: true,
    nodeIntegration: false,
    sandbox: true,
    webSecurity: true,
    allowRunningInsecureContent: false,
    nodeIntegrationInWorker: false,
    nodeIntegrationInSubFrames: false,
    webviewTag: false,
    navigateOnDragDrop: false,
    spellcheck: false,
    devTools: !options.isPackaged,
    preload: options.preloadPath,
  };
}

/** Creates the window hidden; it is shown on `ready-to-show`. No tray, no second window. */
export function createMainWindow(
  electron: Pick<ElectronLike, 'BrowserWindow'>,
  options: WebPreferencesOptions,
): BrowserWindowLike {
  return new electron.BrowserWindow({
    width: WINDOW_DEFAULT.width,
    height: WINDOW_DEFAULT.height,
    minWidth: WINDOW_MIN.width,
    minHeight: WINDOW_MIN.height,
    show: false,
    backgroundColor: BRAND_BACKGROUND,
    autoHideMenuBar: false,
    webPreferences: buildWebPreferences(options),
  });
}

/**
 * Counts renderer crashes in a sliding window (section 6.2): each crash is reloaded once, and
 * reaching RENDERER_CRASH_LIMIT crashes inside RENDERER_CRASH_WINDOW_MS is fatal.
 */
export class CrashTracker {
  private readonly times: number[] = [];

  constructor(
    private readonly now: () => number = Date.now,
    private readonly limit: number = RENDERER_CRASH_LIMIT,
    private readonly windowMs: number = RENDERER_CRASH_WINDOW_MS,
  ) {}

  /** Records a crash; true when the limit is reached (the app must show the fatal dialog). */
  record(): boolean {
    const now = this.now();
    this.times.push(now);
    while (this.times.length > 0 && now - (this.times[0] as number) > this.windowMs) {
      this.times.shift();
    }
    return this.times.length >= this.limit;
  }
}
