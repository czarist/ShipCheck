import { HEALTH_INTERVAL_MS, HEALTH_REQUEST_TIMEOUT_MS } from '../constants';
import { sleep, type Clock } from './clock';
import {
  classifyPhase1,
  classifyPhase2,
  type HealthRequester,
  type HealthTarget,
} from './health';

// The two-phase readiness wait of section 3 (DECISIONS.md #25 point 2): the session token leaves
// Electron only after the server has shown, with a 401 `auth.token_missing`, that it enforces it,
// and (managed modes) only while the child that was spawned is alive.

export type ReadyOutcome =
  | { kind: 'ready' }
  /** The spawned child exited; the caller reads its exit code (section 2.8). */
  | { kind: 'exited' }
  | { kind: 'timeout' }
  | { kind: 'violation'; status: number }
  | { kind: 'aborted' };

export interface ReadyWait {
  target: HealthTarget;
  /** Sent as the bearer token in phase 2 only. */
  token: string;
  /** Absolute time (`clock.now()` scale) at which the start cycle's budget is spent. */
  deadline: number;
  /** Managed modes: false once the spawned child has exited. `external` mode: always true. */
  isAlive(): boolean;
  /** Resolves when the child exits (managed modes); omitted in `external` mode. */
  childExit?: Promise<unknown>;
  /** Aborted when shutdown starts. */
  signal: AbortSignal;
  request: HealthRequester;
  clock: Clock;
  intervalMs?: number;
  requestTimeoutMs?: number;
}

/** The loop of section 3. Resolves with the first thing that ends it; never rejects. */
export async function waitUntilReady(wait: ReadyWait): Promise<ReadyOutcome> {
  const { clock } = wait;
  const intervalMs = wait.intervalMs ?? HEALTH_INTERVAL_MS;
  const requestTimeoutMs = wait.requestTimeoutMs ?? HEALTH_REQUEST_TIMEOUT_MS;

  // One controller ends the request in flight and the pause between requests, whatever the cause.
  const inner = new AbortController();
  let reason: 'exited' | 'aborted' | 'timeout' | undefined;
  const stop = (why: 'exited' | 'aborted' | 'timeout'): void => {
    reason ??= why;
    inner.abort();
  };
  const onOuterAbort = (): void => stop('aborted');
  if (wait.signal.aborted) stop('aborted');
  else wait.signal.addEventListener('abort', onOuterAbort, { once: true });
  void wait.childExit?.then(() => stop('exited'));
  const remaining = wait.deadline - clock.now();
  const deadlineTimer = remaining <= 0 ? undefined : clock.setTimeout(() => stop('timeout'), remaining);
  if (remaining <= 0) stop('timeout');

  const outcome = (): ReadyOutcome | undefined => {
    if (reason === undefined && !wait.isAlive()) reason = 'exited';
    return reason === undefined ? undefined : { kind: reason };
  };

  try {
    let phase: 1 | 2 = 1;
    for (;;) {
      // The child's exit and a stop request win over an answer that is still in flight.
      const ended = outcome();
      if (ended !== undefined) return ended;

      const answer = await wait.request(
        wait.target,
        phase === 2 ? wait.token : undefined,
        requestTimeoutMs,
        inner.signal,
      );
      const afterRequest = outcome();
      if (afterRequest !== undefined) return afterRequest;

      if (phase === 1) {
        const result = classifyPhase1(answer);
        if (result.next === 'violation') return { kind: 'violation', status: result.status };
        if (result.next === 'token_missing') {
          phase = 2; // the first phase 2 request follows the 401 at once
          continue;
        }
      } else {
        const result = classifyPhase2(answer);
        if (result.next === 'up') return { kind: 'ready' };
        if (result.next === 'violation') return { kind: 'violation', status: result.status };
      }
      await sleep(clock, intervalMs, inner.signal);
    }
  } finally {
    wait.signal.removeEventListener('abort', onOuterAbort);
    if (deadlineTimer !== undefined) clock.clearTimeout(deadlineTimer);
  }
}
