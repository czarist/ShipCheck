import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { realClock } from '../../src/main/backend/clock';
import { killTree, runStopLadder, taskkillPath, type KillDeps } from '../../src/main/backend/ladder';
import { BackendProcess } from '../../src/main/backend/process';
import { STOP_GRACE_MS, STOP_KILL_WAIT_MS } from '../../src/main/constants';
import { FakeSpawner } from '../support/fake-child';
import { memoryLogger } from '../support/memory-logger';

beforeEach(() => {
  vi.useFakeTimers();
});
afterEach(() => {
  vi.useRealTimers();
});

const spec = { command: 'java', args: [], cwd: undefined, env: {}, platform: 'linux' as NodeJS.Platform };

function setup(platform: NodeJS.Platform = 'linux') {
  const log = memoryLogger();
  const groupKills: number[] = [];
  const taskkills: Array<{ file: string; args: string[] }> = [];
  const state = { groupError: undefined as Error | undefined, taskkillError: undefined as Error | undefined };
  const deps: KillDeps = {
    platform,
    systemRoot: 'D:\\Windows',
    killProcessGroup: (pid) => {
      groupKills.push(pid);
      if (state.groupError !== undefined) throw state.groupError;
    },
    runTaskkill: async (file, args) => {
      taskkills.push({ file, args });
      if (state.taskkillError !== undefined) throw state.taskkillError;
    },
    logger: log.logger,
    clock: realClock,
  };
  return { log, groupKills, taskkills, state, deps };
}

async function spawnChild(platform: NodeJS.Platform = 'linux') {
  const spawner = new FakeSpawner();
  const child = await BackendProcess.spawn({ ...spec, platform }, spawner.spawn, () => undefined);
  return { child, fake: spawner.last.child };
}

describe('the stop ladder (section 6.1, CP9, CP10)', () => {
  it('does nothing for a child that is already gone', async () => {
    const t = setup();
    const { child, fake } = await spawnChild();
    fake.emitExit(0);
    expect(await runStopLadder(child, t.deps)).toBe('already-exited');
    expect(fake.stdinEnded).toBe(false);
    expect(fake.signals).toEqual([]);
  });

  it('Linux: closes stdin and sends SIGTERM to the child (not the group), then waits for the exit', async () => {
    const t = setup('linux');
    const { child, fake } = await spawnChild();
    const stopping = runStopLadder(child, t.deps);
    await vi.advanceTimersByTimeAsync(2000);
    expect(fake.stdinEnded).toBe(true);
    expect(fake.signals).toEqual(['SIGTERM']);
    expect(t.groupKills).toEqual([]);
    fake.emitExit(0);
    expect(await stopping).toBe('graceful');
    expect(t.groupKills).toEqual([]);
    expect(t.taskkills).toEqual([]);
    expect(t.log.has('the backend stopped by itself')).toBe(true);
  });

  it('Windows: closes stdin and sends no signal (stdin is the only soft signal)', async () => {
    const t = setup('win32');
    const { child, fake } = await spawnChild('win32');
    const stopping = runStopLadder(child, t.deps);
    await vi.advanceTimersByTimeAsync(10);
    fake.emitExit(0);
    expect(await stopping).toBe('graceful');
    expect(fake.stdinEnded).toBe(true);
    expect(fake.signals).toEqual([]);
  });

  it('a backend that exits on stdin EOF alone (it ignores SIGTERM) stops within the grace without a kill', async () => {
    const t = setup('linux');
    const { child, fake } = await spawnChild();
    const stopping = runStopLadder(child, t.deps);
    await vi.advanceTimersByTimeAsync(STOP_GRACE_MS - 1);
    fake.emitExit(0);
    expect(await stopping).toBe('graceful');
    expect(t.groupKills).toEqual([]);
  });

  it('Linux: a backend that ignores stdin and SIGTERM is killed through its process group after STOP_GRACE_MS', async () => {
    const t = setup('linux');
    const { child, fake } = await spawnChild();
    const stopping = runStopLadder(child, t.deps);
    await vi.advanceTimersByTimeAsync(STOP_GRACE_MS - 1);
    expect(t.groupKills).toEqual([]);
    await vi.advanceTimersByTimeAsync(1);
    expect(t.groupKills).toEqual([5000]);
    fake.emitExit(null, 'SIGKILL');
    expect(await stopping).toBe('killed');
    expect(t.log.has('did not stop within the grace period')).toBe(true);
  });

  it('Windows: the kill is taskkill /PID <pid> /T /F by its full path, without a shell', async () => {
    const t = setup('win32');
    const { child, fake } = await spawnChild('win32');
    const stopping = runStopLadder(child, t.deps);
    await vi.advanceTimersByTimeAsync(STOP_GRACE_MS);
    expect(t.taskkills).toEqual([{ file: 'D:\\Windows\\System32\\taskkill.exe', args: ['/PID', '5000', '/T', '/F'] }]);
    expect(t.groupKills).toEqual([]);
    fake.emitExit(1);
    expect(await stopping).toBe('killed');
  });

  it('gives up with `stuck` when the process is still there STOP_KILL_WAIT_MS after the kill', async () => {
    const t = setup('linux');
    const { child } = await spawnChild();
    const stopping = runStopLadder(child, t.deps);
    await vi.advanceTimersByTimeAsync(STOP_GRACE_MS + STOP_KILL_WAIT_MS);
    expect(await stopping).toBe('stuck');
    expect(t.log.has('still alive after the forced kill')).toBe(true);
    expect(vi.getTimerCount()).toBe(0);
  });

  it('runs once: a second caller gets the same result and nothing is signalled twice', async () => {
    const t = setup('linux');
    const { child, fake } = await spawnChild();
    const first = runStopLadder(child, t.deps);
    const second = runStopLadder(child, t.deps);
    expect(second).toBe(first);
    await vi.advanceTimersByTimeAsync(10);
    fake.emitExit(0);
    expect(await first).toBe('graceful');
    expect(fake.signals).toEqual(['SIGTERM']);
  });

  it('honors shorter timings given by the caller', async () => {
    const t = setup('linux');
    const { child, fake } = await spawnChild();
    const stopping = runStopLadder(child, { ...t.deps, graceMs: 50, killWaitMs: 20 });
    await vi.advanceTimersByTimeAsync(50);
    expect(t.groupKills).toEqual([5000]);
    await vi.advanceTimersByTimeAsync(20);
    expect(await stopping).toBe('stuck');
    expect(fake.signals).toEqual(['SIGTERM']);
  });

  it('skips the kill when there is no pid', async () => {
    const t = setup('linux');
    const { child, fake } = await spawnChild();
    fake.pid = undefined;
    const stopping = runStopLadder(child, { ...t.deps, graceMs: 10, killWaitMs: 10 });
    await vi.advanceTimersByTimeAsync(20);
    expect(await stopping).toBe('stuck');
    expect(t.groupKills).toEqual([]);
  });
});

describe('killTree', () => {
  it('Linux: kills the group of the pid, as -pid', async () => {
    const t = setup('linux');
    await killTree(321, t.deps);
    expect(t.groupKills).toEqual([321]);
  });

  it('a group that is already gone (ESRCH) is not an error and is not logged as one', async () => {
    const t = setup('linux');
    t.state.groupError = Object.assign(new Error('kill ESRCH'), { code: 'ESRCH' });
    await expect(killTree(321, t.deps)).resolves.toBeUndefined();
    expect(t.log.has('WARN')).toBe(false);
  });

  it('any other failure is logged and swallowed (best effort)', async () => {
    const t = setup('linux');
    t.state.groupError = Object.assign(new Error('kill EPERM'), { code: 'EPERM' });
    await expect(killTree(321, t.deps)).resolves.toBeUndefined();
    expect(t.log.has('killing the process tree failed')).toBe(true);
    const w = setup('win32');
    w.state.taskkillError = new Error('exit 128');
    await expect(killTree(321, w.deps)).resolves.toBeUndefined();
    expect(w.log.has('killing the process tree failed')).toBe(true);
  });

  it('taskkillPath uses System32 under SystemRoot, with a default', () => {
    expect(taskkillPath('C:\\Windows')).toBe('C:\\Windows\\System32\\taskkill.exe');
    expect(taskkillPath(undefined)).toBe('C:\\Windows\\System32\\taskkill.exe');
  });
});

describe('a taskkill that hangs (Windows) cannot hang the ladder, a restart or a sweep', () => {
  const never = (): Promise<void> => new Promise<void>(() => undefined);

  it('killTree gives up on it after the kill timeout, logs it, and leaves no timer behind', async () => {
    const t = setup('win32');
    t.deps.runTaskkill = never;
    let done = false;
    const killing = killTree(321, { ...t.deps, killTimeoutMs: 700 }).then(() => {
      done = true;
    });
    await vi.advanceTimersByTimeAsync(699);
    expect(done).toBe(false);
    await vi.advanceTimersByTimeAsync(1);
    await killing;
    expect(done).toBe(true);
    expect(t.log.has('taskkill did not finish')).toBe(true);
    expect(vi.getTimerCount()).toBe(0);
  });

  it('the default limit is STOP_KILL_WAIT_MS', async () => {
    const t = setup('win32');
    t.deps.runTaskkill = never;
    const killing = killTree(321, t.deps);
    await vi.advanceTimersByTimeAsync(STOP_KILL_WAIT_MS);
    await killing;
    expect(t.log.has('taskkill did not finish')).toBe(true);
  });

  it('a taskkill that finishes in time leaves no timer and no complaint', async () => {
    const t = setup('win32');
    await killTree(321, t.deps);
    expect(t.taskkills).toHaveLength(1);
    expect(vi.getTimerCount()).toBe(0);
    expect(t.log.has('did not finish')).toBe(false);
  });

  it('a taskkill that fails after it was given up on is not an unhandled rejection', async () => {
    const t = setup('win32');
    let fail: (error: Error) => void = () => undefined;
    t.deps.runTaskkill = () => new Promise<void>((_resolve, reject) => (fail = reject));
    const unhandled = vi.fn();
    process.once('unhandledRejection', unhandled);
    const killing = killTree(321, { ...t.deps, killTimeoutMs: 50 });
    await vi.advanceTimersByTimeAsync(50);
    await killing;
    fail(new Error('too late'));
    await vi.advanceTimersByTimeAsync(10);
    process.off('unhandledRejection', unhandled);
    expect(unhandled).not.toHaveBeenCalled();
  });

  it('the ladder ends stuck exactly graceMs + killWaitMs after it began, however long the taskkill takes', async () => {
    const t = setup('win32');
    t.deps.runTaskkill = never;
    const { child } = await spawnChild('win32');
    let result: string | undefined;
    const stopping = runStopLadder(child, { ...t.deps, graceMs: 1000, killWaitMs: 500 }).then((value) => {
      result = value;
    });
    await vi.advanceTimersByTimeAsync(1000 + 499);
    expect(result).toBeUndefined();
    await vi.advanceTimersByTimeAsync(1);
    await stopping;
    expect(result).toBe('stuck');
    expect(t.log.has('still alive after the forced kill')).toBe(true);
  });

  it('the ladder reports killed as soon as the child is gone, without waiting for taskkill to return', async () => {
    const t = setup('win32');
    t.deps.runTaskkill = never;
    const { child, fake } = await spawnChild('win32');
    const stopping = runStopLadder(child, { ...t.deps, graceMs: 100, killWaitMs: 5000 });
    await vi.advanceTimersByTimeAsync(100);
    fake.emitExit(null, 'SIGKILL');
    expect(await stopping).toBe('killed');
  });
});

describe('killTree never signals a pid that is not a real child (never kill(-1))', () => {
  it.each([0, 1, -1, -5000, 1.5, Number.NaN, Number.POSITIVE_INFINITY])('pid %s: nothing is killed, and it is logged', async (pid) => {
    for (const platform of ['linux', 'win32'] as const) {
      const t = setup(platform);
      await killTree(pid, t.deps);
      expect(t.groupKills, `${platform} ${pid}`).toEqual([]);
      expect(t.taskkills, `${platform} ${pid}`).toEqual([]);
      expect(t.log.has('invalid pid')).toBe(true);
    }
  });

  it('the smallest real pid, 2, is killed', async () => {
    const t = setup('linux');
    await killTree(2, t.deps);
    expect(t.groupKills).toEqual([2]);
  });
});
