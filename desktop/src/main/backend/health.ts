import * as http from 'node:http';

// Section 3 of docs/desktop.md: the one network request main makes, `GET /api/v1/health`, and how
// its answers are read. The classification tables below are the two tables of that section.

export const HEALTH_PATH = '/api/v1/health';
/** A health answer is a few dozen bytes; anything larger is read no further. */
export const HEALTH_BODY_LIMIT = 65536;

export interface HealthTarget {
  /** Bare host name or address (no brackets). */
  hostname: string;
  port: number;
}

export type HealthAnswer =
  /** The server answered; `json` is the parsed body, `undefined` when it is not JSON. */
  | { kind: 'answer'; status: number; json: unknown }
  /** Refused, reset, timed out or aborted: nothing answered. */
  | { kind: 'unreachable'; reason: string };

/** Sends one health request; `token` is the bearer token, `undefined` for phase 1. */
export type HealthRequester = (
  target: HealthTarget,
  token: string | undefined,
  timeoutMs: number,
  signal: AbortSignal,
) => Promise<HealthAnswer>;

/**
 * One `GET /api/v1/health` with `Accept: application/json`. Redirects are not followed (Node never
 * does); a connection is never reused, so every request is a fresh one.
 */
export const requestHealth: HealthRequester = (target, token, timeoutMs, signal) =>
  new Promise<HealthAnswer>((resolve) => {
    if (signal.aborted) {
      resolve({ kind: 'unreachable', reason: 'aborted' });
      return;
    }
    let settled = false;
    const settle = (answer: HealthAnswer): void => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      signal.removeEventListener('abort', onAbort);
      resolve(answer);
    };
    const headers: Record<string, string> = { Accept: 'application/json' };
    if (token !== undefined) headers['Authorization'] = `Bearer ${token}`;

    const request = http.request({
      host: target.hostname,
      port: target.port,
      method: 'GET',
      path: HEALTH_PATH,
      headers,
      agent: false,
    });
    const timer = setTimeout(() => {
      settle({ kind: 'unreachable', reason: 'timeout' });
      request.destroy();
    }, timeoutMs);
    const onAbort = (): void => {
      settle({ kind: 'unreachable', reason: 'aborted' });
      request.destroy();
    };
    signal.addEventListener('abort', onAbort, { once: true });

    request.once('error', (error: NodeJS.ErrnoException) => {
      settle({ kind: 'unreachable', reason: error.code ?? 'error' });
    });
    request.once('response', (response) => {
      const chunks: Buffer[] = [];
      let size = 0;
      let tooLarge = false;
      response.on('data', (chunk: Buffer) => {
        size += chunk.length;
        if (size > HEALTH_BODY_LIMIT) {
          tooLarge = true;
          response.destroy();
          return;
        }
        chunks.push(chunk);
      });
      const finish = (): void => {
        const status = response.statusCode ?? 0;
        if (tooLarge) {
          settle({ kind: 'answer', status, json: undefined });
          return;
        }
        let json: unknown;
        try {
          json = JSON.parse(Buffer.concat(chunks).toString('utf8'));
        } catch {
          json = undefined;
        }
        settle({ kind: 'answer', status, json });
      };
      response.once('end', finish);
      // A reset in the middle of the body: the status line was already read.
      response.once('close', finish);
    });
    request.end();
  });

function field(json: unknown, name: string): unknown {
  return typeof json === 'object' && json !== null ? (json as Record<string, unknown>)[name] : undefined;
}

export type Phase1Result = { next: 'token_missing' } | { next: 'retry' } | { next: 'violation'; status: number };
export type Phase2Result = { next: 'up' } | { next: 'retry' } | { next: 'violation'; status: number };

/**
 * Phase 1, no credentials: only a 401 whose body is `code: "auth.token_missing"` moves on.
 * Nothing answering, or any 5xx, keeps polling; anything else is a contract violation.
 */
export function classifyPhase1(answer: HealthAnswer): Phase1Result {
  if (answer.kind === 'unreachable') return { next: 'retry' };
  if (answer.status === 401 && field(answer.json, 'code') === 'auth.token_missing') {
    return { next: 'token_missing' };
  }
  if (answer.status >= 500) return { next: 'retry' };
  return { next: 'violation', status: answer.status };
}

/**
 * Phase 2, with the token: 200 with `status: "UP"` is ready; 503 and every other 5xx, or nothing
 * answering, keep polling; 401, 403, 404, 405, a 200 without `status: "UP"` and any other answer
 * (a redirect included) are a contract violation.
 */
export function classifyPhase2(answer: HealthAnswer): Phase2Result {
  if (answer.kind === 'unreachable') return { next: 'retry' };
  if (answer.status === 200 && field(answer.json, 'status') === 'UP') return { next: 'up' };
  if (answer.status >= 500) return { next: 'retry' };
  return { next: 'violation', status: answer.status };
}
