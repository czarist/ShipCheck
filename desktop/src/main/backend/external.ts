import type { BackendConnection, BackendParams, BackendStatus } from '../../shared/types';
import { START_TIMEOUT_MS } from '../constants';
import type { Logger } from '../log/logger';
import { Listeners, type BackendSupervisor, type StopReason } from '../supervisor';
import { realClock, type Clock } from './clock';
import { requestHealth, type HealthRequester } from './health';
import { waitUntilReady } from './ready';

// `external` mode (section 2.1 of docs/desktop.md): Electron connects to a backend someone else
// runs (Docker development, X2 runs). It spawns, restarts and stops nothing; it runs the readiness
// wait once, with the shared development token from the environment, and reports `ready`.

export interface ExternalOptions {
  /** `http://<host>:<port>`, exactly as configured. */
  origin: string;
  hostname: string;
  port: number;
  token: string;
  logger: Logger;
  clock?: Clock;
  request?: HealthRequester;
  startTimeoutMs?: number;
  healthIntervalMs?: number;
  healthRequestTimeoutMs?: number;
}

export class ExternalSupervisor implements BackendSupervisor {
  readonly mode = 'external';
  private status: BackendStatus = { state: 'starting' };
  private readonly statusListeners = new Listeners<BackendStatus>();
  private readonly originListeners = new Listeners<void>();
  private readonly abort = new AbortController();
  private stopped = false;

  constructor(private readonly options: ExternalOptions) {}

  async prepare(): Promise<void> {
    // The token is a development secret that came from the environment: keep it out of the logs too.
    this.options.logger.addSecret(this.options.token);
  }

  async start(): Promise<void> {
    if (this.stopped) return;
    this.setStatus({ state: 'starting' });
    void this.wait();
  }

  async restart(): Promise<void> {
    if (this.stopped || this.status.state !== 'failed') return;
    this.setStatus({ state: 'starting' });
    void this.wait();
  }

  async stop(_reason: StopReason): Promise<void> {
    // Nothing was started and nothing is stopped: the backend is not ours.
    this.stopped = true;
    this.abort.abort();
    this.setStatus({ state: 'stopping' });
  }

  getStatus(): BackendStatus {
    return this.status;
  }

  getConnection(): BackendConnection | undefined {
    if (this.status.state !== 'ready') return undefined;
    return { baseUrl: `${this.options.origin}/api/v1`, token: this.options.token };
  }

  getOrigin(): string {
    return this.options.origin;
  }

  onStatus(listener: (status: BackendStatus) => void): () => void {
    return this.statusListeners.add(listener);
  }

  onOriginChange(listener: () => void): () => void {
    return this.originListeners.add(() => listener());
  }

  private async wait(): Promise<void> {
    const clock = this.options.clock ?? realClock;
    const startTimeoutMs = this.options.startTimeoutMs ?? START_TIMEOUT_MS;
    const outcome = await waitUntilReady({
      target: { hostname: this.options.hostname, port: this.options.port },
      token: this.options.token,
      deadline: clock.now() + startTimeoutMs,
      isAlive: () => true,
      signal: this.abort.signal,
      request: this.options.request ?? requestHealth,
      clock,
      ...(this.options.healthIntervalMs === undefined ? {} : { intervalMs: this.options.healthIntervalMs }),
      ...(this.options.healthRequestTimeoutMs === undefined
        ? {}
        : { requestTimeoutMs: this.options.healthRequestTimeoutMs }),
    });
    switch (outcome.kind) {
      case 'ready':
        this.setStatus({ state: 'ready' });
        return;
      case 'timeout':
        this.fail('backend.start_timeout', { seconds: startTimeoutMs / 1000 });
        return;
      case 'violation':
        this.fail('backend.contract_mismatch', { status: outcome.status });
        return;
      case 'aborted':
      case 'exited':
        return; // there is no child, and a stop request is not a failure
    }
  }

  private fail(code: string, params: BackendParams): void {
    this.options.logger.warn('supervisor', 'the external backend did not become ready', { code });
    if (!this.stopped) this.setStatus({ state: 'failed', code, params });
  }

  private setStatus(status: BackendStatus): void {
    this.status = status;
    this.statusListeners.emit(status);
  }
}
