import type { BackendConnection, BackendStatus } from '../shared/types';

/** Why the app is stopping; the supervisor runs the same stop ladder for every reason (6.1). */
export type StopReason = string;

/**
 * The seam between the shell and the backend lifecycle (docs/desktop.md sections 2, 3, 6, 7).
 * D1 ships the stub below; D2 builds the real supervisor (token, port, spawn, health wait,
 * restart policy, stop ladder) behind this interface.
 */
export interface BackendSupervisor {
  /** `packaged`, `spawn-dev`, `external` or `none` (section 2.1); logged at start. */
  readonly mode: string;
  /** Begins the start cycle. The window never waits for it. */
  start(): Promise<void>;
  /** Starts a new cycle with fresh counters; only called in the `failed` state. */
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

/**
 * What D1 ships: no backend mode is configured, so the status is `failed` / `backend.not_found`
 * (section 2.1, mode "none"). Nothing is started, so there is nothing to stop.
 */
export class NotConfiguredSupervisor implements BackendSupervisor {
  readonly mode = 'none';
  private status: BackendStatus = { state: 'starting' };
  private readonly statusListeners = new Listeners<BackendStatus>();
  private readonly originListeners = new Listeners<void>();

  async start(): Promise<void> {
    this.setStatus(NOT_FOUND_STATUS);
  }

  async restart(): Promise<void> {
    this.setStatus(NOT_FOUND_STATUS);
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
