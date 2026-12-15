import { type MockApi, createMockFetch } from './mock-api';

/**
 * Holds the answers of the API calls that match, until `release()`: a page can then be destroyed (or a route
 * can change) while a request is still on its way, and the answer can arrive late, as it does in a real run.
 * Pass `apiFetch` to the harness.
 */
export interface Gate {
  readonly apiFetch: (request: Request) => Promise<Response>;
  /** From now on, a request for which `match` is true waits for `release()`. */
  hold(match: (request: Request) => boolean): void;
  /** How many requests are waiting. */
  readonly waiting: () => number;
  /** Lets the waiting requests answer and stops holding. */
  release(): void;
}

export function createGate(api: MockApi): Gate {
  let match: ((request: Request) => boolean) | null = null;
  const waiting: (() => void)[] = [];
  return {
    apiFetch: async (request) => {
      if (match?.(request)) await new Promise<void>((resolve) => waiting.push(resolve));
      return createMockFetch(api, `${new URL(request.url).origin}/api/v1`)(request);
    },
    hold: (next) => {
      match = next;
    },
    waiting: () => waiting.length,
    release: () => {
      match = null;
      for (const resolve of waiting.splice(0)) resolve();
    },
  };
}

/** Waits `ms` milliseconds of real time (several polling intervals of the tests). */
export const sleep = (ms: number): Promise<void> =>
  new Promise<void>((resolve) => setTimeout(resolve, ms));
