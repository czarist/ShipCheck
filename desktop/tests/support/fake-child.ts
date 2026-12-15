import type { SpawnOptions } from 'node:child_process';
import { EventEmitter } from 'node:events';
import { PassThrough, Writable } from 'node:stream';
import type { ChildLike, SpawnFunction } from '../../src/main/backend/process';

/** A child process under the test's control: nothing happens until the test says so. */
export class FakeChild extends EventEmitter implements ChildLike {
  pid: number | undefined;
  readonly stdout = new PassThrough();
  readonly stderr = new PassThrough();
  readonly signals: Array<NodeJS.Signals | number | undefined> = [];
  stdinEnded = false;
  /** When set, `kill` throws it (a child that is already gone). */
  killError: Error | undefined;
  /** When set, `stdin.end()` throws it. */
  stdinEndError: Error | undefined;
  readonly stdin: Writable;

  constructor(pid: number | undefined = 4242) {
    super();
    this.pid = pid;
    const self = this;
    this.stdin = new Writable({
      write(_chunk, _encoding, callback) {
        callback();
      },
      final(callback) {
        self.stdinEnded = true;
        callback();
      },
    });
    const end = this.stdin.end.bind(this.stdin);
    this.stdin.end = ((...args: unknown[]) => {
      if (self.stdinEndError !== undefined) throw self.stdinEndError;
      return (end as (...a: unknown[]) => Writable)(...args);
    }) as Writable['end'];
  }

  kill(signal?: NodeJS.Signals | number): boolean {
    this.signals.push(signal);
    if (this.killError !== undefined) throw this.killError;
    return true;
  }

  emitSpawn(): void {
    this.emit('spawn');
  }

  emitExit(code: number | null, signal: NodeJS.Signals | null = null): void {
    this.emit('exit', code, signal);
  }

  emitClose(code: number | null = null, signal: NodeJS.Signals | null = null): void {
    this.emit('close', code, signal);
  }

  emitError(error: Error): void {
    this.emit('error', error);
  }
}

export interface SpawnCall {
  command: string;
  args: string[];
  options: SpawnOptions;
  child: FakeChild;
}

/**
 * A `spawn` that makes `FakeChild`ren. By default each one reports `spawn` on the next tick; a
 * `plan` entry can instead fail the spawn (`error`), throw (`throws`) or leave it to the test
 * (`manual`). Entries are consumed in order; once they are used up the default applies.
 */
export class FakeSpawner {
  readonly calls: SpawnCall[] = [];
  plan: Array<{ error?: NodeJS.ErrnoException; throws?: Error; manual?: boolean; pid?: number }> = [];
  private nextPid = 5000;

  readonly spawn: SpawnFunction = (command, args, options) => {
    const step = this.plan.shift();
    if (step?.throws !== undefined) throw step.throws;
    const child = new FakeChild(step?.pid ?? this.nextPid++);
    this.calls.push({ command, args, options, child });
    if (step?.error !== undefined) {
      const error = step.error;
      child.pid = undefined;
      process.nextTick(() => child.emitError(error));
    } else if (step?.manual !== true) {
      process.nextTick(() => child.emitSpawn());
    }
    return child;
  };

  get last(): SpawnCall {
    const call = this.calls[this.calls.length - 1];
    if (call === undefined) throw new Error('nothing was spawned');
    return call;
  }
}

export function errnoError(code: string, message = code): NodeJS.ErrnoException {
  return Object.assign(new Error(message), { code });
}
