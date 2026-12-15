import * as http from 'node:http';
import type { AddressInfo } from 'node:net';

/**
 * A fake of the ShipCheck backend for the desktop container (the container has no JRE). It honors
 * the observable contract points the page-side tests need (docs/desktop.md 10.1): CP5 (health with
 * a bearer token, 401 `auth.token_missing` / `auth.token_invalid`), CP7 (CORS for the exact origin
 * `app://shipcheck` only, never `*` and never `null`) and `Cache-Control: no-store`.
 *
 * It deliberately never answers `Access-Control-Allow-Private-Network`: the contract does not
 * promise it, so the page-fetch test must pass without it.
 */

export const ALLOWED_ORIGIN = 'app://shipcheck';
export const FAKE_TOKEN = `tok${'x'.repeat(40)}`; // 43 characters, like the real token

export interface RecordedRequest {
  method: string;
  path: string;
  headers: http.IncomingHttpHeaders;
}

export class FakeBackend {
  readonly requests: RecordedRequest[] = [];
  readonly token = FAKE_TOKEN;
  port = 0;
  private readonly server: http.Server;

  private constructor() {
    this.server = http.createServer((request, response) => {
      this.requests.push({ method: request.method ?? '', path: request.url ?? '', headers: request.headers });
      FakeBackend.answer(request, response);
    });
  }

  /** Listens on 127.0.0.1 and a free port. */
  static async start(): Promise<FakeBackend> {
    const backend = new FakeBackend();
    await new Promise<void>((resolve, reject) => {
      backend.server.once('error', reject);
      backend.server.listen(0, '127.0.0.1', resolve);
    });
    backend.port = (backend.server.address() as AddressInfo).port;
    return backend;
  }

  get origin(): string {
    return `http://127.0.0.1:${this.port}`;
  }

  get baseUrl(): string {
    return `${this.origin}/api/v1`;
  }

  /** The requests that carried a preflight header for Chromium's private-network access check. */
  privateNetworkPreflights(): RecordedRequest[] {
    return this.requests.filter(
      (request) => request.method === 'OPTIONS' && 'access-control-request-private-network' in request.headers,
    );
  }

  async stop(): Promise<void> {
    this.server.closeAllConnections();
    await new Promise<void>((resolve) => this.server.close(() => resolve()));
  }

  private static answer(request: http.IncomingMessage, response: http.ServerResponse): void {
    const origin = request.headers.origin;
    const headers: Record<string, string> = { 'Cache-Control': 'no-store' };
    if (origin === ALLOWED_ORIGIN) {
      headers['Access-Control-Allow-Origin'] = ALLOWED_ORIGIN;
      headers['Vary'] = 'Origin';
    }

    if (request.method === 'OPTIONS') {
      if (origin === ALLOWED_ORIGIN) {
        headers['Access-Control-Allow-Methods'] = 'GET, POST, PUT, PATCH, DELETE, OPTIONS';
        headers['Access-Control-Allow-Headers'] = String(
          request.headers['access-control-request-headers'] ?? 'authorization, content-type',
        );
        headers['Access-Control-Max-Age'] = '600';
      }
      response.writeHead(204, headers).end();
      return;
    }

    const authorization = request.headers.authorization;
    if (authorization === undefined) {
      FakeBackend.json(response, 401, headers, { code: 'auth.token_missing' });
    } else if (authorization !== `Bearer ${FAKE_TOKEN}`) {
      FakeBackend.json(response, 401, headers, { code: 'auth.token_invalid' });
    } else if ((request.url ?? '').startsWith('/api/v1/health')) {
      FakeBackend.json(response, 200, headers, { status: 'UP' });
    } else if ((request.url ?? '').startsWith('/api/v1/settings')) {
      FakeBackend.json(response, 200, headers, { language: 'en' });
    } else {
      FakeBackend.json(response, 404, headers, { code: 'request.not_found' });
    }
  }

  private static json(
    response: http.ServerResponse,
    status: number,
    headers: Record<string, string>,
    body: unknown,
  ): void {
    response.writeHead(status, { ...headers, 'Content-Type': 'application/json' });
    response.end(JSON.stringify(body));
  }
}
