import { Listeners, type BackendSupervisor, type StopReason } from '../../src/main/supervisor';
import type { BackendConnection, BackendStatus } from '../../src/shared/types';

export interface FakeSupervisorInit {
  status?: BackendStatus;
  connection?: BackendConnection;
  origin?: string;
}

/**
 * A scriptable BackendSupervisor for tests (the real one is D2's). Used under vitest and, bundled
 * into the test harness, inside the real Electron app.
 */
export class FakeSupervisor implements BackendSupervisor {
  readonly mode = 'fake';
  status: BackendStatus;
  connection: BackendConnection | undefined;
  origin: string | undefined;
  startCalls = 0;
  restartCalls = 0;
  stopReasons: StopReason[] = [];
  private readonly statusListeners = new Listeners<BackendStatus>();
  private readonly originListeners = new Listeners<void>();

  constructor(init: FakeSupervisorInit = {}) {
    this.status = init.status ?? { state: 'starting' };
    this.connection = init.connection;
    this.origin = init.origin;
  }

  async start(): Promise<void> {
    this.startCalls += 1;
  }

  async restart(): Promise<void> {
    this.restartCalls += 1;
  }

  async stop(reason: StopReason): Promise<void> {
    this.stopReasons.push(reason);
    this.setStatus({ state: 'stopping' });
  }

  getStatus(): BackendStatus {
    return this.status;
  }

  getConnection(): BackendConnection | undefined {
    return this.connection;
  }

  getOrigin(): string | undefined {
    return this.origin;
  }

  onStatus(listener: (status: BackendStatus) => void): () => void {
    return this.statusListeners.add(listener);
  }

  onOriginChange(listener: () => void): () => void {
    return this.originListeners.add(() => listener());
  }

  setStatus(status: BackendStatus): void {
    this.status = status;
    this.statusListeners.emit(status);
  }

  setOrigin(origin: string | undefined): void {
    this.origin = origin;
    this.originListeners.emit(undefined);
  }
}
