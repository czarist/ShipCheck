// The mocked API is what every other test relies on, so it is tested against the contract examples too.
import { describe, expect, it } from 'vitest';
import { API_EXAMPLES } from './generated/api-examples';
import { MockApi, type MockRequest, createMockFetch } from './mock-api';

const request = (method: string, path: string, init: Partial<MockRequest> = {}): MockRequest => ({
  method,
  path,
  headers: {},
  body: '',
  ...init,
});
const patch = (body: unknown, contentType = 'application/merge-patch+json'): MockRequest =>
  request('PATCH', '/settings', {
    headers: { 'content-type': contentType },
    body: typeof body === 'string' ? body : JSON.stringify(body),
  });
const body = (response: { body: string }): unknown => JSON.parse(response.body);

describe('MockApi', () => {
  it('answers the endpoints with the examples of the contract', () => {
    const api = new MockApi();
    expect(body(api.handle(request('GET', '/health')))).toEqual(API_EXAMPLES.getHealth['200'].up);
    expect(body(api.handle(request('GET', '/version')))).toEqual(
      API_EXAMPLES.getVersion['200'].versions,
    );
    expect(body(api.handle(request('GET', '/settings')))).toEqual(
      API_EXAMPLES.getSettings['200'].fresh,
    );
    expect(api.requests).toHaveLength(3);
  });

  it('answers 503 for health when the database is down, with the contract body', () => {
    const api = new MockApi();
    api.health = 'databaseDown';
    const answer = api.handle(request('GET', '/health'));
    expect(answer.status).toBe(503);
    expect(body(answer)).toEqual(API_EXAMPLES.getHealth['503'].databaseDown);
    expect(answer.headers['Content-Type']).toBe('application/json');
    expect(answer.headers['Cache-Control']).toBe('no-store');
  });

  it('asks for the bearer token when one is required, with the 401 examples and the challenge', () => {
    const api = new MockApi();
    api.requireToken = 'secret';
    const missing = api.handle(request('GET', '/health'));
    expect(missing.status).toBe(401);
    expect(body(missing)).toEqual(API_EXAMPLES.getHealth['401'].tokenMissing);
    expect(missing.headers['WWW-Authenticate']).toBe('Bearer');
    const wrong = api.handle(
      request('GET', '/health', { headers: { authorization: 'Bearer nope' } }),
    );
    expect(body(wrong)).toEqual(API_EXAMPLES.getHealth['401'].tokenInvalid);
    const right = api.handle(
      request('GET', '/health', { headers: { authorization: 'Bearer secret' } }),
    );
    expect(right.status).toBe(200);
  });

  it('answers 404 and 405 (with Allow) for what the contract does not have', () => {
    const api = new MockApi();
    expect(api.handle(request('GET', '/nothing')).status).toBe(404);
    const readOnly = api.handle(request('POST', '/health'));
    expect(readOnly.status).toBe(405);
    expect(readOnly.headers['Allow']).toBe('GET');
    expect(api.handle(request('POST', '/version')).headers['Allow']).toBe('GET');
    const settings = api.handle(request('DELETE', '/settings'));
    expect(settings.status).toBe(405);
    expect(settings.headers['Allow']).toBe('GET, PATCH');
  });

  it('forces the next answer of an operation to be any example of the contract, once', () => {
    const api = new MockApi();
    api.forceNext('getSettings', '500', 'internal');
    expect(api.handle(request('GET', '/settings')).status).toBe(500);
    expect(api.handle(request('GET', '/settings')).status).toBe(200);
  });

  it('fails loudly when a forced example is not in the contract', () => {
    const api = new MockApi();
    api.forceNext('getSettings', '500', 'invented');
    expect(() => api.handle(request('GET', '/settings'))).toThrow(
      'The contract has no example getSettings 500 invented',
    );
  });

  describe('PATCH /settings', () => {
    it('merges the language and the ai members, and keeps the key write-only', () => {
      const api = new MockApi();
      const answer = api.handle(
        patch({ language: 'pt-BR', ai: { enabled: true, model: 'm', apiKey: 'sk-secret' } }),
      );
      expect(answer.status).toBe(200);
      const settings = body(answer) as { language: string; ai: Record<string, unknown> };
      expect(settings.language).toBe('pt-BR');
      expect(settings.ai).toMatchObject({ enabled: true, model: 'm', apiKeyConfigured: true });
      expect(JSON.stringify(settings)).not.toContain('sk-secret');
      expect(body(api.handle(patch({ ai: { apiKey: null } })))).toMatchObject({
        ai: { apiKeyConfigured: false },
      });
      expect(body(api.handle(request('GET', '/settings')))).toMatchObject({ language: 'pt-BR' });
    });

    it('rejects an empty body, invalid JSON and a wrong media type like the contract examples', () => {
      const api = new MockApi();
      expect(body(api.handle(request('PATCH', '/settings')))).toEqual(
        API_EXAMPLES.updateSettings['400'].malformed,
      );
      expect(body(api.handle(patch('{')))).toEqual(API_EXAMPLES.updateSettings['400'].malformed);
      expect(body(api.handle(patch({ language: 'en' }, 'application/json')))).toEqual(
        API_EXAMPLES.updateSettings['415'].unsupportedMediaType,
      );
    });

    it('rejects a language that is not a well-formed tag with validation.invalid_language', () => {
      const answer = new MockApi().handle(patch({ language: 'Not A Tag' }));
      expect(answer.status).toBe(400);
      expect(body(answer)).toMatchObject({
        code: 'validation.failed',
        params: { violations: [{ field: '/language', code: 'validation.invalid_language' }] },
      });
    });
  });
});

describe('createMockFetch', () => {
  it('serves requests under the base URL, stripping its path', async () => {
    const api = new MockApi();
    const fetchLike = createMockFetch(api, 'http://127.0.0.1:18080/api/v1');
    const response = await fetchLike('http://127.0.0.1:18080/api/v1/health');
    expect(response.status).toBe(200);
    expect(await response.json()).toEqual(API_EXAMPLES.getHealth['200'].up);
    expect(api.requests[0]).toMatchObject({ method: 'GET', path: '/health', body: '' });
  });

  it('passes the body and lower-cased headers of a PATCH, and answers outside the base URL with the path as is', async () => {
    const api = new MockApi();
    const fetchLike = createMockFetch(api);
    await fetchLike(
      new Request('http://localhost/api/v1/settings', {
        method: 'PATCH',
        headers: { 'Content-Type': 'application/merge-patch+json' },
        body: '{"language":"en"}',
      }),
    );
    expect(api.requests[0]).toMatchObject({
      method: 'PATCH',
      path: '/settings',
      headers: { 'content-type': 'application/merge-patch+json' },
      body: '{"language":"en"}',
    });
    const outside = await fetchLike('http://localhost/elsewhere');
    expect(outside.status).toBe(404);
    expect(api.requests[1]?.path).toBe('/elsewhere');
  });
});
