// Types of the preload API (docs/desktop.md section 4.1). Type-only file: nothing here runs.

export type BackendParams = Record<string, string | number | boolean>;

export type BackendStatus =
  | { state: 'starting' }
  | { state: 'ready' }
  | { state: 'restarting'; attempt: number }
  | { state: 'failed'; code: string; params: BackendParams }
  | { state: 'stopping' };

export interface BackendConnection {
  /** 'http://127.0.0.1:<port>/api/v1' */
  readonly baseUrl: string;
  /** 43 characters; send as 'Authorization: Bearer <token>' to baseUrl only. */
  readonly token: string;
}

export interface ShipCheckDesktop {
  /** Version of this preload API (not of the REST contract). */
  readonly apiVersion: 1;
  /** Calls the listener once, asynchronously, with the current status, then on every change. */
  onBackendStatus(listener: (status: BackendStatus) => void): () => void;
  /** Resolves only in the 'ready' state; otherwise rejects with Error('desktop.not_ready'). */
  getBackendConnection(): Promise<BackendConnection>;
  /** Only valid in 'failed'; otherwise rejects with Error('desktop.not_applicable'). */
  restartBackend(): Promise<void>;
  /** Called on every change of the frontend's active language. */
  setLanguage(locale: string): Promise<void>;
  /** Called when the user clicks a language in the Language menu. */
  onLanguageRequested(listener: (locale: string) => void): () => void;
  /**
   * Opens the system folder chooser (docs/desktop.md 8.5). Resolves the chosen path exactly as the
   * system gave it, or null when cancelled. Rejects Error('desktop.busy') while a chooser is open,
   * 'desktop.not_applicable' while the app is quitting, 'desktop.dialog_failed' on a bad result.
   */
  pickFolder(): Promise<string | null>;
  /** Same as pickFolder, for one `.zip` file. */
  pickFile(): Promise<string | null>;
}

/** Result envelope of the IPC invoke channels; the preload turns a failure into Error(code). */
export type IpcResult<T> = { ok: true; value: T } | { ok: false; code: string };
