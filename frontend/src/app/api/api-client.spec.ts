import { TestBed } from '@angular/core/testing';
import { describe, expect, it } from 'vitest';
import {
  DESKTOP_BASE_URL,
  SESSION_TOKEN,
  configureHarness,
  createFakeDesktop,
} from '../../testing/harness';
import { ApiClient } from './api-client';
import { parseErrorBody, violationsOf } from './api-result';

const json = (body: unknown, status = 200, headers: Record<string, string> = {}): Response =>
  new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json', ...headers },
  });

describe('ApiClient against the mocked API', () => {
  it('reads health, version and settings (examples of docs/api.openapi.yaml)', async () => {
    configureHarness();
    const api = TestBed.inject(ApiClient);
    const health = await api.getHealth();
    expect(health).toMatchObject({ ok: true, status: 200, data: { status: 'UP' } });
    const version = await api.getVersion();
    expect(version.ok && Object.keys(version.data).length).toBeGreaterThan(0);
    const settings = await api.getSettings();
    expect(settings).toMatchObject({ ok: true, data: { language: 'en', ai: { enabled: false } } });
  });

  it('accepts 503 with the health body as an answer about health, not a failure', async () => {
    const h = configureHarness();
    h.api.health = 'databaseDown';
    const result = await TestBed.inject(ApiClient).getHealth();
    expect(result).toMatchObject({ ok: true, status: 503, data: { status: 'DOWN' } });
  });

  it('sends updateSettings as a JSON merge patch and returns the new settings', async () => {
    const h = configureHarness();
    const result = await TestBed.inject(ApiClient).updateSettings({ language: 'pt-BR' });
    expect(result).toMatchObject({ ok: true, data: { language: 'pt-BR' } });
    const [request] = h.api.requests;
    expect(request?.method).toBe('PATCH');
    expect(request?.headers['content-type']).toBe('application/merge-patch+json');
    expect(JSON.parse(request?.body ?? '')).toEqual({ language: 'pt-BR' });
  });

  it('returns an API error as code and params, never text', async () => {
    configureHarness();
    const result = await TestBed.inject(ApiClient).updateSettings({ language: 'not a tag!' });
    expect(result).toMatchObject({
      ok: false,
      failure: { source: 'api', status: 400, code: 'validation.failed' },
    });
    if (!result.ok) {
      expect(violationsOf(result.failure)).toEqual([
        { field: '/language', code: 'validation.invalid_language', params: {} },
      ]);
    }
  });

  it('shows the 401 of a missing token as an error of the contract', async () => {
    const h = configureHarness();
    h.api.requireToken = 'secret';
    const result = await TestBed.inject(ApiClient).getSettings();
    expect(result).toMatchObject({
      ok: false,
      failure: { source: 'api', status: 401, code: 'auth.token_missing' },
    });
  });

  it('asks for no cache, no cookies, no referrer and no redirect', async () => {
    const h = configureHarness();
    await TestBed.inject(ApiClient).getHealth();
    const request = h.fetch.mock.calls[0]?.[0] as Request;
    expect(request.cache).toBe('no-store');
    expect(request.credentials).toBe('omit');
    expect(request.redirect).toBe('error');
    expect(request.referrerPolicy).toBe('no-referrer');
  });
});

describe('ApiClient endpoints', () => {
  it('uses the development base URL and sends no Authorization outside Electron', async () => {
    const h = configureHarness();
    await TestBed.inject(ApiClient).getHealth();
    expect(h.seen).toHaveLength(1);
    expect(new URL(h.seen[0]?.url ?? '').pathname).toBe('/api/v1/health');
    expect(h.seen[0]?.authorization).toBeUndefined();
  });

  it('uses the connection of the desktop shell: its base URL and the bearer token, only after ready', async () => {
    const desktop = createFakeDesktop();
    const h = configureHarness({ desktop });
    const api = TestBed.inject(ApiClient);

    expect(await api.getHealth()).toEqual({
      ok: false,
      failure: { source: 'client', code: 'no_response' },
    });
    expect(h.seen).toHaveLength(0);

    desktop.emitStatus({ state: 'ready' });
    expect(await api.getHealth()).toMatchObject({ ok: true });
    expect(h.seen[0]?.url).toBe(`${DESKTOP_BASE_URL}/health`);
    expect(h.seen[0]?.authorization).toBe(`Bearer ${SESSION_TOKEN}`);
  });

  it('does not call the API when the preload API has an unknown version', async () => {
    const desktop = createFakeDesktop({ apiVersion: 7 });
    const h = configureHarness({ desktop });
    expect(await TestBed.inject(ApiClient).getHealth()).toEqual({
      ok: false,
      failure: { source: 'client', code: 'no_response' },
    });
    expect(h.seen).toHaveLength(0);
  });
});

describe('ApiClient with unexpected answers', () => {
  const clientWith = (answer: () => Promise<Response>, timeoutMs?: number) => {
    TestBed.resetTestingModule();
    configureHarness({ fetch: () => answer(), timeoutMs });
    return TestBed.inject(ApiClient);
  };

  it('passes unknown enum values and unknown members through untouched', async () => {
    const api = clientWith(async () =>
      json({ status: 'WARMING_UP', checks: [], addedLater: { a: 1 } }),
    );
    const result = await api.getHealth();
    expect(result).toMatchObject({
      ok: true,
      data: { status: 'WARMING_UP', addedLater: { a: 1 } },
    });
  });

  it('keeps an error code the app does not know, with its params', async () => {
    const api = clientWith(async () =>
      json({ code: 'quota.exceeded', params: { limit: 3 }, extra: true }, 429),
    );
    expect(await api.getSettings()).toEqual({
      ok: false,
      failure: { source: 'api', status: 429, code: 'quota.exceeded', params: { limit: 3 } },
    });
  });

  it('treats 503 without a health body as an error', async () => {
    const api = clientWith(async () => json({ code: 'server.internal', params: {} }, 503));
    expect(await api.getHealth()).toMatchObject({
      ok: false,
      failure: { status: 503, code: 'server.internal' },
    });
  });

  it('reports an answer that cannot be read: not JSON, empty, or an error without a code', async () => {
    const unreadable = { ok: false, failure: { source: 'client', code: 'unreadable_response' } };
    expect(
      await clientWith(async () => new Response('<html>', { status: 502 })).getSettings(),
    ).toEqual(unreadable);
    expect(await clientWith(async () => json({ message: 'no code' }, 500)).getSettings()).toEqual(
      unreadable,
    );
    expect(
      await clientWith(
        async () =>
          new Response('{', { status: 200, headers: { 'Content-Type': 'application/json' } }),
      ).getSettings(),
    ).toEqual(unreadable);
    expect(
      await clientWith(async () => new Response(null, { status: 204 })).updateSettings({}),
    ).toEqual(unreadable);
  });

  it('reports no response when the network fails', async () => {
    const api = clientWith(() => Promise.reject(new TypeError('Failed to fetch')));
    expect(await api.getHealth()).toEqual({
      ok: false,
      failure: { source: 'client', code: 'no_response' },
    });
  });

  it('reports a timeout when the call takes longer than the limit (the fetch rejects with the abort reason)', async () => {
    configureHarness({
      timeoutMs: 20,
      fetch: (input) =>
        new Promise((_, reject) => {
          const signal = (input as Request).signal;
          signal.addEventListener('abort', () => reject(signal.reason));
        }),
    });
    expect(await TestBed.inject(ApiClient).getHealth()).toEqual({
      ok: false,
      failure: { source: 'client', code: 'timeout' },
    });
  });
});

describe('api-result helpers', () => {
  it('parses an error body, ignores unknown members, and is undefined for anything else', () => {
    expect(parseErrorBody(400, { code: 'a.b', params: { x: 1 }, more: 1 })).toEqual({
      source: 'api',
      status: 400,
      code: 'a.b',
      params: { x: 1 },
    });
    expect(parseErrorBody(400, { code: 'a.b', params: [1] })).toMatchObject({ params: {} });
    for (const value of [null, 'x', 3, [], {}, { code: 3 }])
      expect(parseErrorBody(400, value)).toBeUndefined();
  });

  it('lists the violations of a failure and skips malformed entries', () => {
    const failure = parseErrorBody(400, {
      code: 'validation.failed',
      params: {
        violations: [
          { field: '/a', code: 'validation.empty', params: { n: 1 } },
          { field: '/b', code: 'validation.required' },
          { field: 7, code: 'x' },
          'text',
        ],
      },
    });
    expect(failure && violationsOf(failure)).toEqual([
      { field: '/a', code: 'validation.empty', params: { n: 1 } },
      { field: '/b', code: 'validation.required', params: {} },
    ]);
    expect(violationsOf({ source: 'client', code: 'timeout' })).toEqual([]);
    expect(
      violationsOf({ source: 'api', status: 400, code: 'x', params: { violations: 'no' } }),
    ).toEqual([]);
  });
});
