import { vi } from 'vitest';
import type { BackendOutput } from '../../src/main/backend/backend-log';
import { realClock } from '../../src/main/backend/clock';
import type { HealthAnswer, HealthRequester } from '../../src/main/backend/health';
import {
  ManagedSupervisor,
  type ManagedDeps,
  type ManagedOptions,
  type Timings,
} from '../../src/main/backend/managed';
import type { BackendStatus } from '../../src/shared/types';
import { FakeSpawner } from './fake-child';
import { memoryLogger, type MemoryLogger } from './memory-logger';

export const MISSING: HealthAnswer = { kind: 'answer', status: 401, json: { code: 'auth.token_missing', params: {} } };
export const UP: HealthAnswer = { kind: 'answer', status: 200, json: { status: 'UP', checks: { database: 'UP' } } };
export const DOWN: HealthAnswer = { kind: 'answer', status: 503, json: { status: 'DOWN' } };

export class RecordingOutput implements BackendOutput {
  readonly secrets: string[] = [];
  readonly chunks: string[] = [];
  flushes = 0;
  write(_stream: 'stdout' | 'stderr', chunk: Buffer | string): void {
    this.chunks.push(chunk.toString());
  }
  flush(): void {
    this.flushes += 1;
  }
  addSecret(secret: string): void {
    this.secrets.push(secret);
  }
}

export interface HealthCall {
  port: number;
  token: string | undefined;
  /** Whether the child that was spawned last was still alive when the request went out. */
  childAlive: boolean;
  at: number;
}

export interface HarnessOptions {
  mode?: 'packaged' | 'spawn-dev';
  platform?: NodeJS.Platform;
  command?: readonly string[];
  timings?: Partial<Timings>;
  env?: ManagedOptions['env'];
  /** The ports `probe(host, 0)` hands out, in order; running out makes the probe fail. */
  ports?: number[];
  /** The logger's `addSecret` does nothing: the log then shows everything the supervisor itself writes. */
  ignoreSecrets?: boolean;
}

/** A managed supervisor over fakes: spawn, port probe, health, process kills and the file system. */
export class ManagedHarness {
  readonly spawner = new FakeSpawner();
  readonly log: MemoryLogger;
  readonly output = new RecordingOutput();
  readonly statuses: BackendStatus[] = [];
  readonly originChanges: number[] = [];
  readonly healthCalls: HealthCall[] = [];
  readonly groupKills: number[] = [];
  readonly taskkills: Array<{ file: string; args: string[] }> = [];
  readonly dataDirs: string[] = [];
  readonly probes: Array<{ host: string; port: number }> = [];
  /** Ports that cannot be bound (a probe of that exact port fails). */
  readonly busy = new Set<number>();
  readonly ports: number[];
  /** Existing files, for the packaged layout check. */
  existing: Set<string> | 'all' = 'all';
  /** When set, the data folder cannot be created. */
  dataDirError: Error | undefined;
  /** How long a `taskkill` takes (Windows sweep), in fake milliseconds. */
  taskkillDelayMs = 0;
  /** Overrides what the health endpoint answers: (callIndexOfThisPhase, token) -> answer. */
  answer: (call: HealthCall, index: number) => HealthAnswer | Promise<HealthAnswer> = (call) =>
    call.token === undefined ? MISSING : UP;
  readonly supervisor: ManagedSupervisor;
  private nextByte = 1;

  constructor(options: HarnessOptions = {}) {
    this.ports = options.ports ?? [41001, 41002, 41003, 41004, 41005, 41006];
    this.log = memoryLogger('debug', { ignoreSecrets: options.ignoreSecrets === true });
    const request: HealthRequester = async (target, token) => {
      const call: HealthCall = {
        port: target.port,
        token,
        childAlive: this.lastChildAlive(),
        at: Date.now(),
      };
      this.healthCalls.push(call);
      return this.answer(call, this.healthCalls.length - 1);
    };
    const deps: ManagedDeps = {
      clock: realClock,
      spawn: this.spawner.spawn,
      probe: async (host, port) => {
        this.probes.push({ host, port });
        if (port === 0) {
          const next = this.ports.shift();
          if (next === undefined) throw new Error('no free port');
          return next;
        }
        if (this.busy.has(port)) throw new Error('EADDRINUSE');
        return port;
      },
      request,
      randomBytes: (size) => Uint8Array.from({ length: size }, () => this.nextByte++ % 256),
      exists: (file) => this.existing === 'all' || this.existing.has(file),
      makeDataDir: (dir) => {
        if (this.dataDirError !== undefined) throw this.dataDirError;
        this.dataDirs.push(dir);
      },
      killProcessGroup: (pid) => {
        this.groupKills.push(pid);
      },
      runTaskkill: async (file, args) => {
        this.taskkills.push({ file, args });
        if (this.taskkillDelayMs > 0) await new Promise<void>((resolve) => setTimeout(resolve, this.taskkillDelayMs));
      },
    };
    const mode = options.mode ?? 'spawn-dev';
    this.supervisor = new ManagedSupervisor(
      {
        mode,
        ...(mode === 'spawn-dev' ? { command: options.command ?? ['node', '/opt/fake.js', '--flag'] } : {}),
        resourcesPath: '/opt/ShipCheck/resources',
        dataDir: '/home/u/.config/ShipCheck/data',
        env: options.env ?? { PATH: '/usr/bin', HOME: '/home/u', DATABASE_URL: 'jdbc:x' },
        platform: options.platform ?? 'linux',
        logger: this.log.logger,
        output: this.output,
        ...(options.timings === undefined ? {} : { timings: options.timings }),
      },
      deps,
    );
    this.supervisor.onStatus((status) => this.statuses.push(status));
    this.supervisor.onOriginChange(() => this.originChanges.push(Date.now()));
  }

  private lastChildAlive(): boolean {
    const call = this.spawner.calls[this.spawner.calls.length - 1];
    return call !== undefined && !this.exited.has(call.child);
  }

  private readonly exited = new Set<object>();

  /** The child ends: `exit` is emitted and the process is gone for `childAlive`. */
  exit(index: number, code: number | null, signal: NodeJS.Signals | null = null): void {
    const child = this.spawnedChild(index);
    this.exited.add(child);
    child.emitExit(code, signal);
  }

  spawnedChild(index: number) {
    const call = this.spawner.calls[index];
    if (call === undefined) throw new Error(`no spawn number ${index + 1}`);
    return call.child;
  }

  states(): string[] {
    return this.statuses.map((status) =>
      status.state === 'failed'
        ? `failed:${status.code}`
        : status.state === 'restarting'
          ? `restarting:${status.attempt}`
          : status.state,
    );
  }

  /** Prepare and start, then let the first events happen. */
  async begin(): Promise<void> {
    await this.supervisor.prepare();
    await this.supervisor.start();
    await this.settle();
  }

  async settle(): Promise<void> {
    for (let i = 0; i < 6; i += 1) await vi.advanceTimersByTimeAsync(0);
  }

  async advance(ms: number): Promise<void> {
    await vi.advanceTimersByTimeAsync(ms);
    await this.settle();
  }

  /** The environment of the n-th spawn (0-based). */
  env(index: number): Record<string, string> {
    return this.spawner.calls[index]?.options.env as Record<string, string>;
  }
}
