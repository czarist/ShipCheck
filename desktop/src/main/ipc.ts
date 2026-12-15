import { CHANNELS, DESKTOP_ERRORS, INVOKE_CHANNELS, isWellFormedTag } from '../shared/ipc';
import type { BackendStatus, IpcResult } from '../shared/types';
import type { IpcEventLike, IpcMainLike, WebContentsLike } from './electron-like';
import { describeError, stripUrl, type Logger } from './log/logger';
import { isAppUrl } from './navigation';
import { errorClass, PickError, type PickKind, type Picker } from './picker';
import type { BackendSupervisor } from './supervisor';

export interface IpcDeps {
  ipcMain: IpcMainLike;
  /** The webContents of the one app window, if it exists. */
  getContents(): WebContentsLike | undefined;
  supervisor: BackendSupervisor;
  /** Resolves a well-formed tag, switches menus and dialogs, rebuilds the menu. */
  setLanguage(tag: string): void;
  /** The folder and file pickers (section 8.5). */
  picker: Picker;
  logger: Logger;
}

export interface Ipc {
  /** Sends the current backend status to the renderer (main frame only). */
  sendStatus(status: BackendStatus): void;
  /** Asks the renderer to run its language pick flow with this tag. */
  sendLanguageRequested(tag: string): void;
  dispose(): void;
}

const ok = <T>(value: T): IpcResult<T> => ({ ok: true, value });
const fail = (code: string): IpcResult<never> => ({ ok: false, code });

/**
 * IPC of docs/desktop.md section 4.3. Every handler checks that the sender is the main frame of
 * the app window and that its URL is under `app://shipcheck`; anything else is
 * `desktop.forbidden_sender` (and a warning in the log). Results travel as envelopes so the
 * preload can reject with exactly the code as the Error message.
 */
export function registerIpc(deps: IpcDeps): Ipc {
  const { ipcMain, supervisor, logger } = deps;

  function trusted(event: IpcEventLike, channel: string): boolean {
    const contents = deps.getContents();
    const frame = event.senderFrame;
    const good =
      contents !== undefined &&
      !contents.isDestroyed() &&
      event.sender.id === contents.id &&
      frame !== null &&
      frame.parent === null &&
      frame.processId === contents.mainFrame.processId &&
      frame.routingId === contents.mainFrame.routingId &&
      isAppUrl(frame.url);
    if (!good) {
      logger.warn('main', 'IPC from an untrusted sender', {
        channel,
        url: frame === null ? 'none' : stripUrl(frame.url),
      });
    }
    return good;
  }

  function send(channel: string, payload: unknown): void {
    const contents = deps.getContents();
    if (contents === undefined || contents.isDestroyed()) return;
    try {
      contents.mainFrame.send(channel, payload);
    } catch (error) {
      logger.debug('main', 'send to renderer failed', { channel, error: describeError(error) });
    }
  }

  ipcMain.handle(CHANNELS.getConnection, (event) => {
    if (!trusted(event, CHANNELS.getConnection)) return fail(DESKTOP_ERRORS.forbiddenSender);
    const connection = supervisor.getConnection();
    if (supervisor.getStatus().state !== 'ready' || connection === undefined) {
      return fail(DESKTOP_ERRORS.notReady);
    }
    return ok({ baseUrl: connection.baseUrl, token: connection.token });
  });

  ipcMain.handle(CHANNELS.restartBackend, async (event) => {
    if (!trusted(event, CHANNELS.restartBackend)) return fail(DESKTOP_ERRORS.forbiddenSender);
    if (supervisor.getStatus().state !== 'failed') return fail(DESKTOP_ERRORS.notApplicable);
    await supervisor.restart();
    return ok(null);
  });

  ipcMain.handle(CHANNELS.setLanguage, (event, locale) => {
    if (!trusted(event, CHANNELS.setLanguage)) return fail(DESKTOP_ERRORS.forbiddenSender);
    if (!isWellFormedTag(locale)) return fail(DESKTOP_ERRORS.invalidArgument);
    deps.setLanguage(locale);
    return ok(null);
  });

  // The pickers take no argument: whatever the page sends is ignored (section 4.3, 8.5).
  async function runPick(kind: PickKind): Promise<IpcResult<string | null>> {
    try {
      return ok(await deps.picker.pick(kind));
    } catch (error) {
      if (error instanceof PickError) return fail(error.code);
      logger.warn('main', 'pick failed', { kind, reason: 'dialog_error', error: errorClass(error) });
      return fail(DESKTOP_ERRORS.dialogFailed);
    }
  }

  ipcMain.handle(CHANNELS.pickFolder, (event) => {
    if (!trusted(event, CHANNELS.pickFolder)) return fail(DESKTOP_ERRORS.forbiddenSender);
    return runPick('folder');
  });

  ipcMain.handle(CHANNELS.pickFile, (event) => {
    if (!trusted(event, CHANNELS.pickFile)) return fail(DESKTOP_ERRORS.forbiddenSender);
    return runPick('file');
  });

  return {
    sendStatus: (status) => send(CHANNELS.backendStatus, status),
    sendLanguageRequested: (tag) => send(CHANNELS.languageRequested, tag),
    dispose: () => {
      for (const channel of INVOKE_CHANNELS) ipcMain.removeHandler(channel);
    },
  };
}
