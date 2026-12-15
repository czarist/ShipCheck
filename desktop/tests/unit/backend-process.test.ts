import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { BackendOutput } from '../../src/main/backend/backend-log';
import { realClock } from '../../src/main/backend/clock';
import {
  BackendProcess,
  DRAIN_MS,
  exitCodeOf,
  SpawnError,
  type SpawnFunction,
  type SpawnSpec,
} from '../../src/main/backend/process';
import { errnoError, FakeChild, FakeSpawner } from '../support/fake-child';

const spec: SpawnSpec = {
  command: '/opt/jre/bin/java',
  args: ['-jar', '/opt/app.jar'],
  cwd: '/opt/backend',
  env: { A: '1' },
  platform: 'linux',
};

const noProblem = () => undefined;

beforeEach(() => {
  vi.useFakeTimers();
});
afterEach(() => {
  vi.useRealTimers();
});

describe('spawning (section 2.6)', () => {
  it('spawns without a shell, hidden, with three pipes, its own process group on Linux and the given cwd and environment', async () => {
    const spawner = new FakeSpawner();
    const child = await BackendProcess.spawn(spec, spawner.spawn, noProblem);
    expect(spawner.calls).toHaveLength(1);
    expect(spawner.last.command).toBe('/opt/jre/bin/java');
    expect(spawner.last.args).toEqual(['-jar', '/opt/app.jar']);
    expect(spawner.last.options).toEqual({
      shell: false,
      windowsHide: true,
      stdio: ['pipe', 'pipe', 'pipe'],
      detached: true,
      cwd: '/opt/backend',
      env: { A: '1' },
    });
    expect(child.pid).toBe(5000);
    expect(child.exited).toBe(false);
  });

  it('does not detach on Windows and omits cwd when there is none (spawn-dev)', async () => {
    const spawner = new FakeSpawner();
    await BackendProcess.spawn({ ...spec, platform: 'win32', cwd: undefined }, spawner.spawn, noProblem);
    expect(spawner.last.options.detached).toBe(false);
    expect('cwd' in spawner.last.options).toBe(false);
  });

  it.each(['ENOENT', 'EACCES'])('a %s from the system is a SpawnError', async (code) => {
    const spawner = new FakeSpawner();
    spawner.plan.push({ error: errnoError(code, `spawn ${code}`) });
    const failure = await BackendProcess.spawn(spec, spawner.spawn, noProblem).catch((error: unknown) => error);
    expect(failure).toBeInstanceOf(SpawnError);
    expect((failure as SpawnError).message).toBe(`spawn ${code}`);
    expect(((failure as SpawnError).cause as NodeJS.ErrnoException).code).toBe(code);
  });

  it('an exception thrown by spawn itself is a SpawnError too', async () => {
    const spawner = new FakeSpawner();
    spawner.plan.push({ throws: new TypeError('bad argument') });
    await expect(BackendProcess.spawn(spec, spawner.spawn, noProblem)).rejects.toBeInstanceOf(SpawnError);
    spawner.plan.push({ throws: 'a string' as unknown as Error });
    await expect(BackendProcess.spawn(spec, spawner.spawn, noProblem)).rejects.toThrow('a string');
  });

  it('an error after the spawn is reported as a problem, not thrown', async () => {
    const problems: string[] = [];
    const spawner = new FakeSpawner();
    const child = await BackendProcess.spawn(spec, spawner.spawn, (message) => problems.push(message));
    spawner.last.child.emitError(new Error('kill EPERM'));
    spawner.last.child.stdin.emit('error', new Error('write EPIPE'));
    expect(problems).toEqual(['child error: kill EPERM', 'stdin error: write EPIPE']);
    expect(child.exited).toBe(false);
  });
});

describe('exit', () => {
  it('records the exit code and signal, and resolves `exit` once', async () => {
    const spawner = new FakeSpawner();
    const child = await BackendProcess.spawn(spec, spawner.spawn, noProblem);
    spawner.last.child.emitExit(78);
    expect(await child.exit).toEqual({ code: 78, signal: null });
    expect(child.exited).toBe(true);
    expect(child.exitInfo).toEqual({ code: 78, signal: null });
    expect(exitCodeOf(child.exitInfo)).toBe(78);
  });

  it('exitCode is -1 for a signal and for nothing at all', async () => {
    const spawner = new FakeSpawner();
    const child = await BackendProcess.spawn(spec, spawner.spawn, noProblem);
    spawner.last.child.emitExit(null, 'SIGKILL');
    expect(exitCodeOf(await child.exit)).toBe(-1);
    expect(exitCodeOf(undefined)).toBe(-1);
  });

  it('waitForExit is true at once when the process is gone, true when it exits in time, false when it does not', async () => {
    const spawner = new FakeSpawner();
    const child = await BackendProcess.spawn(spec, spawner.spawn, noProblem);

    const stays = child.waitForExit(1000, realClock);
    await vi.advanceTimersByTimeAsync(1000);
    expect(await stays).toBe(false);
    expect(vi.getTimerCount()).toBe(0);

    const leaves = child.waitForExit(1000, realClock);
    await vi.advanceTimersByTimeAsync(400);
    spawner.last.child.emitExit(0);
    expect(await leaves).toBe(true);
    expect(vi.getTimerCount()).toBe(0);

    expect(await child.waitForExit(1000, realClock)).toBe(true);
  });
});

describe('stopping signals', () => {
  it('closeStdin ends the stdin pipe: the lifeline', async () => {
    const spawner = new FakeSpawner();
    const child = await BackendProcess.spawn(spec, spawner.spawn, noProblem);
    child.closeStdin();
    await vi.advanceTimersByTimeAsync(0);
    expect(spawner.last.child.stdinEnded).toBe(true);
  });

  it('a stdin that cannot be closed, or a signal that cannot be sent, is a problem and not an exception', async () => {
    const problems: string[] = [];
    const spawner = new FakeSpawner();
    const child = await BackendProcess.spawn(spec, spawner.spawn, (message) => problems.push(message));
    spawner.last.child.stdinEndError = new Error('already closed');
    spawner.last.child.killError = new Error('ESRCH');
    expect(() => child.closeStdin()).not.toThrow();
    expect(() => child.signal('SIGTERM')).not.toThrow();
    expect(problems).toHaveLength(2);
    expect(problems[0]).toContain('closing stdin failed');
    expect(problems[1]).toContain('signal SIGTERM failed');
  });

  it('signal sends the signal to the child', async () => {
    const spawner = new FakeSpawner();
    const child = await BackendProcess.spawn(spec, spawner.spawn, noProblem);
    child.signal('SIGTERM');
    expect(spawner.last.child.signals).toEqual(['SIGTERM']);
  });
});

class RecordingOutput implements BackendOutput {
  readonly chunks: Array<[string, string]> = [];
  flushes = 0;
  write(stream: 'stdout' | 'stderr', chunk: Buffer | string): void {
    this.chunks.push([stream, chunk.toString()]);
  }
  flush(): void {
    this.flushes += 1;
  }
  addSecret(): void {
    // not needed here
  }
}

describe('the output pipes', () => {
  it('forwards stdout and stderr, and flushes when the pipes close', async () => {
    const spawner = new FakeSpawner();
    const child = await BackendProcess.spawn(spec, spawner.spawn, noProblem);
    const output = new RecordingOutput();
    child.attachOutput(output, realClock);
    spawner.last.child.stdout.write('out\n');
    spawner.last.child.stderr.write('err\n');
    await vi.advanceTimersByTimeAsync(0);
    expect(output.chunks).toEqual([['stdout', 'out\n'], ['stderr', 'err\n']]);
    spawner.last.child.emitExit(0);
    spawner.last.child.emitClose(0);
    expect(output.flushes).toBe(1);
  });

  it('a grandchild that keeps the pipes open does not keep the log open: they are drained shortly after the exit', async () => {
    const spawner = new FakeSpawner();
    const child = await BackendProcess.spawn(spec, spawner.spawn, noProblem);
    const output = new RecordingOutput();
    child.attachOutput(output, realClock);
    spawner.last.child.emitExit(1); // 'close' never comes
    await vi.advanceTimersByTimeAsync(0);
    spawner.last.child.stdout.write('last words\n');
    await vi.advanceTimersByTimeAsync(DRAIN_MS - 1);
    expect(output.chunks).toEqual([['stdout', 'last words\n']]);
    expect(output.flushes).toBe(0);
    await vi.advanceTimersByTimeAsync(1);
    expect(output.flushes).toBe(1);
    expect(spawner.last.child.stdout.destroyed).toBe(true);
    expect(spawner.last.child.stderr.destroyed).toBe(true);
    // A later close does not flush twice.
    spawner.last.child.emitClose(1);
    expect(output.flushes).toBe(1);
  });

  it('survives a pipe error and a child without pipes', async () => {
    const spawner = new FakeSpawner();
    const child = await BackendProcess.spawn(spec, spawner.spawn, noProblem);
    child.attachOutput(new RecordingOutput(), realClock);
    expect(() => spawner.last.child.stdout.emit('error', new Error('EIO'))).not.toThrow();

    const bare = new FakeChild(77) as unknown as { stdout: null; stderr: null; stdin: null };
    bare.stdout = null;
    bare.stderr = null;
    bare.stdin = null;
    const bareSpawn: SpawnFunction = () => {
      process.nextTick(() => (bare as unknown as FakeChild).emitSpawn());
      return bare as unknown as FakeChild;
    };
    const process2 = await BackendProcess.spawn(spec, bareSpawn, noProblem);
    expect(() => {
      process2.attachOutput(new RecordingOutput(), realClock);
      process2.closeStdin();
    }).not.toThrow();
  });
});
