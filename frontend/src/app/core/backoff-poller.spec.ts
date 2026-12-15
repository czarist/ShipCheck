import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { BackoffPoller } from './backoff-poller';

beforeEach(() => {
  vi.useFakeTimers();
});

afterEach(() => {
  vi.useRealTimers();
});

/** Lets the promise a tick returned settle, without moving the clock. */
const settle = async (): Promise<void> => {
  for (let i = 0; i < 5; i++) await Promise.resolve();
};

describe('BackoffPoller', () => {
  it('calls tick after the base wait, then after twice as long, up to the longest wait', async () => {
    const calls: number[] = [];
    const poller = new BackoffPoller(
      10,
      40,
      10_000,
      async () => {
        calls.push(Date.now());
        return true;
      },
      () => undefined,
    );
    const start = Date.now();
    poller.start();
    await vi.advanceTimersByTimeAsync(10);
    await vi.advanceTimersByTimeAsync(20);
    await vi.advanceTimersByTimeAsync(40);
    await vi.advanceTimersByTimeAsync(40);
    expect(calls.map((at) => at - start)).toEqual([10, 30, 70, 110]);
    poller.dispose();
  });

  it('ends by itself when tick answers false, and can be started again', async () => {
    const tick = vi.fn(async () => false);
    const poller = new BackoffPoller(10, 40, 10_000, tick, () => undefined);
    poller.start();
    expect(poller.running).toBe(true);
    await vi.advanceTimersByTimeAsync(10);
    await settle();
    expect(poller.running).toBe(false);
    await vi.advanceTimersByTimeAsync(1000);
    expect(tick).toHaveBeenCalledTimes(1);
    poller.start();
    await vi.advanceTimersByTimeAsync(10);
    expect(tick).toHaveBeenCalledTimes(2);
  });

  it('keeps the wait that grew when it is started while it runs (the tick asks for polling again)', async () => {
    const tick = vi.fn(async () => true);
    const poller = new BackoffPoller(10, 80, 10_000, tick, () => undefined);
    poller.start();
    await vi.advanceTimersByTimeAsync(10);
    poller.start();
    await vi.advanceTimersByTimeAsync(10);
    expect(tick).toHaveBeenCalledTimes(1);
    await vi.advanceTimersByTimeAsync(10);
    expect(tick).toHaveBeenCalledTimes(2);
    poller.dispose();
  });

  it('gives up after the total wait and tells it once', async () => {
    const onGiveUp = vi.fn();
    const tick = vi.fn(async () => true);
    const poller = new BackoffPoller(10, 20, 100, tick, onGiveUp);
    poller.start();
    await vi.advanceTimersByTimeAsync(2000);
    expect(onGiveUp).toHaveBeenCalledTimes(1);
    expect(poller.running).toBe(false);
    // 10 + 20 + 20 + 20 + 20 = 90; the next wait of 20 would pass 100.
    expect(tick).toHaveBeenCalledTimes(5);
  });

  it('stops at once and ignores the answer of a call that was running', async () => {
    let finish: (again: boolean) => void = () => undefined;
    const tick = vi.fn(
      () =>
        new Promise<boolean>((resolve) => {
          finish = resolve;
        }),
    );
    const poller = new BackoffPoller(10, 40, 10_000, tick, () => undefined);
    poller.start();
    await vi.advanceTimersByTimeAsync(10);
    poller.stop();
    finish(true);
    await vi.advanceTimersByTimeAsync(1000);
    expect(tick).toHaveBeenCalledTimes(1);
    expect(poller.running).toBe(false);
  });

  it('stop before the first call cancels it', async () => {
    const tick = vi.fn(async () => true);
    const poller = new BackoffPoller(10, 40, 10_000, tick, () => undefined);
    poller.start();
    poller.stop();
    await vi.advanceTimersByTimeAsync(1000);
    expect(tick).not.toHaveBeenCalled();
  });

  it('ends when tick throws, tells it by onGiveUp, and raises no unhandled rejection', async () => {
    const tick = vi.fn(async () => {
      throw new Error('boom');
    });
    const onGiveUp = vi.fn();
    const poller = new BackoffPoller(10, 40, 10_000, tick, onGiveUp);
    poller.start();
    await vi.advanceTimersByTimeAsync(10);
    await settle();
    expect(poller.running).toBe(false);
    expect(onGiveUp).toHaveBeenCalledTimes(1);
    await vi.advanceTimersByTimeAsync(1000);
    expect(tick).toHaveBeenCalledTimes(1);
  });

  it('does not tell onGiveUp about a call that was stopped while it threw', async () => {
    let fail: (error: Error) => void = () => undefined;
    const tick = vi.fn(
      () =>
        new Promise<boolean>((_resolve, reject) => {
          fail = reject;
        }),
    );
    const onGiveUp = vi.fn();
    const poller = new BackoffPoller(10, 40, 10_000, tick, onGiveUp);
    poller.start();
    await vi.advanceTimersByTimeAsync(10);
    poller.stop();
    fail(new Error('late'));
    await settle();
    expect(onGiveUp).not.toHaveBeenCalled();
  });

  it('does nothing once disposed', async () => {
    const tick = vi.fn(async () => true);
    const poller = new BackoffPoller(10, 40, 10_000, tick, () => undefined);
    poller.dispose();
    poller.start();
    await vi.advanceTimersByTimeAsync(1000);
    expect(tick).not.toHaveBeenCalled();
    expect(poller.running).toBe(false);
  });
});
