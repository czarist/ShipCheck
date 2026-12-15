import { spawn as nodeSpawn, type SpawnOptions } from 'node:child_process';
import type { EventEmitter } from 'node:events';
import type { Readable, Writable } from 'node:stream';
import type { Clock } from './clock';
import type { BackendOutput } from './backend-log';

// The child process of the backend (docs/desktop.md 2.6): spawned without a shell, stdin kept open
// as the lifeline, stdout and stderr read continuously.

/** The slice of `ChildProcess` that is used; fakes in the tests implement it. */
export interface ChildLike extends EventEmitter {
  readonly pid?: number | undefined;
  readonly stdin: Writable | null;
  readonly stdout: Readable | null;
  readonly stderr: Readable | null;
  kill(signal?: NodeJS.Signals | number): boolean;
}

export type SpawnFunction = (command: string, args: string[], options: SpawnOptions) => ChildLike;

export const realSpawn: SpawnFunction = (command, args, options) => nodeSpawn(command, args, options);

export interface ExitInfo {
  code: number | null;
  signal: NodeJS.Signals | null;
}

/** `-1` when the process ended by a signal (the `exitCode` parameter of section 3). */
export function exitCodeOf(info: ExitInfo | undefined): number {
  return info?.code ?? -1;
}

export interface SpawnSpec {
  command: string;
  args: string[];
  cwd: string | undefined;
  env: Record<string, string>;
  platform: NodeJS.Platform;
}

/** The spawn could not be made (`ENOENT`, `EACCES`, ...): `backend.start_failed`. */
export class SpawnError extends Error {
  constructor(cause: unknown) {
    super(cause instanceof Error ? cause.message : String(cause), { cause });
    this.name = 'SpawnError';
  }
}

/** After the process exits, its pipes get this long to deliver what is still in them. */
export const DRAIN_MS = 250;

export class BackendProcess {
  private info: ExitInfo | undefined;
  private readonly exitWaiters: Array<() => void> = [];
  /** Resolves once, when the process has exited (a signal included); never rejects. */
  readonly exit: Promise<ExitInfo>;
  /** The stop ladder runs once per child; later callers share this promise. */
  stopping: Promise<unknown> | undefined;

  private constructor(
    private readonly child: ChildLike,
    private readonly onProblem: (message: string) => void,
  ) {
    this.exit = new Promise<ExitInfo>((resolve) => {
      child.once('exit', (code: number | null, signal: NodeJS.Signals | null) => {
        this.info = { code, signal };
        resolve(this.info);
        for (const waiter of this.exitWaiters.splice(0)) waiter();
      });
    });
    // After the spawn, an `error` is a failed kill or a failed write: worth a log line, not a crash.
    child.on('error', (error: Error) => onProblem(`child error: ${error.message}`));
    child.stdin?.on('error', (error: Error) => onProblem(`stdin error: ${error.message}`));
  }

  /** Spawns and resolves once the process exists; rejects with `SpawnError` when it cannot. */
  static spawn(
    spec: SpawnSpec,
    spawnFunction: SpawnFunction,
    onProblem: (message: string) => void,
  ): Promise<BackendProcess> {
    return new Promise<BackendProcess>((resolve, reject) => {
      let child: ChildLike;
      try {
        child = spawnFunction(spec.command, spec.args, {
          shell: false,
          windowsHide: true,
          stdio: ['pipe', 'pipe', 'pipe'],
          // Linux: the child leads its own process group, which the group kill of section 6 needs.
          detached: spec.platform !== 'win32',
          ...(spec.cwd === undefined ? {} : { cwd: spec.cwd }),
          env: spec.env,
        });
      } catch (error) {
        reject(new SpawnError(error));
        return;
      }
      const failed = (error: Error): void => reject(new SpawnError(error));
      child.once('error', failed);
      child.once('spawn', () => {
        child.off('error', failed);
        resolve(new BackendProcess(child, onProblem));
      });
    });
  }

  get pid(): number | undefined {
    return this.child.pid;
  }

  get exited(): boolean {
    return this.info !== undefined;
  }

  get exitInfo(): ExitInfo | undefined {
    return this.info;
  }

  /** Reads stdout and stderr into the log until the pipes close, or shortly after the exit. */
  attachOutput(output: BackendOutput, clock: Clock): void {
    const streams: Array<[Readable | null, 'stdout' | 'stderr']> = [
      [this.child.stdout, 'stdout'],
      [this.child.stderr, 'stderr'],
    ];
    for (const [stream, name] of streams) {
      stream?.on('data', (chunk: Buffer) => output.write(name, chunk));
      stream?.on('error', () => undefined);
    }
    let finished = false;
    const finish = (): void => {
      if (finished) return;
      finished = true;
      output.flush();
      for (const [stream] of streams) stream?.destroy();
    };
    this.child.once('close', finish);
    // A grandchild that kept the pipes open must not keep them (and the log) open forever.
    void this.exit.then(() => {
      clock.setTimeout(finish, DRAIN_MS);
    });
  }

  /** Closes stdin: the lifeline. In the `desktop` profile this is the stop request. */
  closeStdin(): void {
    try {
      this.child.stdin?.end();
    } catch (error) {
      this.onProblem(`closing stdin failed: ${String(error)}`);
    }
  }

  signal(signal: NodeJS.Signals): void {
    try {
      this.child.kill(signal);
    } catch (error) {
      this.onProblem(`signal ${signal} failed: ${String(error)}`);
    }
  }

  /** True when the process has exited, within `ms` at most. */
  waitForExit(ms: number, clock: Clock): Promise<boolean> {
    if (this.exited) return Promise.resolve(true);
    return new Promise<boolean>((resolve) => {
      const waiter = (): void => {
        clock.clearTimeout(timer);
        resolve(true);
      };
      const timer = clock.setTimeout(() => {
        const at = this.exitWaiters.indexOf(waiter);
        if (at !== -1) this.exitWaiters.splice(at, 1);
        resolve(false);
      }, ms);
      this.exitWaiters.push(waiter);
    });
  }
}
