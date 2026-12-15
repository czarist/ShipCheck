import type { BrowserWindowLike, DialogLike } from './electron-like';
import { KEYS, type FatalReason } from './i18n/keys';
import { loadFatalText } from './i18n/bootstrap';
import type { Logger } from './log/logger';
import { APP_NAME } from './constants';

export interface AboutDeps {
  dialog: DialogLike;
  window: BrowserWindowLike | undefined;
  t(key: string, args?: Record<string, string>): string;
  /** The full four-part version from build-info.json. */
  version: string;
}

/** Help > About (section 8.4): native, modal to the window; text from the frontend locale files. */
export async function showAboutDialog(deps: AboutDeps): Promise<void> {
  const { t } = deps;
  await deps.dialog.showMessageBox(deps.window, {
    type: 'info',
    title: t(KEYS.aboutTitle),
    message: t(KEYS.aboutMessage, { version: deps.version }),
    detail: t(KEYS.aboutDetail),
    buttons: [t(KEYS.aboutClose)],
    noLink: true,
  });
}

export interface FatalDeps {
  dialog: DialogLike;
  window: BrowserWindowLike | undefined;
  /** False before the `ready` event: only the plain error box can be shown then. */
  ready: boolean;
  appPath: string;
  /** The tag last passed to setLanguage and resolved; `en` before any call. */
  tag: string;
  reason: FatalReason;
  logger: Logger;
}

/**
 * The fatal dialog (section 8.4): text from the desktop bootstrap catalogue, so it shows even
 * when the renderer or its locale folder is missing. If even that catalogue is unusable (a
 * damaged package) the last resort is the product name and the key of the message.
 */
export async function showFatalDialog(deps: FatalDeps): Promise<void> {
  const text = loadFatalText(deps.appPath, deps.tag, deps.reason);
  deps.logger.error('main', 'fatal error', { reason: deps.reason, tag: deps.tag });
  if (text === undefined) {
    deps.dialog.showErrorBox(APP_NAME, `dialog.fatal.${deps.reason}`);
    return;
  }
  if (!deps.ready) {
    deps.dialog.showErrorBox(text.title, text.message);
    return;
  }
  await deps.dialog.showMessageBox(deps.window, {
    type: 'error',
    title: text.title,
    message: text.message,
    buttons: [text.close],
    noLink: true,
  });
}
