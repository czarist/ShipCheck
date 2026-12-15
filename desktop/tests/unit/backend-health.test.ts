import * as http from 'node:http';
import type { AddressInfo } from 'node:net';
import { afterEach, describe, expect, it } from 'vitest';
import {
  classifyPhase1,
  classifyPhase2,
  HEALTH_BODY_LIMIT,
  HEALTH_PATH,
  requestHealth,
  type HealthAnswer,
} from '../../src/main/backend/health';

const servers: http.Server[] = [];
afterEach(async () => {
  for (const server of servers.splice(0)) {
    server.closeAllConnections();
    await new Promise<void>((resolve) => server.close(() => resolve()));
  }
});

interface Seen {
  method?: string;
  url?: string;
  headers: http.IncomingHttpHeaders;
}

async function serve(
  handler: (request: http.IncomingMessage, response: http.ServerResponse) => void,
): Promise<{ port: number; seen: Seen[] }> {
  const seen: Seen[] = [];
  const server = http.createServer((request, response) => {
    seen.push({ method: request.method, url: request.url, headers: request.headers });
    handler(request, response);
  });
  servers.push(server);
  await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
  return { port: (server.address() as AddressInfo).port, seen };
}

const target = (port: number) => ({ hostname: '127.0.0.1', port });
const live = () => new AbortController().signal;

describe('requestHealth: the one request of the main process (section 3)', () => {
  it('sends GET /api/v1/health with Accept: application/json and no credentials in phase 1', async () => {
    const { port, seen } = await serve((_request, response) => {
      response.writeHead(401, { 'Content-Type': 'application/json' }).end('{"code":"auth.token_missing","params":{}}');
    });
    const answer = await requestHealth(target(port), undefined, 1000, live());
    expect(answer).toEqual({ kind: 'answer', status: 401, json: { code: 'auth.token_missing', params: {} } });
    expect(seen).toHaveLength(1);
    expect(seen[0]?.method).toBe('GET');
    expect(seen[0]?.url).toBe(HEALTH_PATH);
    expect(seen[0]?.headers['accept']).toBe('application/json');
    expect(seen[0]?.headers['authorization']).toBeUndefined();
    expect(seen[0]?.headers['host']).toBe(`127.0.0.1:${port}`);
  });

  it('sends the bearer token in phase 2 and only then', async () => {
    const { port, seen } = await serve((_request, response) => {
      response.writeHead(200, { 'Content-Type': 'application/json' }).end('{"status":"UP"}');
    });
    const answer = await requestHealth(target(port), 'the-token', 1000, live());
    expect(answer).toEqual({ kind: 'answer', status: 200, json: { status: 'UP' } });
    expect(seen[0]?.headers['authorization']).toBe('Bearer the-token');
  });

  it('does not follow a redirect: it is an answer like any other', async () => {
    const { port, seen } = await serve((_request, response) => {
      response.writeHead(302, { Location: '/elsewhere' }).end();
    });
    const answer = await requestHealth(target(port), 'the-token', 1000, live());
    expect(answer).toEqual({ kind: 'answer', status: 302, json: undefined });
    expect(seen).toHaveLength(1);
  });

  it('reports a body that is not JSON as an answer without json', async () => {
    const { port } = await serve((_request, response) => {
      response.writeHead(200, { 'Content-Type': 'text/html' }).end('<html>hello</html>');
    });
    expect(await requestHealth(target(port), 'the-token', 1000, live())).toEqual({ kind: 'answer', status: 200, json: undefined });
  });

  it(`reads at most ${HEALTH_BODY_LIMIT} bytes of a body and then reports no json`, async () => {
    const { port } = await serve((_request, response) => {
      response.writeHead(200, { 'Content-Type': 'application/json' });
      response.write('{"status":"UP","pad":"');
      response.write('x'.repeat(HEALTH_BODY_LIMIT + 10));
      response.end('"}');
    });
    expect(await requestHealth(target(port), 'the-token', 1000, live())).toEqual({ kind: 'answer', status: 200, json: undefined });
  });

  it('a refused connection is unreachable', async () => {
    const { port } = await serve(() => undefined);
    for (const server of servers.splice(0)) await new Promise<void>((resolve) => server.close(() => resolve()));
    expect(await requestHealth(target(port), undefined, 1000, live())).toEqual({ kind: 'unreachable', reason: 'ECONNREFUSED' });
  });

  it('a server that never answers times out as unreachable', async () => {
    const { port } = await serve(() => undefined);
    const started = Date.now();
    expect(await requestHealth(target(port), undefined, 100, live())).toEqual({ kind: 'unreachable', reason: 'timeout' });
    expect(Date.now() - started).toBeLessThan(2000);
  });

  it('a connection reset is unreachable', async () => {
    const { port } = await serve((request) => {
      request.socket.destroy();
    });
    const answer = await requestHealth(target(port), undefined, 1000, live());
    expect(answer.kind).toBe('unreachable');
  });

  it('a reset in the middle of the body still reports the status that was read', async () => {
    const { port } = await serve((request, response) => {
      response.writeHead(200, { 'Content-Length': '100' });
      response.write('{"status"');
      setTimeout(() => request.socket.destroy(), 20);
    });
    const answer = await requestHealth(target(port), 'the-token', 1000, live());
    expect(answer).toEqual({ kind: 'answer', status: 200, json: undefined });
  });

  it('an abort ends the request at once, also before it starts', async () => {
    const { port } = await serve(() => undefined);
    const controller = new AbortController();
    const pending = requestHealth(target(port), undefined, 10_000, controller.signal);
    setTimeout(() => controller.abort(), 20);
    expect(await pending).toEqual({ kind: 'unreachable', reason: 'aborted' });
    expect(await requestHealth(target(port), undefined, 10_000, controller.signal)).toEqual({ kind: 'unreachable', reason: 'aborted' });
  });
});

const answer = (status: number, json?: unknown): HealthAnswer => ({ kind: 'answer', status, json });
const unreachable: HealthAnswer = { kind: 'unreachable', reason: 'ECONNREFUSED' };

describe('phase 1: find the server without credentials (table of section 3)', () => {
  it.each([
    ['401 auth.token_missing', answer(401, { code: 'auth.token_missing', params: {} }), { next: 'token_missing' }],
    ['connection refused, reset or timeout', unreachable, { next: 'retry' }],
    ['500', answer(500), { next: 'retry' }],
    ['503', answer(503, { status: 'DOWN' }), { next: 'retry' }],
    ['599', answer(599), { next: 'retry' }],
    ['200 (health without credentials)', answer(200, { status: 'UP' }), { next: 'violation', status: 200 }],
    ['404 (an unrelated web server)', answer(404), { next: 'violation', status: 404 }],
    ['401 with another code', answer(401, { code: 'auth.token_invalid' }), { next: 'violation', status: 401 }],
    ['401 without a JSON body', answer(401), { next: 'violation', status: 401 }],
    ['403', answer(403, { code: 'request.host_not_allowed' }), { next: 'violation', status: 403 }],
    ['a redirect', answer(302), { next: 'violation', status: 302 }],
  ])('%s', (_name, input, expected) => {
    expect(classifyPhase1(input)).toEqual(expected);
  });
});

describe('phase 2: wait for readiness with the token (table of section 3)', () => {
  it.each([
    ['200 status UP', answer(200, { status: 'UP', checks: { database: 'UP' } }), { next: 'up' }],
    ['503 status DOWN (the database is still starting)', answer(503, { status: 'DOWN' }), { next: 'retry' }],
    ['connection refused, reset or timeout', unreachable, { next: 'retry' }],
    ['500', answer(500), { next: 'retry' }],
    ['401', answer(401, { code: 'auth.token_invalid' }), { next: 'violation', status: 401 }],
    ['403', answer(403), { next: 'violation', status: 403 }],
    ['404', answer(404), { next: 'violation', status: 404 }],
    ['405', answer(405), { next: 'violation', status: 405 }],
    ['200 with a body that is not JSON', answer(200), { next: 'violation', status: 200 }],
    ['200 without status UP', answer(200, { status: 'DOWN' }), { next: 'violation', status: 200 }],
    ['200 with no status member', answer(200, {}), { next: 'violation', status: 200 }],
    ['200 with a JSON array', answer(200, ['UP']), { next: 'violation', status: 200 }],
    ['200 with JSON null', answer(200, null), { next: 'violation', status: 200 }],
    ['a redirect', answer(307), { next: 'violation', status: 307 }],
    ['204', answer(204), { next: 'violation', status: 204 }],
  ])('%s', (_name, input, expected) => {
    expect(classifyPhase2(input)).toEqual(expected);
  });
});
