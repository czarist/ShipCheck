import { DestroyRef, Injectable, InjectionToken, computed, inject, signal } from '@angular/core';
import type { BackendConnection, BackendStatus, ShipCheckDesktop } from './desktop.types';

/** The preload API, or `undefined` outside Electron (`ng serve`, tests). */
export const DESKTOP_API = new InjectionToken<ShipCheckDesktop | undefined>('DESKTOP_API', {
  providedIn: 'root',
  factory: () => globalThis.window?.shipcheckDesktop,
});

/** The only version of the preload API this build understands. */
const SUPPORTED_API_VERSION = 1;

/**
 * What a chooser gave back. `failed` carries the rejection code of `docs/desktop.md` 4.1 that the frontend shows
 * (`desktop.busy`, `desktop.not_applicable`); every other rejection (`desktop.dialog_failed`,
 * `desktop.forbidden_sender`, a result that is not a path) is `desktop.dialog_failed`.
 */
export type PickResult =
  | { readonly kind: 'chosen'; readonly path: string }
  | { readonly kind: 'cancelled' }
  | {
      readonly kind: 'failed';
      readonly code: 'desktop.busy' | 'desktop.not_applicable' | 'desktop.dialog_failed';
    };

/** The connection was asked for while the backend is not ready, or the shell refused. */
export class BackendNotReadyError extends Error {
  constructor(detail: string) {
    super(`Backend connection is not available: ${detail}`);
    this.name = 'BackendNotReadyError';
  }
}

/**
 * The renderer's side of docs/desktop.md section 4: backend status, the connection (kept in memory
 * only, dropped when the backend stops being ready) and the language calls. Outside Electron every
 * member is inert and the API client uses the development base URL.
 */
@Injectable({ providedIn: 'root' })
export class DesktopBridge {
  private readonly api = inject(DESKTOP_API);

  /** False outside Electron, and when the preload API has a version this build does not know. */
  readonly available = this.api !== undefined && this.api.apiVersion === SUPPORTED_API_VERSION;
  /** True when the preload API exists but is not the version this build understands. */
  readonly incompatible = this.api !== undefined && !this.available;

  private readonly statusSignal = signal<BackendStatus | null>(null);
  readonly status = this.statusSignal.asReadonly();

  /** Whether API calls may go out: always outside Electron, otherwise when the shell reports `ready`. */
  readonly ready = computed(() => !this.available || this.statusSignal()?.state === 'ready');

  private connection: Promise<BackendConnection> | undefined;

  constructor() {
    if (this.available && this.api) {
      const unsubscribe = this.api.onBackendStatus((status) => {
        if (status.state !== 'ready') this.connection = undefined; // never keep it across restarting/failed
        this.statusSignal.set(status);
      });
      inject(DestroyRef).onDestroy(unsubscribe);
    }
  }

  /** The base URL and token to use now. Rejects unless the backend is ready. */
  getConnection(): Promise<BackendConnection> {
    if (!this.available || !this.api)
      return Promise.reject(new BackendNotReadyError('no desktop shell'));
    if (this.statusSignal()?.state !== 'ready')
      return Promise.reject(new BackendNotReadyError('not ready'));
    this.connection ??= this.api.getBackendConnection().catch((error: unknown) => {
      this.connection = undefined;
      throw new BackendNotReadyError(error instanceof Error ? error.message : 'rejected');
    });
    return this.connection;
  }

  restartBackend(): Promise<void> {
    return this.api && this.available ? this.api.restartBackend() : Promise.resolve();
  }

  /** Tells the shell which language is active (menus and dialogs follow). A no-op outside Electron. */
  setLanguage(tag: string): Promise<void> {
    return this.api && this.available ? this.api.setLanguage(tag) : Promise.resolve();
  }

  /**
   * The system choosers exist: the shell is the version that has `pickFolder` and `pickFile` (`docs/desktop.md`
   * 0.2.0, 4.1), detected by `typeof`. False in a plain browser and in an older shell: the text field stays the
   * only way to give a path.
   */
  readonly canPick =
    this.available &&
    typeof this.api?.pickFolder === 'function' &&
    typeof this.api?.pickFile === 'function';

  /** Opens the system folder chooser. Call it only from a click; nothing is opened when `canPick` is false. */
  pickFolder(): Promise<PickResult> {
    return this.pick('pickFolder');
  }

  /** Opens the system file chooser (offers `*.zip`). */
  pickFile(): Promise<PickResult> {
    return this.pick('pickFile');
  }

  private async pick(method: 'pickFolder' | 'pickFile'): Promise<PickResult> {
    const call = this.canPick ? this.api?.[method] : undefined;
    if (call === undefined) return { kind: 'failed', code: 'desktop.dialog_failed' };
    try {
      const path: unknown = await call.call(this.api);
      if (path === null) return { kind: 'cancelled' };
      // The shell resolves a string or null and nothing else; anything else is a failed dialog, never a path.
      if (typeof path === 'string' && path !== '') return { kind: 'chosen', path };
      return { kind: 'failed', code: 'desktop.dialog_failed' };
    } catch (error) {
      const message = error instanceof Error ? error.message : '';
      return {
        kind: 'failed',
        code:
          message === 'desktop.busy' || message === 'desktop.not_applicable'
            ? message
            : 'desktop.dialog_failed',
      };
    }
  }

  /** Calls the listener when the user picks a language in the Electron menu. Returns the unsubscribe function. */
  onLanguageRequested(listener: (tag: string) => void): () => void {
    return this.api && this.available ? this.api.onLanguageRequested(listener) : () => undefined;
  }
}
