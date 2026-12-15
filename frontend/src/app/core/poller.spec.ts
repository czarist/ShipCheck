import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { Poller } from './poller';

beforeEach(() => vi.useFakeTimers());
afterEach(() => vi.useRealTimers());

describe('Poller', () => {
  it('calls tick one interval after start, then again after each call that answers true', async () => {
    const tick = vi.fn(() => Promise.resolve(true));
    const poller = new Poller(1000, tick);
    poller.start();
    expect(tick).not.toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(999);
    expect(tick).not.toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(1);
    expect(tick).toHaveBeenCalledTimes(1);
    await vi.advanceTimersByTimeAsync(3000);
    expect(tick).toHaveBeenCalledTimes(4);
    poller.stop();
  });

  it('stops by itself when tick answers false', async () => {
    const tick = vi.fn(() => Promise.resolve(false));
    new Poller(10, tick).start();
    await vi.advanceTimersByTimeAsync(100);
    expect(tick).toHaveBeenCalledTimes(1);
  });

  it('never runs two ticks at once: the next one is scheduled when the previous one has finished', async () => {
    let finish: (again: boolean) => void = () => undefined;
    let running = 0;
    let peak = 0;
    const tick = vi.fn(() => {
      running += 1;
      peak = Math.max(peak, running);
      return new Promise<boolean>((resolve) => {
        finish = (again) => {
          running -= 1;
          resolve(again);
        };
      });
    });
    const poller = new Poller(10, tick);
    poller.start();
    await vi.advanceTimersByTimeAsync(100);
    expect(tick).toHaveBeenCalledTimes(1);
    finish(true);
    await vi.advanceTimersByTimeAsync(10);
    expect(tick).toHaveBeenCalledTimes(2);
    expect(peak).toBe(1);
    poller.stop();
  });

  it('stop ends it at once, and what a call that was still running returns is ignored', async () => {
    let finish: (again: boolean) => void = () => undefined;
    const tick = vi.fn(() => new Promise<boolean>((resolve) => (finish = resolve)));
    const poller = new Poller(10, tick);
    poller.start();
    await vi.advanceTimersByTimeAsync(10);
    poller.stop();
    finish(true);
    await vi.advanceTimersByTimeAsync(100);
    expect(tick).toHaveBeenCalledTimes(1);

    const idle = new Poller(10, tick);
    idle.start();
    idle.stop();
    await vi.advanceTimersByTimeAsync(100);
    expect(tick).toHaveBeenCalledTimes(1);
  });

  it('start again restarts the wait instead of adding a second timer', async () => {
    const tick = vi.fn(() => Promise.resolve(false));
    const poller = new Poller(100, tick);
    poller.start();
    await vi.advanceTimersByTimeAsync(60);
    poller.start();
    await vi.advanceTimersByTimeAsync(60);
    expect(tick).not.toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(40);
    expect(tick).toHaveBeenCalledTimes(1);
  });

  it('dispose ends it for good: a start that comes later, as from a late answer, does nothing', async () => {
    const tick = vi.fn(() => Promise.resolve(true));
    const poller = new Poller(10, tick);
    poller.start();
    poller.dispose();
    poller.start();
    await vi.advanceTimersByTimeAsync(100);
    expect(tick).not.toHaveBeenCalled();
  });

  it('ends the polling when tick throws, without an unhandled rejection', async () => {
    const tick = vi.fn(() => Promise.reject(new Error('boom')));
    new Poller(10, tick).start();
    await vi.advanceTimersByTimeAsync(100);
    expect(tick).toHaveBeenCalledTimes(1);
  });
});
