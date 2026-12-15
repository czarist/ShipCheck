import {
  API_VERSION,
  CHANNELS,
  DESKTOP_ERRORS,
  isWellFormedTag,
} from '../shared/ipc';
import type { BackendConnection, BackendStatus, IpcResult, ShipCheckDesktop } from '../shared/types';

/** The slice of Electron's `ipcRenderer` the preload uses. It is never exposed to the page. */
export interface IpcRendererLike {
  on(channel: string, listener: (event: unknown, ...args: any[]) => void): unknown;
  invoke(channel: string, ...args: unknown[]): Promise<unknown>;
}

function invalid(): Error {
  return new Error(DESKTOP_ERRORS.invalidArgument);
}

function requireListener(listener: unknown): void {
  if (typeof listener !== 'function') throw invalid();
}

/** Turns the envelope of an invoke channel into a value or an Error whose message is the code. */
function unwrap<T>(result: unknown): T {
  const envelope = result as IpcResult<T> | undefined;
  if (envelope && envelope.ok === true) return envelope.value;
  throw new Error(envelope && envelope.ok === false ? envelope.code : DESKTOP_ERRORS.forbiddenSender);
}

/**
 * Builds `window.shipcheckDesktop` (docs/desktop.md section 4.1): exactly eight members, frozen.
 * Each call goes to main on a fixed channel; no generic send or invoke is exposed. The only state
 * kept is the last backend status and the listener registrations.
 */
export function createApi(ipc: IpcRendererLike): ShipCheckDesktop {
  let last: BackendStatus | undefined;
  const statusListeners = new Set<(status: BackendStatus) => void>();
  const languageListeners = new Set<(locale: string) => void>();

  // A listener of the page that throws must not stop the other listeners.
  const call = <T>(listener: (value: T) => void, value: T): void => {
    try {
      listener(value);
    } catch {
      // The page's own error; nothing useful to do in the preload.
    }
  };

  ipc.on(CHANNELS.backendStatus, (_event, status: BackendStatus) => {
    // Main pushes the current status when the document is ready and again on every change, so the
    // same status can arrive twice (a change that landed while the page was loading). Not a change.
    if (last !== undefined && JSON.stringify(last) === JSON.stringify(status)) return;
    last = status;
    for (const listener of [...statusListeners]) call(listener, status);
  });
  ipc.on(CHANNELS.languageRequested, (_event, locale: string) => {
    for (const listener of [...languageListeners]) call(listener, locale);
  });

  const api: ShipCheckDesktop = {
    apiVersion: API_VERSION,

    onBackendStatus(listener) {
      requireListener(listener);
      let delivered = false;
      const wrapped = (status: BackendStatus): void => {
        delivered = true;
        call(listener, status);
      };
      statusListeners.add(wrapped);
      // The current status, once, asynchronously; a live event that arrives first wins.
      queueMicrotask(() => {
        if (!delivered && last !== undefined && statusListeners.has(wrapped)) wrapped(last);
      });
      return () => {
        statusListeners.delete(wrapped);
      };
    },

    async getBackendConnection(): Promise<BackendConnection> {
      return unwrap<BackendConnection>(await ipc.invoke(CHANNELS.getConnection));
    },

    async restartBackend(): Promise<void> {
      unwrap<null>(await ipc.invoke(CHANNELS.restartBackend));
    },

    async setLanguage(locale) {
      if (!isWellFormedTag(locale)) throw invalid();
      unwrap<null>(await ipc.invoke(CHANNELS.setLanguage, locale));
    },

    // No argument is forwarded: main owns every dialog option (section 8.5).
    async pickFolder(): Promise<string | null> {
      return unwrap<string | null>(await ipc.invoke(CHANNELS.pickFolder));
    },

    async pickFile(): Promise<string | null> {
      return unwrap<string | null>(await ipc.invoke(CHANNELS.pickFile));
    },

    onLanguageRequested(listener) {
      requireListener(listener);
      languageListeners.add(listener);
      return () => {
        languageListeners.delete(listener);
      };
    },
  };
  return Object.freeze(api);
}
