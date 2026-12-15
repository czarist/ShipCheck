// The thin real implementations behind the injected seams: the abortable sleep, the process-group
// kill and the taskkill runner. Everything else in backend/ is tested against fakes; these three are
// exercised against the operating system (on a throw-away child process of this test).
import { spawn } from 'node:child_process';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { realClock, sleep } from '../../src/main/backend/clock';
import { realKillGroup, realRunTaskkill } from '../../src/main/backend/ladder';

afterEach(() => {
  vi.useRealTimers();
});

describe('sleep', () => {
  it('resolves true after the time has passed', async () => {
    expect(await sleep(realClock, 5)).toBe(true);
  });

  it('resolves false at once when the signal is already aborted, and sets no timer', async () => {
    vi.useFakeTimers();
    const controller = new AbortController();
    controller.abort();
    expect(await sleep(realClock, 60_000, controller.signal)).toBe(false);
    expect(vi.getTimerCount()).toBe(0);
  });

  it('resolves false when the signal aborts during the wait, and clears the timer', async () => {
    vi.useFakeTimers();
    const controller = new AbortController();
    const waiting = sleep(realClock, 60_000, controller.signal);
    expect(vi.getTimerCount()).toBe(1);
    controller.abort();
    expect(await waiting).toBe(false);
    expect(vi.getTimerCount()).toBe(0);
  });

  it('removes its abort listener once the time has passed', async () => {
    vi.useFakeTimers();
    const controller = new AbortController();
    const waiting = sleep(realClock, 1000, controller.signal);
    await vi.advanceTimersByTimeAsync(1000);
    expect(await waiting).toBe(true);
    controller.abort(); // nothing is listening any more, and nothing throws
  });
});

describe('realKillGroup', () => {
  it.skipIf(process.platform === 'win32')('kills a process group with SIGKILL, grandchildren included', async () => {
    // A group leader (detached, as the supervisor spawns the backend) that has a child of its own.
    const leader = spawn(
      process.execPath,
      ['-e', "require('node:child_process').spawn(process.execPath, ['-e', 'setInterval(()=>{},1000)'], { stdio: 'ignore' }); setInterval(()=>{},1000)"],
      { detached: true, stdio: 'ignore' },
    );
    const exited = new Promise<string | null>((resolve) => leader.once('exit', (_code, signal) => resolve(signal)));
    await new Promise<void>((resolve) => leader.once('spawn', () => resolve()));
    expect(leader.pid).toBeGreaterThan(1);
    realKillGroup(leader.pid as number);
    expect(await exited).toBe('SIGKILL');
  });
});

describe('realKillGroup refuses a pid that is not a real child', () => {
  it.each([0, 1, -1, -5000, 1.5, Number.NaN, Number.POSITIVE_INFINITY])('pid %s throws and signals nothing', (pid) => {
    const kill = vi.spyOn(process, 'kill').mockImplementation(() => true);
    expect(() => realKillGroup(pid)).toThrow(RangeError);
    expect(kill).not.toHaveBeenCalled();
  });
});

describe('realRunTaskkill', () => {
  it('resolves when the program exits 0 and passes it the arguments', async () => {
    await expect(
      realRunTaskkill(process.execPath, ['-e', "process.exit(process.argv[1] === 'wanted' ? 0 : 1)", 'wanted']),
    ).resolves.toBeUndefined();
  });

  it('rejects when the program exits non-zero', async () => {
    await expect(realRunTaskkill(process.execPath, ['-e', 'process.exit(3)'])).rejects.toMatchObject({ code: 3 });
  });

  it('rejects when the program does not exist', async () => {
    await expect(realRunTaskkill('/nonexistent/taskkill.exe', [])).rejects.toMatchObject({ code: 'ENOENT' });
  });
});
