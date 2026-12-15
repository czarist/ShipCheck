import * as fs from 'node:fs';
import * as path from 'node:path';
import {
  EXIT_CONFIG,
  EXIT_DATABASE,
  HEALTH_INTERVAL_MS,
  HEALTH_REQUEST_TIMEOUT_MS,
  MAX_RESTARTS,
  MAX_START_ATTEMPTS,
  RESTART_BACKOFF_MS,
  RESTART_WINDOW_MS,
  START_TIMEOUT_MS,
  STOP_GRACE_MS,
  STOP_KILL_WAIT_MS,
  TOKEN_BYTES,
} from '../constants';
import type { BackendConnection, BackendParams, BackendStatus } from '../../shared/types';
import type { Logger } from '../log/logger';
import { Listeners, type BackendSupervisor, type StopReason } from '../supervisor';
import type { BackendOutput } from './backend-log';
import { realClock, sleep, type Clock } from './clock';
import type { BackendEnv } from './config';
import { buildBackendEnvironment } from './env';
import { requestHealth, type HealthRequester } from './health';
import { killTree, realKillGroup, realRunTaskkill, runStopLadder, type KillDeps } from './ladder';
import { canBind, listenOnce, probeFreePort, LOOPBACK, type PortProbe } from './port';
import { BackendProcess, exitCodeOf, realSpawn, SpawnError, type SpawnFunction } from './process';
import { waitUntilReady, type ReadyOutcome } from './ready';

// The supervisor of the two managed modes, `packaged` and `spawn-dev` (docs/desktop.md sections 2,
// 3, 6 and 7): token, port, spawn, the two-phase readiness wait, the early-exit retry, the restart
// policy after a crash, and the stop ladder.

/** The numbers of the contract, injectable so a test can run a whole policy in milliseconds. */
export interface Timings {
  startTimeoutMs: number;
  healthIntervalMs: number;
  healthRequestTimeoutMs: number;
  graceMs: number;
  killWaitMs: number;
  maxStartAttempts: number;
  maxRestarts: number;
  restartWindowMs: number;
  backoffMs: readonly number[];
}

export const CONTRACT_TIMINGS: Timings = {
  startTimeoutMs: START_TIMEOUT_MS,
  healthIntervalMs: HEALTH_INTERVAL_MS,
  healthRequestTimeoutMs: HEALTH_REQUEST_TIMEOUT_MS,
  graceMs: STOP_GRACE_MS,
  killWaitMs: STOP_KILL_WAIT_MS,
  maxStartAttempts: MAX_START_ATTEMPTS,
  maxRestarts: MAX_RESTARTS,
  restartWindowMs: RESTART_WINDOW_MS,
  backoffMs: RESTART_BACKOFF_MS,
};

export interface ManagedDeps {
  clock: Clock;
  spawn: SpawnFunction;
  probe: PortProbe;
  request: HealthRequester;
  randomBytes(size: number): Uint8Array;
  exists(file: string): boolean;
  makeDataDir(dir: string): void;
  killProcessGroup(pid: number): void;
  runTaskkill(file: string, args: string[]): Promise<void>;
}

export function realDeps(randomBytes: (size: number) => Uint8Array): ManagedDeps {
  return {
    clock: realClock,
    spawn: realSpawn,
    probe: listenOnce,
    request: requestHealth,
    randomBytes,
    exists: (file) => fs.existsSync(file),
    // Owner-only on Linux (section 2.2 step 5); Windows ignores the mode.
    makeDataDir: (dir) => fs.mkdirSync(dir, { recursive: true, mode: 0o700 }),
    killProcessGroup: realKillGroup,
    runTaskkill: realRunTaskkill,
  };
}

export interface ManagedOptions {
  mode: 'packaged' | 'spawn-dev';
  /** `spawn-dev`: the command of `SHIPCHECK_DESKTOP_BACKEND_COMMAND`, executable first. */
  command?: readonly string[];
  /** `process.resourcesPath`: holds `backend/` (section 2.6). */
  resourcesPath: string;
  /** Absolute `<userData>/data`. */
  dataDir: string;
  /** Electron's own environment. */
  env: BackendEnv;
  platform: NodeJS.Platform;
  logger: Logger;
  output: BackendOutput;
  timings?: Partial<Timings>;
}

type Attempt =
  | { kind: 'ready' }
  | { kind: 'aborted' }
  | { kind: 'not_found' }
  | { kind: 'start_failed' }
  | { kind: 'timeout'; child: BackendProcess }
  | { kind: 'violation'; child: BackendProcess; status: number }
  | { kind: 'exited'; child: BackendProcess };

export class ManagedSupervisor implements BackendSupervisor {
  readonly mode: 'packaged' | 'spawn-dev';
  private readonly timings: Timings;
  private readonly statusListeners = new Listeners<BackendStatus>();
  private readonly originListeners = new Listeners<void>();
  private readonly abort = new AbortController();
  private readonly killDeps: KillDeps;
  private status: BackendStatus = { state: 'starting' };
  private token = '';
  private port: number | undefined;
  private origin: string | undefined;
  private child: BackendProcess | undefined;
  private cycle: Promise<void> | undefined;
  private stopPromise: Promise<void> | undefined;
  private restartTimes: number[] = [];

  constructor(
    private readonly options: ManagedOptions,
    private readonly deps: ManagedDeps,
  ) {
    this.mode = options.mode;
    this.timings = { ...CONTRACT_TIMINGS, ...options.timings };
    this.killDeps = {
      clock: deps.clock,
      killTimeoutMs: this.timings.killWaitMs,
      platform: options.platform,
      systemRoot: systemRootOf(options.env, options.platform),
      killProcessGroup: deps.killProcessGroup,
      runTaskkill: deps.runTaskkill,
      logger: options.logger,
    };
  }

  // --- the BackendSupervisor surface ----------------------------------------------------------

  /** Step 3 of 2.2: the token (kept in memory only), the free port, the origin. */
  async prepare(): Promise<void> {
    const { logger } = this.options;
    this.token = Buffer.from(this.deps.randomBytes(TOKEN_BYTES)).toString('base64url');
    // Registered before anything else can log: from now on no line can carry the token.
    logger.addSecret(this.token);
    this.options.output.addSecret(this.token);
    const port = await probeFreePort(this.deps.probe);
    if (port !== undefined) this.setPort(port);
    logger.info('supervisor', 'prepared', { mode: this.mode, port });
  }

  async start(): Promise<void> {
    if (this.stopPromise !== undefined) return;
    this.setStatus({ state: 'starting' });
    this.cycle = this.guard(this.firstCycle());
  }

  async restart(): Promise<void> {
    if (this.stopPromise !== undefined || this.status.state !== 'failed') {
      this.options.logger.debug('supervisor', 'restart ignored', { state: this.status.state });
      return;
    }
    this.restartTimes = [];
    // A foreign server was just seen on the port: do not go back to it (sections 3 and 7).
    const foreignServer = this.status.state === 'failed' && this.status.code === 'backend.contract_mismatch';
    // `starting` first: a failure that repeats must still be a change for the page.
    this.setStatus({ state: 'starting' });
    this.cycle = this.guard(this.freshCycle(foreignServer));
  }

  stop(reason: StopReason): Promise<void> {
    this.stopPromise ??= this.doStop(reason);
    return this.stopPromise;
  }

  getStatus(): BackendStatus {
    return this.status;
  }

  getConnection(): BackendConnection | undefined {
    if (this.status.state !== 'ready' || this.origin === undefined) return undefined;
    return { baseUrl: `${this.origin}/api/v1`, token: this.token };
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

  // --- start cycles ---------------------------------------------------------------------------

  private async firstCycle(): Promise<void> {
    if (this.port === undefined) {
      this.fail('backend.port_unavailable');
      return;
    }
    await this.startCycle();
  }

  /**
   * A manual restart: new counters. It keeps the port when it can still be bound (the page then
   * keeps its state, as after a crash, section 7) and probes a new one otherwise, and always after
   * `backend.contract_mismatch`, when something that is not our backend answered on the old one.
   */
  private async freshCycle(newPort: boolean): Promise<void> {
    if (newPort || this.port === undefined || !(await canBind(this.port, this.deps.probe))) {
      const port = await probeFreePort(this.deps.probe);
      if (this.abort.signal.aborted) return;
      if (port === undefined) {
        this.fail('backend.port_unavailable');
        return;
      }
      this.setPort(port);
    }
    if (this.abort.signal.aborted) return;
    await this.startCycle();
  }

  /**
   * One start cycle (2.2 step 5, 2.8): spawn, wait for health; when the backend exits before it
   * is ready (other than 78 and 69) spawn again with a new port, up to `maxStartAttempts` spawns
   * and `startTimeoutMs` in total.
   */
  private async startCycle(): Promise<void> {
    const { clock } = this.deps;
    const deadline = clock.now() + this.timings.startTimeoutMs;
    for (let attempts = 1; ; attempts += 1) {
      const attempt = await this.attempt(deadline);
      switch (attempt.kind) {
        case 'ready':
        case 'aborted':
          return;
        case 'not_found':
          this.fail('backend.not_found');
          return;
        case 'start_failed':
          this.fail('backend.start_failed');
          return;
        case 'violation':
          await this.stopChild(attempt.child);
          this.fail('backend.contract_mismatch', { status: attempt.status });
          return;
        case 'timeout':
          await this.stopChild(attempt.child);
          this.failTimeout();
          return;
        case 'exited': {
          const exitCode = exitCodeOf(attempt.child.exitInfo);
          await this.sweep(attempt.child);
          if (this.abort.signal.aborted) return;
          if (exitCode === EXIT_CONFIG) {
            this.fail('backend.config_invalid');
            return;
          }
          if (exitCode === EXIT_DATABASE) {
            this.fail('backend.database_failed');
            return;
          }
          if (attempts >= this.timings.maxStartAttempts) {
            this.fail('backend.exited_early', { exitCode, attempts });
            return;
          }
          if (clock.now() >= deadline) {
            this.failTimeout();
            return;
          }
          const port = await probeFreePort(this.deps.probe);
          if (this.abort.signal.aborted) return;
          if (port === undefined) {
            this.fail('backend.port_unavailable');
            return;
          }
          this.options.logger.info('supervisor', 'the backend exited early, trying again with a new port', {
            exitCode,
            attempt: attempts,
          });
          this.setPort(port);
        }
      }
    }
  }

  /** Spawns the backend once and waits until it is ready, exits, or the budget is spent. */
  private async attempt(deadline: number): Promise<Attempt> {
    const { logger } = this.options;
    if (this.abort.signal.aborted) return { kind: 'aborted' };
    const port = this.port;
    if (port === undefined) return { kind: 'start_failed' };

    const launch = this.launchSpec();
    if (launch === 'not_found') {
      logger.error('supervisor', 'the packaged backend files are missing', { resources: this.options.resourcesPath });
      return { kind: 'not_found' };
    }
    try {
      this.deps.makeDataDir(this.options.dataDir);
    } catch (error) {
      logger.error('supervisor', 'the data folder cannot be created', { error: String(error) });
      return { kind: 'start_failed' };
    }

    let child: BackendProcess;
    try {
      child = await BackendProcess.spawn(
        {
          command: launch.command,
          args: launch.args,
          cwd: launch.cwd,
          env: buildBackendEnvironment({
            mode: this.options.mode,
            parent: this.options.env,
            platform: this.options.platform,
            port,
            token: this.token,
            dataDir: this.options.dataDir,
          }),
          platform: this.options.platform,
        },
        this.deps.spawn,
        (message) => logger.warn('supervisor', message),
      );
    } catch (error) {
      const reason = error instanceof SpawnError ? error.message : String(error);
      logger.error('supervisor', 'the backend could not be spawned', { exe: launch.command, reason });
      return { kind: 'start_failed' };
    }
    this.child = child;
    child.attachOutput(this.options.output, this.deps.clock);
    logger.info('supervisor', 'backend spawned', { pid: child.pid, port, mode: this.mode, exe: launch.command });

    const outcome: ReadyOutcome = await waitUntilReady({
      target: { hostname: LOOPBACK, port },
      token: this.token,
      deadline,
      isAlive: () => !child.exited,
      childExit: child.exit,
      signal: this.abort.signal,
      request: this.deps.request,
      clock: this.deps.clock,
      intervalMs: this.timings.healthIntervalMs,
      requestTimeoutMs: this.timings.healthRequestTimeoutMs,
    });

    switch (outcome.kind) {
      case 'ready':
        this.onReady(child);
        return { kind: 'ready' };
      case 'aborted':
        return { kind: 'aborted' };
      case 'timeout':
        return { kind: 'timeout', child };
      case 'violation':
        return { kind: 'violation', child, status: outcome.status };
      case 'exited':
        return { kind: 'exited', child };
    }
  }

  private launchSpec(): { command: string; args: string[]; cwd: string | undefined } | 'not_found' {
    if (this.options.mode === 'spawn-dev') {
      const [command, ...args] = this.options.command ?? [];
      return command === undefined ? 'not_found' : { command, args, cwd: undefined };
    }
    // Section 2.6: the bundled JRE and the fast-jar, found under `<resources>/backend`.
    const root = path.join(this.options.resourcesPath, 'backend');
    const java = path.join(root, 'jre', 'bin', this.options.platform === 'win32' ? 'java.exe' : 'java');
    const jar = path.join(root, 'quarkus-app', 'quarkus-run.jar');
    if (!this.deps.exists(java) || !this.deps.exists(jar)) return 'not_found';
    return { command: java, args: ['-jar', jar], cwd: root };
  }

  private onReady(child: BackendProcess): void {
    this.setStatus({ state: 'ready' });
    void child.exit.then((info) => {
      // An exit that was asked for (the ladder) is not a crash.
      if (this.stopPromise !== undefined || this.child !== child) return;
      this.options.logger.warn('supervisor', 'the backend exited unexpectedly', {
        exitCode: exitCodeOf(info),
        signal: info.signal,
      });
      this.cycle = this.guard(this.crashLoop(child));
    });
  }

  // --- crash and restart (section 7) -----------------------------------------------------------

  /**
   * The backend died after it was ready, or a restart failed: clean up, then restart within the
   * budget of `maxRestarts` per `restartWindowMs`, or give up with `backend.crashed`.
   */
  private async crashLoop(first: BackendProcess | undefined): Promise<void> {
    const { clock, probe } = this.deps;
    let dead = first;
    for (;;) {
      if (dead !== undefined) await this.sweep(dead);
      if (this.abort.signal.aborted) return;
      const exitCode = exitCodeOf(dead?.exitInfo);
      if (exitCode === EXIT_CONFIG) {
        this.fail('backend.config_invalid');
        return;
      }
      if (exitCode === EXIT_DATABASE) {
        this.fail('backend.database_failed');
        return;
      }

      const now = clock.now();
      this.restartTimes = this.restartTimes.filter((at) => now - at < this.timings.restartWindowMs);
      const count = this.restartTimes.length;
      if (count >= this.timings.maxRestarts) {
        this.fail('backend.crashed', { exitCode, restarts: count });
        return;
      }
      this.restartTimes.push(now);
      this.setStatus({ state: 'restarting', attempt: count + 1 });
      const backoff = this.timings.backoffMs[Math.min(count, this.timings.backoffMs.length - 1)] ?? 0;
      if (!(await sleep(clock, backoff, this.abort.signal))) return;

      // The same port if it can still be bound, else a new one (the window then reloads).
      if (this.port === undefined || !(await canBind(this.port, probe))) {
        const port = await probeFreePort(probe);
        if (this.abort.signal.aborted) return;
        if (port === undefined) {
          this.fail('backend.port_unavailable');
          return;
        }
        this.setPort(port);
      }

      const attempt = await this.attempt(clock.now() + this.timings.startTimeoutMs);
      switch (attempt.kind) {
        case 'ready':
        case 'aborted':
          return;
        case 'not_found':
          this.fail('backend.not_found');
          return;
        case 'violation':
          await this.stopChild(attempt.child);
          this.fail('backend.contract_mismatch', { status: attempt.status });
          return;
        case 'start_failed':
          dead = undefined; // another crash: it uses up one restart
          break;
        case 'timeout':
          await this.stopChild(attempt.child);
          dead = attempt.child;
          break;
        case 'exited':
          dead = attempt.child;
          break;
      }
    }
  }

  // --- stopping --------------------------------------------------------------------------------

  private async doStop(reason: StopReason): Promise<void> {
    this.options.logger.info('supervisor', 'stopping the backend', { reason });
    this.setStatus({ state: 'stopping' });
    this.abort.abort();
    await this.cycle?.catch(() => undefined);
    if (this.child !== undefined) await this.stopChild(this.child);
    this.options.output.flush();
  }

  private stopChild(child: BackendProcess): Promise<unknown> {
    return runStopLadder(child, {
      ...this.killDeps,
      graceMs: this.timings.graceMs,
      killWaitMs: this.timings.killWaitMs,
    });
  }

  /**
   * After an exit nobody asked for: kill what the dead child left in its process group (a
   * PostgreSQL that would keep the data folder). Best effort, assumptions in section 6.3.
   */
  private async sweep(child: BackendProcess): Promise<void> {
    // A child the stop ladder has handled was already killed (or exited by itself): a second group
    // kill would only widen the window in which the pid could belong to someone else (6.3).
    if (child.stopping !== undefined) return;
    if (child.pid !== undefined) await killTree(child.pid, this.killDeps);
  }

  // --- helpers ---------------------------------------------------------------------------------

  private setPort(port: number): void {
    const origin = `http://${LOOPBACK}:${port}`;
    const changed = this.origin !== undefined && this.origin !== origin;
    this.port = port;
    this.origin = origin;
    // The CSP of the loaded document is fixed: the window must reload (2.2 step 8).
    if (changed) this.originListeners.emit(undefined);
  }

  private setStatus(status: BackendStatus): void {
    this.status = status;
    this.statusListeners.emit(status);
  }

  private fail(code: string, params: BackendParams = {}): void {
    if (this.abort.signal.aborted) return;
    this.setStatus({ state: 'failed', code, params });
  }

  private failTimeout(): void {
    this.fail('backend.start_timeout', { seconds: this.timings.startTimeoutMs / 1000 });
  }

  /** A cycle that throws is a bug; it must still end in a visible state, never in silence. */
  private guard(task: Promise<void>): Promise<void> {
    return task.catch((error: unknown) => {
      this.options.logger.error('supervisor', 'the start cycle failed unexpectedly', { error: String(error) });
      this.fail('backend.start_failed');
    });
  }
}

function systemRootOf(env: BackendEnv, platform: NodeJS.Platform): string | undefined {
  if (platform !== 'win32') return env['SystemRoot'];
  const key = Object.keys(env).find((name) => name.toUpperCase() === 'SYSTEMROOT');
  return key === undefined ? undefined : env[key];
}
