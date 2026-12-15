// The preload API of docs/desktop.md section 4.1 (`window.shipcheckDesktop`). Owned by the desktop
// lane; this is the renderer's copy of the contract. The object is absent outside Electron.

export interface BackendConnection {
  /** `http://127.0.0.1:<port>/api/v1` */
  readonly baseUrl: string;
  /** 43 characters; sent as `Authorization: Bearer <token>` to `baseUrl` only, kept in memory only. */
  readonly token: string;
}

export type BackendStatus =
  | { readonly state: 'starting' }
  | { readonly state: 'ready' }
  | { readonly state: 'restarting'; readonly attempt: number }
  | {
      readonly state: 'failed';
      readonly code: string;
      readonly params: Readonly<Record<string, string | number | boolean>>;
    }
  | { readonly state: 'stopping' };

export interface ShipCheckDesktop {
  /** Version of this preload API; the frontend refuses an unknown value. */
  readonly apiVersion: 1;
  onBackendStatus(listener: (status: BackendStatus) => void): () => void;
  getBackendConnection(): Promise<BackendConnection>;
  restartBackend(): Promise<void>;
  setLanguage(locale: string): Promise<void>;
  onLanguageRequested(listener: (locale: string) => void): () => void;
}

declare global {
  interface Window {
    /** Present only inside the Electron shell. */
    shipcheckDesktop?: ShipCheckDesktop;
  }
}
