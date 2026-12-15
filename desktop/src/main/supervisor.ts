import type { BackendConnection, BackendStatus } from '../shared/types';
import type { Logger } from './log/logger';

/** Why the app is stopping; the supervisor runs the same stop ladder for every reason (6.1). */
export type StopReason = string;

/** What `run()` hands to the function that creates the supervisor. */
export interface SupervisorContext {
  logger: Logger;
  /** Electron's own environment (`process.env`); the dev variables are read from it. */
  env: Readonly<Record<string, string | undefined>>;
  isPackaged: boolean;
  platform: NodeJS.Platform;
  /** `process.resourcesPath`: holds `backend/` in the packaged layout (section 2.6). */
  resourcesPath: string;
  /** `app.getPath('userData')`; the backend's data folder is `<userData>/data`. */
  userDataDir: string;
  /** `app.getPath('logs')`; `backend.log` sits next to `desktop.log`. */
  logsDir: string;
}

/**
 * The seam between the shell and the backend lifecycle (docs/desktop.md sections 2, 3, 6, 7).
 * The implementations are in `backend/`: managed (`packaged`, `spawn-dev`), `external`, and the
 * stub below for the failures that start nothing (no mode, an invalid configuration).
 */
export interface BackendSupervisor {
  /** `packaged`, `spawn-dev`, `external`, `none` or `invalid` (section 2.1); logged at start. */
  readonly mode: string;
  /**
   * Step 3 of section 2.2: generate the token, probe the port, know the backend origin. It runs
   * before the window is created, so that the CSP of the first document already holds the origin.
   * An expected failure is reported by the status after `start()`, never thrown.
   */
  prepare(): Promise<void>;
  /** Begins the start cycle and resolves once it has begun; progress is the status. */
  start(): Promise<void>;
  /**
   * Starts a new cycle with fresh counters; only called in the `failed` state. Emits `starting`
   * first, so that a failure that repeats (`failed(X)`, restart, `failed(X)`) still reaches the page.
   */
  restart(): Promise<void>;
  /** Runs the stop ladder once; resolves when the backend is gone (or the ladder gave up). */
  stop(reason: StopReason): Promise<void>;
  getStatus(): BackendStatus;
  /** Where the backend is and the token; defined only in the `ready` state. */
  getConnection(): BackendConnection | undefined;
  /** `http://127.0.0.1:<port>` for the CSP and the egress allowlist; undefined without a backend. */
  getOrigin(): string | undefined;
  onStatus(listener: (status: BackendStatus) => void): () => void;
  /** Called when the origin changed (a retry with a new port): the window must reload. */
  onOriginChange(listener: () => void): () => void;
}

/** A small subscription list shared by supervisors and fakes. */
export class Listeners<T> {
  private readonly items = new Set<(value: T) => void>();

  add(listener: (value: T) => void): () => void {
    this.items.add(listener);
    return () => {
      this.items.delete(listener);
    };
  }

  emit(value: T): void {
    for (const listener of [...this.items]) listener(value);
  }
}

export const NOT_FOUND_STATUS: BackendStatus = {
  state: 'failed',
  code: 'backend.not_found',
  params: {},
};

export const CONFIG_INVALID_STATUS: BackendStatus = {
  state: 'failed',
  code: 'backend.config_invalid',
  params: {},
};

/**
 * A backend that is never started: no mode is configured (`failed` / `backend.not_found`,
 * section 2.1, mode "none"), or the development variables are invalid (`failed` /
 * `backend.config_invalid`). Nothing is started, so there is nothing to stop.
 */
export class NotConfiguredSupervisor implements BackendSupervisor {
  private status: BackendStatus = { state: 'starting' };
  private readonly statusListeners = new Listeners<BackendStatus>();
  private readonly originListeners = new Listeners<void>();

  constructor(
    private readonly failure: BackendStatus = NOT_FOUND_STATUS,
    readonly mode: string = 'none',
  ) {}

  async prepare(): Promise<void> {
    // Nothing to resolve: there is no token, port or origin.
  }

  async start(): Promise<void> {
    this.setStatus(this.failure);
  }

  async restart(): Promise<void> {
    this.setStatus({ state: 'starting' });
    this.setStatus(this.failure);
  }

  async stop(_reason: StopReason): Promise<void> {
    this.setStatus({ state: 'stopping' });
  }

  getStatus(): BackendStatus {
    return this.status;
  }

  getConnection(): BackendConnection | undefined {
    return undefined;
  }

  getOrigin(): string | undefined {
    return undefined;
  }

  onStatus(listener: (status: BackendStatus) => void): () => void {
    return this.statusListeners.add(listener);
  }

  onOriginChange(listener: () => void): () => void {
    return this.originListeners.add(() => listener());
  }

  private setStatus(status: BackendStatus): void {
    this.status = status;
    this.statusListeners.emit(status);
  }
}
