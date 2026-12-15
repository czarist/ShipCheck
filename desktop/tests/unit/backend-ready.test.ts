import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { realClock } from '../../src/main/backend/clock';
import type { HealthAnswer, HealthRequester } from '../../src/main/backend/health';
import { waitUntilReady, type ReadyWait } from '../../src/main/backend/ready';
import { HEALTH_INTERVAL_MS, HEALTH_REQUEST_TIMEOUT_MS, START_TIMEOUT_MS } from '../../src/main/constants';

const TOKEN = 'T'.repeat(43);
const missing: HealthAnswer = { kind: 'answer', status: 401, json: { code: 'auth.token_missing' } };
const up: HealthAnswer = { kind: 'answer', status: 200, json: { status: 'UP' } };
const down: HealthAnswer = { kind: 'answer', status: 503, json: { status: 'DOWN' } };
const refused: HealthAnswer = { kind: 'unreachable', reason: 'ECONNREFUSED' };

interface Call {
  token: string | undefined;
  timeoutMs: number;
  at: number;
}

beforeEach(() => {
  vi.useFakeTimers();
});
afterEach(() => {
  vi.useRealTimers();
});

/** A requester that plays `script` in order (the last answer repeats) and records every call. */
function scripted(script: HealthAnswer[], calls: Call[]): HealthRequester {
  let index = 0;
  return async (_target, token, timeoutMs) => {
    calls.push({ token, timeoutMs, at: Date.now() });
    return script[Math.min(index++, script.length - 1)] as HealthAnswer;
  };
}

function wait(overrides: Partial<ReadyWait> & { request: HealthRequester }): ReadyWait {
  return {
    target: { hostname: '127.0.0.1', port: 41234 },
    token: TOKEN,
    deadline: Date.now() + START_TIMEOUT_MS,
    isAlive: () => true,
    signal: new AbortController().signal,
    clock: realClock,
    ...overrides,
  };
}

describe('the two phases (section 3, CP5)', () => {
  it('sends no credentials until the first 401 auth.token_missing, then the token at once', async () => {
    const calls: Call[] = [];
    const outcome = await waitUntilReady(wait({ request: scripted([missing, up], calls) }));
    expect(outcome).toEqual({ kind: 'ready' });
    expect(calls.map((call) => call.token)).toEqual([undefined, TOKEN]);
    expect(calls[1]?.at).toBe(calls[0]?.at); // the first phase 2 request follows the 401 at once
    expect(calls.every((call) => call.timeoutMs === HEALTH_REQUEST_TIMEOUT_MS)).toBe(true);
  });

  it('keeps polling every HEALTH_INTERVAL_MS while nothing answers, without a token', async () => {
    const calls: Call[] = [];
    const pending = waitUntilReady(wait({ request: scripted([refused, refused, refused, missing, down, down, up], calls) }));
    await vi.advanceTimersByTimeAsync(HEALTH_INTERVAL_MS * 10);
    expect(await pending).toEqual({ kind: 'ready' });
    expect(calls.map((call) => call.token)).toEqual([undefined, undefined, undefined, undefined, TOKEN, TOKEN, TOKEN]);
    const gaps = calls.slice(1).map((call, index) => call.at - (calls[index] as Call).at);
    expect(gaps).toEqual([HEALTH_INTERVAL_MS, HEALTH_INTERVAL_MS, HEALTH_INTERVAL_MS, 0, HEALTH_INTERVAL_MS, HEALTH_INTERVAL_MS]);
  });

  it('never goes back to phase 1: a refused connection after the 401 keeps the token phase', async () => {
    const calls: Call[] = [];
    const pending = waitUntilReady(wait({ request: scripted([missing, refused, up], calls) }));
    await vi.advanceTimersByTimeAsync(HEALTH_INTERVAL_MS * 3);
    expect(await pending).toEqual({ kind: 'ready' });
    expect(calls.map((call) => call.token)).toEqual([undefined, TOKEN, TOKEN]);
  });

  it('a 200 without credentials is a contract violation, and the token was never sent', async () => {
    const calls: Call[] = [];
    const outcome = await waitUntilReady(wait({ request: scripted([up], calls) }));
    expect(outcome).toEqual({ kind: 'violation', status: 200 });
    expect(calls.map((call) => call.token)).toEqual([undefined]);
  });

  it('an unrelated web server (404 in phase 1) is a violation, the token never sent', async () => {
    const calls: Call[] = [];
    const outcome = await waitUntilReady(wait({ request: scripted([{ kind: 'answer', status: 404, json: undefined }], calls) }));
    expect(outcome).toEqual({ kind: 'violation', status: 404 });
    expect(calls.map((call) => call.token)).toEqual([undefined]);
  });

  it('a 401 in phase 2 (the server does not accept its own token) is a violation', async () => {
    const calls: Call[] = [];
    const invalid: HealthAnswer = { kind: 'answer', status: 401, json: { code: 'auth.token_invalid' } };
    expect(await waitUntilReady(wait({ request: scripted([missing, invalid], calls) }))).toEqual({ kind: 'violation', status: 401 });
  });
});

describe('what ends the wait', () => {
  it('the child exiting wins over an answer still in flight, and the token is not sent', async () => {
    const calls: Call[] = [];
    let alive = true;
    const request: HealthRequester = async (_target, token, timeoutMs) => {
      calls.push({ token, timeoutMs, at: Date.now() });
      alive = false; // the child exits while the 401 is on its way
      return missing;
    };
    const outcome = await waitUntilReady(wait({ request, isAlive: () => alive }));
    expect(outcome).toEqual({ kind: 'exited' });
    expect(calls.map((call) => call.token)).toEqual([undefined]);
  });

  it('a child that is already dead is never sent a request', async () => {
    const calls: Call[] = [];
    const outcome = await waitUntilReady(wait({ request: scripted([missing], calls), isAlive: () => false }));
    expect(outcome).toEqual({ kind: 'exited' });
    expect(calls).toEqual([]);
  });

  it('the exit event ends a request in flight and the pause between requests at once', async () => {
    let resolveExit: (value: unknown) => void = () => undefined;
    const childExit = new Promise((resolve) => {
      resolveExit = resolve;
    });
    let seenSignal: AbortSignal | undefined;
    const request: HealthRequester = (_target, _token, _timeout, signal) =>
      new Promise<HealthAnswer>((resolve) => {
        seenSignal = signal;
        signal.addEventListener('abort', () => resolve({ kind: 'unreachable', reason: 'aborted' }));
      });
    const pending = waitUntilReady(wait({ request, childExit }));
    await vi.advanceTimersByTimeAsync(10);
    resolveExit(undefined);
    expect(await pending).toEqual({ kind: 'exited' });
    expect(seenSignal?.aborted).toBe(true);
  });

  it('the cycle budget ends the wait with a timeout, also in the middle of a request', async () => {
    const request: HealthRequester = (_target, _token, _timeout, signal) =>
      new Promise<HealthAnswer>((resolve) => {
        signal.addEventListener('abort', () => resolve({ kind: 'unreachable', reason: 'aborted' }));
      });
    const pending = waitUntilReady(wait({ request, deadline: Date.now() + 5000 }));
    await vi.advanceTimersByTimeAsync(5000);
    expect(await pending).toEqual({ kind: 'timeout' });
  });

  it('keeps polling until the budget is spent when the server is never ready', async () => {
    const calls: Call[] = [];
    const pending = waitUntilReady(wait({ request: scripted([missing, down], calls), deadline: Date.now() + 1000 }));
    await vi.advanceTimersByTimeAsync(1000);
    expect(await pending).toEqual({ kind: 'timeout' });
    expect(calls.length).toBeGreaterThan(3);
  });

  it('a budget that is already spent sends nothing', async () => {
    const calls: Call[] = [];
    const outcome = await waitUntilReady(wait({ request: scripted([missing], calls), deadline: Date.now() - 1 }));
    expect(outcome).toEqual({ kind: 'timeout' });
    expect(calls).toEqual([]);
  });

  it('a stop request ends the wait, before and during it', async () => {
    const calls: Call[] = [];
    const early = new AbortController();
    early.abort();
    expect(await waitUntilReady(wait({ request: scripted([missing], calls), signal: early.signal }))).toEqual({ kind: 'aborted' });
    expect(calls).toEqual([]);

    const later = new AbortController();
    const pending = waitUntilReady(wait({ request: scripted([refused], calls), signal: later.signal }));
    await vi.advanceTimersByTimeAsync(HEALTH_INTERVAL_MS * 2);
    later.abort();
    expect(await pending).toEqual({ kind: 'aborted' });
  });

  it('leaves no timer behind', async () => {
    await waitUntilReady(wait({ request: scripted([missing, up], []) }));
    expect(vi.getTimerCount()).toBe(0);
  });
});
