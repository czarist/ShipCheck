import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { realClock } from '../../src/main/backend/clock';
import { ExternalSupervisor } from '../../src/main/backend/external';
import type { HealthAnswer, HealthRequester } from '../../src/main/backend/health';
import { HEALTH_INTERVAL_MS, START_TIMEOUT_MS } from '../../src/main/constants';
import type { BackendStatus } from '../../src/shared/types';
import { DOWN, MISSING, UP } from '../support/managed-harness';
import { memoryLogger } from '../support/memory-logger';

const TOKEN = 'dev-token-from-the-env-file_0123456789';

beforeEach(() => {
  vi.useFakeTimers();
});
afterEach(() => {
  vi.useRealTimers();
});

function build(answer: (token: string | undefined, index: number) => HealthAnswer, extra: { startTimeoutMs?: number } = {}) {
  const log = memoryLogger();
  const calls: Array<{ hostname: string; port: number; token: string | undefined }> = [];
  const request: HealthRequester = async (target, token) => {
    calls.push({ hostname: target.hostname, port: target.port, token });
    return answer(token, calls.length - 1);
  };
  const supervisor = new ExternalSupervisor({
    origin: 'http://backend:8080',
    hostname: 'backend',
    port: 8080,
    token: TOKEN,
    logger: log.logger,
    clock: realClock,
    request,
    ...extra,
  });
  const statuses: BackendStatus[] = [];
  supervisor.onStatus((status) => statuses.push(status));
  const states = () => statuses.map((s) => (s.state === 'failed' ? `failed:${s.code}` : s.state));
  const settle = async () => {
    for (let i = 0; i < 6; i += 1) await vi.advanceTimersByTimeAsync(0);
  };
  return { supervisor, log, calls, statuses, states, settle };
}

describe('external mode (section 2.1)', () => {
  it('runs the readiness wait once against the configured host and port, with the shared token, then reports ready', async () => {
    const t = build((token) => (token === undefined ? MISSING : UP));
    await t.supervisor.prepare();
    await t.supervisor.start();
    await t.settle();
    expect(t.states()).toEqual(['starting', 'ready']);
    expect(t.calls).toEqual([
      { hostname: 'backend', port: 8080, token: undefined },
      { hostname: 'backend', port: 8080, token: TOKEN },
    ]);
    expect(t.supervisor.mode).toBe('external');
    expect(t.supervisor.getOrigin()).toBe('http://backend:8080');
    expect(t.supervisor.getConnection()).toEqual({ baseUrl: 'http://backend:8080/api/v1', token: TOKEN });
  });

  it('has no connection before ready', async () => {
    const t = build(() => DOWN);
    expect(t.supervisor.getConnection()).toBeUndefined();
    expect(t.supervisor.getStatus()).toEqual({ state: 'starting' });
  });

  it('keeps the token out of the logs', async () => {
    const t = build((token) => (token === undefined ? MISSING : UP));
    await t.supervisor.prepare();
    t.log.logger.info('test', `the dev token is ${TOKEN}`);
    expect(t.log.text()).not.toContain(TOKEN);
  });

  it('keeps polling while the backend boots (nothing listening, 503), then connects', async () => {
    const t = build((token, index) => (index < 3 ? { kind: 'unreachable', reason: 'ECONNREFUSED' } : token === undefined ? MISSING : index < 6 ? DOWN : UP));
    await t.supervisor.start();
    await t.settle();
    expect(t.states()).toEqual(['starting']);
    await vi.advanceTimersByTimeAsync(HEALTH_INTERVAL_MS * 10);
    expect(t.states()).toEqual(['starting', 'ready']);
  });

  it('a 200 without credentials is contract_mismatch', async () => {
    const t = build(() => UP);
    await t.supervisor.start();
    await t.settle();
    expect(t.supervisor.getStatus()).toEqual({ state: 'failed', code: 'backend.contract_mismatch', params: { status: 200 } });
    expect(t.calls.map((call) => call.token)).toEqual([undefined]);
  });

  it('never ready within the budget is start_timeout with the seconds, and the retry starts the wait again', async () => {
    const t = build((token) => (token === undefined ? MISSING : DOWN));
    await t.supervisor.start();
    await vi.advanceTimersByTimeAsync(START_TIMEOUT_MS);
    expect(t.supervisor.getStatus()).toEqual({ state: 'failed', code: 'backend.start_timeout', params: { seconds: 60 } });
    t.calls.length = 0;
    await t.supervisor.restart();
    await t.settle();
    expect(t.states().slice(-2)).toEqual(['failed:backend.start_timeout', 'starting']);
    expect(t.calls.length).toBeGreaterThan(0);
  });

  it('honors a shorter budget given by the caller', async () => {
    const t = build(() => DOWN, { startTimeoutMs: 5000 });
    await t.supervisor.start();
    await vi.advanceTimersByTimeAsync(5000);
    expect(t.supervisor.getStatus()).toEqual({ state: 'failed', code: 'backend.start_timeout', params: { seconds: 5 } });
  });

  it('restart is ignored unless the state is failed', async () => {
    const t = build((token) => (token === undefined ? MISSING : UP));
    await t.supervisor.start();
    await t.settle();
    const before = t.calls.length;
    await t.supervisor.restart();
    await t.settle();
    expect(t.calls.length).toBe(before);
    expect(t.states()).toEqual(['starting', 'ready']);
  });
});

describe('external mode starts, restarts and stops nothing', () => {
  it('stop ends the wait without a failure and reports stopping', async () => {
    const t = build((token) => (token === undefined ? MISSING : DOWN));
    await t.supervisor.start();
    await t.settle();
    await t.supervisor.stop('quit');
    await vi.advanceTimersByTimeAsync(START_TIMEOUT_MS * 2);
    expect(t.states()).toEqual(['starting', 'stopping']);
    expect(vi.getTimerCount()).toBe(0);
  });

  it('nothing starts after a stop', async () => {
    const t = build(() => MISSING);
    await t.supervisor.stop('quit');
    await t.supervisor.start();
    await t.supervisor.restart();
    await t.settle();
    expect(t.calls).toEqual([]);
    expect(t.supervisor.getStatus()).toEqual({ state: 'stopping' });
  });

  it('never reports an origin change', () => {
    const t = build(() => MISSING);
    const listener = vi.fn();
    t.supervisor.onOriginChange(listener);
    expect(listener).not.toHaveBeenCalled();
  });
});

describe('external mode: the intervals and the default clock', () => {
  it('uses the intervals it is given for the poll and for each request', async () => {
    const timeouts: number[] = [];
    const stamps: number[] = [];
    const supervisor = new ExternalSupervisor({
      origin: 'http://backend:8080',
      hostname: 'backend',
      port: 8080,
      token: TOKEN,
      logger: memoryLogger().logger,
      healthIntervalMs: 1000,
      healthRequestTimeoutMs: 321,
      request: async (_target, token, timeoutMs) => {
        timeouts.push(timeoutMs);
        stamps.push(Date.now());
        return token === undefined ? MISSING : DOWN;
      },
    });
    await supervisor.start();
    await vi.advanceTimersByTimeAsync(3500);
    await supervisor.stop('quit');
    expect(timeouts.length).toBeGreaterThanOrEqual(4);
    expect(new Set(timeouts)).toEqual(new Set([321]));
    // After the first two requests (phase 1, then the first with the token) one request per second.
    const gaps = stamps.slice(2).map((at, index) => at - (stamps[index + 1] as number));
    expect(gaps.every((gap) => gap === 1000)).toBe(true);
  });

  it('a timeout after stop() is not reported as a failure', async () => {
    const t = build((token) => (token === undefined ? MISSING : DOWN), { startTimeoutMs: 3000 });
    await t.supervisor.start();
    await vi.advanceTimersByTimeAsync(1000);
    await t.supervisor.stop('quit');
    await vi.advanceTimersByTimeAsync(10_000);
    expect(t.states()).toEqual(['starting', 'stopping']);
    expect(t.log.has('did not become ready')).toBe(false);
  });

  it('a timeout is backend.start_timeout with the number of seconds, and a retry waits again', async () => {
    let up = false;
    const t = build((token) => (token === undefined ? MISSING : up ? UP : DOWN), { startTimeoutMs: 2000 });
    await t.supervisor.start();
    await vi.advanceTimersByTimeAsync(2500);
    expect(t.statuses.at(-1)).toEqual({ state: 'failed', code: 'backend.start_timeout', params: { seconds: 2 } });
    up = true;
    await t.supervisor.restart();
    await vi.advanceTimersByTimeAsync(500);
    expect(t.states()).toEqual(['starting', 'failed:backend.start_timeout', 'starting', 'ready']);
  });
});
