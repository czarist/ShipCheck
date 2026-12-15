import { APP_HOST, APP_SCHEME, URL_MAX_CHARS } from './constants';
import type { EventLike, ShellLike, WebContentsLike } from './electron-like';
import { stripUrl, type Logger } from './log/logger';

/** True for a URL under `app://shipcheck` without user info (the only origin the app loads). */
export function isAppUrl(raw: string): boolean {
  try {
    const url = new URL(raw);
    return (
      url.protocol === `${APP_SCHEME}:` &&
      url.host === APP_HOST &&
      url.username === '' &&
      url.password === ''
    );
  } catch {
    return false;
  }
}

export interface ExternalDeps {
  shell: ShellLike;
  logger: Logger;
}

/**
 * Opens a link in the system browser (section 5.5): `https:` only, no user info, at most
 * URL_MAX_CHARS characters. Everything else is refused and logged (without query string).
 * Also serves the Help menu. Returns whether the browser was asked to open it.
 */
export async function openExternalSafely(url: unknown, deps: ExternalDeps): Promise<boolean> {
  if (typeof url !== 'string' || url.length > URL_MAX_CHARS) {
    deps.logger.warn('main', 'external link refused: not a usable string');
    return false;
  }
  let parsed: URL;
  try {
    parsed = new URL(url);
  } catch {
    deps.logger.warn('main', 'external link refused: not a URL');
    return false;
  }
  if (parsed.protocol !== 'https:' || parsed.username !== '' || parsed.password !== '') {
    deps.logger.warn('main', 'external link refused', { url: stripUrl(url) });
    return false;
  }
  try {
    await deps.shell.openExternal(parsed.href);
    return true;
  } catch (error) {
    deps.logger.warn('main', 'external link failed', { url: stripUrl(url), error: String(error) });
    return false;
  }
}

/** Navigation event of Electron: `details.url` is the target (the legacy second argument is not used). */
interface NavigationEvent extends EventLike {
  url: string;
}

/**
 * Hardening applied to every webContents (section 5.5): navigation and redirects away from
 * `app://shipcheck` are cancelled, `<webview>` is refused, and `window.open` is always denied
 * (an `https:` target goes to the system browser through openExternalSafely).
 */
export function attachContentsHardening(contents: WebContentsLike, deps: ExternalDeps): void {
  const guard = (event: NavigationEvent): void => {
    if (!isAppUrl(event.url)) {
      event.preventDefault();
      deps.logger.warn('main', 'navigation blocked', { url: stripUrl(event.url) });
    }
  };
  contents.on('will-navigate', guard);
  contents.on('will-redirect', guard);
  contents.on('will-frame-navigate', guard);
  contents.on('will-attach-webview', (event: EventLike) => {
    event.preventDefault();
    deps.logger.warn('main', 'webview refused');
  });
  contents.setWindowOpenHandler(({ url }) => {
    if (/^https:/i.test(url)) {
      void openExternalSafely(url, deps);
    } else {
      deps.logger.warn('main', 'window.open dropped', { url: stripUrl(url) });
    }
    return { action: 'deny' };
  });
}
