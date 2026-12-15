// The mocked backend of the frontend lane (F1): answers the endpoints of docs/api.openapi.yaml with the
// examples of that file (src/testing/generated/api-examples.ts is generated from it), so tests never
// depend on a real backend and never invent an answer the contract does not show.
// Framework free on purpose: unit and component tests use it as a `fetch`, Playwright tests as a route handler.
import { API_EXAMPLES } from './generated/api-examples';

export interface MockRequest {
  readonly method: string;
  /** Path under the API base, e.g. `/settings`. */
  readonly path: string;
  readonly headers: Readonly<Record<string, string>>;
  readonly body: string;
}

export interface MockResponse {
  readonly status: number;
  readonly headers: Readonly<Record<string, string>>;
  readonly body: string;
}

type Operation = keyof typeof API_EXAMPLES;

interface Forced {
  readonly operation: Operation;
  readonly status: string;
  readonly example: string;
}

const clone = <T>(value: T): T => JSON.parse(JSON.stringify(value)) as T;

const LANGUAGE_TAG = /^[a-z]{2,3}(-[A-Za-z0-9]{2,8})*$/;

/**
 * A stateful fake of the backend. Settings changes persist between calls; `health` selects the `/health`
 * example; `forceNext` makes the next call of an operation answer with any example of the contract
 * (for instance a 500 `internal` for `updateSettings`).
 */
export class MockApi {
  health: 'up' | 'databaseDown' = 'up';
  /** When set, requests without `Authorization: Bearer <token>` get the 401 examples of the contract. */
  requireToken: string | undefined;
  /** The recorded requests, oldest first. */
  readonly requests: MockRequest[] = [];
  settings: { language: string; ai: Record<string, unknown> } = clone(
    API_EXAMPLES.getSettings['200'].fresh,
  ) as never;

  private readonly forced: Forced[] = [];

  forceNext(operation: Operation, status: string, example: string): void {
    this.forced.push({ operation, status, example });
  }

  handle(request: MockRequest): MockResponse {
    this.requests.push(request);
    const answer = this.route(request);
    return {
      status: answer.status,
      headers: {
        'Content-Type': 'application/json',
        'Cache-Control': 'no-store',
        ...answer.headers,
      },
      body: JSON.stringify(answer.body),
    };
  }

  private route(request: MockRequest): {
    status: number;
    body: unknown;
    headers?: Record<string, string>;
  } {
    const authorization = request.headers['authorization'];
    if (this.requireToken !== undefined) {
      if (authorization === undefined)
        return this.example('getHealth', '401', 'tokenMissing', this.challenge());
      if (authorization !== `Bearer ${this.requireToken}`) {
        return this.example('getHealth', '401', 'tokenInvalid', this.challenge());
      }
    }
    const operation = this.operationOf(request);
    if (operation === undefined) return this.unroutable(request);
    const forced = this.forced.findIndex((entry) => entry.operation === operation);
    if (forced >= 0) {
      const [entry] = this.forced.splice(forced, 1);
      return this.example(entry!.operation, entry!.status, entry!.example);
    }
    switch (operation) {
      case 'getHealth':
        return this.health === 'up'
          ? this.example('getHealth', '200', 'up')
          : this.example('getHealth', '503', 'databaseDown');
      case 'getVersion':
        return this.example('getVersion', '200', 'versions');
      case 'getSettings':
        return { status: 200, body: clone(this.settings) };
      case 'updateSettings':
        return this.patch(request);
    }
  }

  private operationOf(request: MockRequest): Operation | undefined {
    const table: Record<string, Partial<Record<string, Operation>>> = {
      '/health': { GET: 'getHealth' },
      '/version': { GET: 'getVersion' },
      '/settings': { GET: 'getSettings', PATCH: 'updateSettings' },
    };
    return table[request.path]?.[request.method];
  }

  private unroutable(request: MockRequest): {
    status: number;
    body: unknown;
    headers?: Record<string, string>;
  } {
    if (request.path === '/settings')
      return this.example('getSettings', '405', 'settingsPath', { Allow: 'GET, PATCH' });
    if (request.path === '/health' || request.path === '/version') {
      return this.example('getHealth', '405', 'readOnlyPath', { Allow: 'GET' });
    }
    return this.example('getHealth', '404', 'notFound');
  }

  /** `PATCH /settings`: media type, JSON, the language rule of the contract, then the merge. */
  private patch(request: MockRequest): { status: number; body: unknown } {
    if (request.body.trim() === '') return this.example('updateSettings', '400', 'malformed');
    if (!(request.headers['content-type'] ?? '').startsWith('application/merge-patch+json')) {
      return this.example('updateSettings', '415', 'unsupportedMediaType');
    }
    let patch: { language?: unknown; ai?: Record<string, unknown> };
    try {
      patch = JSON.parse(request.body) as typeof patch;
    } catch {
      return this.example('updateSettings', '400', 'malformed');
    }
    if (typeof patch.language === 'string' && !LANGUAGE_TAG.test(patch.language)) {
      return {
        status: 400,
        body: {
          code: 'validation.failed',
          params: {
            violations: [{ field: '/language', code: 'validation.invalid_language', params: {} }],
          },
        },
      };
    }
    if (typeof patch.language === 'string') this.settings.language = patch.language;
    if (patch.ai !== undefined) {
      const { apiKey, ...rest } = patch.ai;
      Object.assign(this.settings.ai, rest);
      if (apiKey !== undefined) this.settings.ai['apiKeyConfigured'] = apiKey !== null; // write-only: never stored here
    }
    return { status: 200, body: clone(this.settings) };
  }

  private challenge(): Record<string, string> {
    return { 'WWW-Authenticate': 'Bearer' };
  }

  private example(
    operation: Operation,
    status: string,
    name: string,
    headers?: Record<string, string>,
  ): { status: number; body: unknown; headers?: Record<string, string> } {
    const byStatus = API_EXAMPLES[operation] as Record<string, Record<string, unknown> | undefined>;
    const body = byStatus[status]?.[name];
    if (body === undefined)
      throw new Error(`The contract has no example ${operation} ${status} ${name}`);
    return { status: Number(status), body: clone(body), ...(headers ? { headers } : {}) };
  }
}

/** Adapts a `MockApi` to the `fetch` signature. `baseUrl` is the part of the URL before the path. */
export function createMockFetch(api: MockApi, baseUrl = 'http://localhost/api/v1'): typeof fetch {
  return async (input, init) => {
    const request = input instanceof Request ? input : new Request(input, init);
    const url = new URL(request.url);
    const prefix = new URL(baseUrl).pathname;
    const headers: Record<string, string> = {};
    request.headers.forEach((value, name) => (headers[name.toLowerCase()] = value));
    const answer = api.handle({
      method: request.method,
      path: url.pathname.startsWith(prefix) ? url.pathname.slice(prefix.length) : url.pathname,
      headers,
      body: request.method === 'GET' || request.method === 'HEAD' ? '' : await request.text(),
    });
    return new Response(answer.body, {
      status: answer.status,
      headers: answer.headers as Record<string, string>,
    });
  };
}
