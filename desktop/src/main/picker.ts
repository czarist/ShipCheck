import path from 'node:path';
import { DESKTOP_ERRORS } from '../shared/ipc';
import { PICK_PATH_MAX_CHARS } from './constants';
import type { BrowserWindowLike, DialogLike } from './electron-like';
import { KEYS } from './i18n/keys';
import type { Logger } from './log/logger';

// Folder and file pickers of docs/desktop.md section 8.5. This module never touches the file
// system: the path the system dialog returns is checked as a string and handed back unchanged.
// A unit test asserts that no file-system module is imported here.

export type PickKind = 'folder' | 'file';

/** A failure with the code the preload turns into the Error message (a DESKTOP_ERRORS value). */
export class PickError extends Error {
  constructor(readonly code: string) {
    super(code);
    this.name = 'PickError';
  }
}

export interface PickerDeps {
  dialog: DialogLike;
  /** The one app window, if it exists. */
  getWindow(): BrowserWindowLike | undefined;
  /** True once the shutdown ladder has started (6.1) or a fatal dialog has been shown (6.2). */
  isQuitting(): boolean;
  /** Text of the frontend locale files, in the language of the moment. */
  t(key: string): string;
  /** `app.getPath('home')`. */
  homeDir(): string;
  /** Selects the posix or the win32 rules for "absolute" and "parent folder". */
  platform: NodeJS.Platform;
  logger: Logger;
}

export interface Picker {
  pick(kind: PickKind): Promise<string | null>;
}

type FailureReason = 'invalid_path' | 'too_many' | 'dialog_error';

function pathApi(platform: NodeJS.Platform): path.PlatformPath {
  return platform === 'win32' ? path.win32 : path.posix;
}

/** A drive path (`C:\`, `C:/`) or a UNC path; a rooted path without a drive is not absolute here. */
function isAbsoluteFor(platform: NodeJS.Platform, candidate: string): boolean {
  if (!pathApi(platform).isAbsolute(candidate)) return false;
  return platform !== 'win32' || /^(?:[A-Za-z]:|[\\/]{2}[^\\/])/.test(candidate);
}

/** Unicode code points, the unit of the backend's `input.path` limit; an astral character counts once. */
function codePoints(text: string): number {
  // A string of more than twice the limit in UTF-16 units is too long whatever it holds.
  if (text.length > PICK_PATH_MAX_CHARS * 2) return text.length;
  return Array.from(text).length;
}

function checkPath(platform: NodeJS.Platform, entry: unknown): entry is string {
  return (
    typeof entry === 'string' &&
    entry.length >= 1 &&
    codePoints(entry) <= PICK_PATH_MAX_CHARS &&
    !entry.includes('\0') &&
    isAbsoluteFor(platform, entry)
  );
}

/**
 * What a failure may leave in the log: the class name only. A message or a stack of a dialog error
 * could quote the path, and nothing about the path is logged (section 8.5).
 */
export function errorClass(error: unknown): string {
  return error instanceof Error && /^[A-Za-z][A-Za-z0-9_]{0,63}$/.test(error.name) ? error.name : 'unknown';
}

export function createPicker(deps: PickerDeps): Picker {
  const { dialog, logger, platform } = deps;
  const paths = pathApi(platform);
  let open = false;
  // The folder of the last result, in memory for the run only (section 8.5).
  let lastDir: string | undefined;

  function failure(kind: PickKind, reason: FailureReason): PickError {
    logger.warn('main', 'pick failed', { kind, reason });
    return new PickError(DESKTOP_ERRORS.dialogFailed);
  }

  async function pick(kind: PickKind): Promise<string | null> {
    const window = deps.getWindow();
    if (deps.isQuitting() || window === undefined || window.isDestroyed()) {
      throw new PickError(DESKTOP_ERRORS.notApplicable);
    }
    if (open) throw new PickError(DESKTOP_ERRORS.busy);
    open = true;
    try {
      const t = deps.t;
      const defaultPath = lastDir ?? deps.homeDir();
      const options =
        kind === 'folder'
          ? {
              title: t(KEYS.pickFolderTitle),
              buttonLabel: t(KEYS.pickFolderSelect),
              defaultPath,
              properties: ['openDirectory', 'dontAddToRecent'] as string[],
            }
          : {
              title: t(KEYS.pickFileTitle),
              buttonLabel: t(KEYS.pickFileSelect),
              defaultPath,
              properties: ['openFile', 'dontAddToRecent'] as string[],
              filters: [{ name: t(KEYS.pickFileFilterZip), extensions: ['zip'] }],
            };

      let result;
      try {
        result = await dialog.showOpenDialog(window, options);
      } catch (error) {
        logger.debug('main', 'pick dialog error', { kind, error: errorClass(error) });
        throw failure(kind, 'dialog_error');
      }

      // A result that arrives after the ladder started is dropped (section 8.5).
      if (deps.isQuitting()) throw new PickError(DESKTOP_ERRORS.notApplicable);

      if (result === null || typeof result !== 'object' || typeof result.canceled !== 'boolean') {
        throw failure(kind, 'dialog_error');
      }
      const files: unknown = result.filePaths;
      if (result.canceled || (Array.isArray(files) && files.length === 0)) {
        logger.info('main', 'pick', { kind, result: 'cancelled' });
        return null;
      }
      if (!Array.isArray(files)) throw failure(kind, 'invalid_path');
      if (files.length > 1) throw failure(kind, 'too_many');
      const entry: unknown = files[0];
      if (!checkPath(platform, entry)) throw failure(kind, 'invalid_path');

      lastDir = paths.dirname(entry);
      logger.info('main', 'pick', { kind, result: 'selected' });
      return entry;
    } finally {
      open = false;
    }
  }

  return { pick };
}
