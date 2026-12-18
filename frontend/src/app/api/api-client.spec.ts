import { TestBed } from '@angular/core/testing';
import { describe, expect, it } from 'vitest';
import { API_EXAMPLES } from '../../testing/generated/api-examples';
import {
  goldenBroken,
  recordedSession,
  structureOnly,
  mixedSession,
} from '../../testing/input-sequence-fixtures';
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

  it('treats a 400 without an Error body (an invalid percent-encoding, API 0.2.1) as a generic failure', async () => {
    const unreadable = { ok: false, failure: { source: 'client', code: 'unreadable_response' } };
    expect(
      await clientWith(async () => new Response(null, { status: 400 })).getProject('%zz'),
    ).toEqual(unreadable);
    expect(
      await clientWith(async () => new Response('', { status: 400 })).listProjects({}),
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

describe('ApiClient projects, runs, findings, artifacts and modules (API 0.3.0)', () => {
  const sent = (h: ReturnType<typeof configureHarness>, index = 0): URL =>
    new URL(h.seen[index]?.url ?? '');

  it('lists projects with paging and sorting in the query string', async () => {
    const h = configureHarness();
    const result = await TestBed.inject(ApiClient).listProjects({
      limit: 1,
      offset: 1,
      sort: 'name',
    });
    expect(result).toMatchObject({ ok: true, data: { total: 2, limit: 1, offset: 1 } });
    expect(sent(h).pathname).toBe('/api/v1/projects');
    expect(Object.fromEntries(sent(h).searchParams)).toEqual({
      limit: '1',
      offset: '1',
      sort: 'name',
    });
  });

  it('creates a project with a JSON body, gets it, and deletes it with a 204 that has no body', async () => {
    const h = configureHarness();
    const api = TestBed.inject(ApiClient);
    const created = await api.createProject('Nebula');
    expect(created).toMatchObject({ ok: true, status: 201, data: { name: 'Nebula' } });
    expect(h.api.requests[0]?.headers['content-type']).toBe('application/json');
    expect(JSON.parse(h.api.requests[0]?.body ?? '')).toEqual({ name: 'Nebula' });
    const id = created.ok ? created.data.id : '';
    expect(await api.getProject(id)).toMatchObject({ ok: true, data: { id, name: 'Nebula' } });
    expect(await api.deleteProject(id)).toEqual({ ok: true, status: 204, data: undefined });
    expect(await api.deleteProject(id)).toMatchObject({
      ok: false,
      failure: { code: 'project.not_found', status: 404 },
    });
  });

  it('starts a run with the kind and the path, and lists, gets and deletes runs', async () => {
    const h = configureHarness();
    h.api.autoAdvance = false; // a run that is looked at moves on, and a running run cannot be deleted
    const api = TestBed.inject(ApiClient);
    const [project] = h.api.allProjects();
    const started = await api.startRun(project?.id ?? '', {
      kind: 'folder',
      path: '/home/dev/builds/new',
    });
    expect(started).toMatchObject({
      ok: true,
      status: 202,
      data: { status: 'queued', input: { kind: 'folder', path: '/home/dev/builds/new' } },
    });
    expect(JSON.parse(h.api.requests[0]?.body ?? '')).toEqual({
      input: { kind: 'folder', path: '/home/dev/builds/new' },
    });
    const runId = started.ok ? started.data.id : '';
    const listed = await api.listRuns(project?.id ?? '', { limit: 2 });
    expect(listed).toMatchObject({ ok: true, data: { total: 4, limit: 2 } });
    expect(await api.getRun(runId)).toMatchObject({ ok: true, data: { id: runId } });
    expect(await api.deleteRun(runId)).toEqual({ ok: true, status: 204, data: undefined });
    expect(await api.getRun(runId)).toMatchObject({
      ok: false,
      failure: { code: 'run.not_found' },
    });
  });

  it('turns the 422 of a path and the 409 of a running run into failures with code and params', async () => {
    const h = configureHarness();
    h.api.fileSystem = { '/a-file': 'file' };
    const api = TestBed.inject(ApiClient);
    const [project] = h.api.allProjects();
    expect(
      await api.startRun(project?.id ?? '', { kind: 'folder', path: '/missing' }),
    ).toMatchObject({
      ok: false,
      failure: { source: 'api', status: 422, code: 'input.not_found' },
    });
    expect(
      await api.startRun(project?.id ?? '', { kind: 'folder', path: '/a-file' }),
    ).toMatchObject({
      ok: false,
      failure: { status: 422, code: 'input.kind_mismatch', params: { actualKind: 'file' } },
    });
    const running = h.api.addRun(project?.id ?? '', { status: 'running', phase: 'analyzing' });
    expect(await api.deleteRun(running.id)).toMatchObject({
      ok: false,
      failure: { status: 409, code: 'run.in_progress' },
    });
  });

  it('repeats a filter for each value, and sends only the filters that are set', async () => {
    const h = configureHarness();
    const api = TestBed.inject(ApiClient);
    await api.listFindings('0198f3c9-4d02-7a10-8e55-2c9b7d6a1f30', {
      limit: 25,
      sort: '-severity',
      severity: ['high', 'critical'],
      code: ['core.entry_skipped'],
      moduleId: ['core'],
      pathPrefix: 'Assets/',
    });
    const url = sent(h);
    expect(url.pathname).toBe('/api/v1/runs/0198f3c9-4d02-7a10-8e55-2c9b7d6a1f30/findings');
    expect(url.searchParams.getAll('severity')).toEqual(['high', 'critical']);
    expect(url.searchParams.getAll('code')).toEqual(['core.entry_skipped']);
    expect(url.searchParams.getAll('moduleId')).toEqual(['core']);
    expect(url.searchParams.get('pathPrefix')).toBe('Assets/');
    expect(url.searchParams.get('limit')).toBe('25');
    await api.listFindings('0198f3c9-4d02-7a10-8e55-2c9b7d6a1f30');
    expect(sent(h, 1).search).toBe('');
  });

  it('encodes a space, &, #, % and / in an id, so the id stays one segment of the path', async () => {
    const id = 'a b&c#d%e/f';
    const encoded = 'a%20b%26c%23d%25e%2Ff';
    const calls: [string, string, (api: ApiClient) => Promise<unknown>][] = [
      ['getProject', `/api/v1/projects/${encoded}`, (api) => api.getProject(id)],
      ['deleteProject', `/api/v1/projects/${encoded}`, (api) => api.deleteProject(id)],
      ['listRuns', `/api/v1/projects/${encoded}/runs`, (api) => api.listRuns(id)],
      [
        'startRun',
        `/api/v1/projects/${encoded}/runs`,
        (api) => api.startRun(id, { kind: 'folder', path: '/x' }),
      ],
      ['getRun', `/api/v1/runs/${encoded}`, (api) => api.getRun(id)],
      ['deleteRun', `/api/v1/runs/${encoded}`, (api) => api.deleteRun(id)],
      ['listFindings', `/api/v1/runs/${encoded}/findings`, (api) => api.listFindings(id)],
      ['listArtifacts', `/api/v1/runs/${encoded}/artifacts`, (api) => api.listArtifacts(id)],
    ];
    for (const [name, path, call] of calls) {
      const h = configureHarness();
      await call(TestBed.inject(ApiClient));
      const url = new URL(h.seen[0]?.url ?? '');
      expect(url.pathname, name).toBe(path);
      expect(url.search, name).toBe('');
      TestBed.resetTestingModule();
    }
  });

  it('encodes & # % and spaces in a path prefix, so the phrase that was typed reaches the backend', async () => {
    const phrase = 'Docs & Notes/#1 100%/';
    const h = configureHarness();
    await TestBed.inject(ApiClient).listFindings('0198f3c9-4d02-7a10-8e55-2c9b7d6a1f30', {
      pathPrefix: phrase,
      severity: ['high'],
    });
    const url = sent(h);
    expect(url.searchParams.get('pathPrefix')).toBe(phrase);
    expect(url.searchParams.getAll('severity')).toEqual(['high']);
    expect(url.hash).toBe('');
    expect(url.search).toMatch(/%26/);
    expect(url.search).toMatch(/%23/);
    expect(url.search).toMatch(/%25/);
    expect(url.search).not.toMatch(/[ #]|&Notes/);
  });

  it('lists the findings, the artifacts and the modules of the contract examples', async () => {
    const h = configureHarness();
    const api = TestBed.inject(ApiClient);
    const runId = '0198f3c9-4d02-7a10-8e55-2c9b7d6a1f30';
    const findings = await api.listFindings(runId);
    expect(findings.ok && findings.data.items.length).toBeGreaterThan(0);
    const artifacts = await api.listArtifacts(runId, { sort: '-sizeBytes', limit: 2 });
    expect(artifacts).toMatchObject({ ok: true, data: { limit: 2 } });
    expect(Object.fromEntries(sent(h, 1).searchParams)).toEqual({ sort: '-sizeBytes', limit: '2' });
    expect(await api.listModules()).toMatchObject({
      ok: true,
      data: {
        items: [
          { id: 'audio_cues', aiReport: true },
          { id: 'build_integrity', aiReport: true },
          { id: 'core' },
          { id: 'input_sequence', aiReport: true },
          { id: 'layout_stress', aiReport: true },
          { id: 'performance_budget', aiReport: true },
          { id: 'session_stability', aiReport: true },
          { id: 'ui_contrast', aiReport: true },
        ],
      },
    });
    expect(await api.listFindings('nope')).toMatchObject({
      ok: false,
      failure: { code: 'run.not_found' },
    });
  });

  it('sends the session token of the desktop on every new endpoint', async () => {
    const desktop = createFakeDesktop();
    const h = configureHarness({ desktop });
    h.api.requireToken = SESSION_TOKEN;
    const api = TestBed.inject(ApiClient);
    desktop.emitStatus({ state: 'ready' });
    await api.listProjects();
    await api.listModules();
    expect(h.seen.map((request) => request.authorization)).toEqual([
      `Bearer ${SESSION_TOKEN}`,
      `Bearer ${SESSION_TOKEN}`,
    ]);
    expect(h.seen.every((request) => request.url.startsWith(DESKTOP_BASE_URL))).toBe(true);
  });
});

describe('ApiClient module results and AI reports (API 0.3.0)', () => {
  const setup = () => {
    const h = configureHarness();
    const project = h.api.addProject('Aurora');
    const run = h.api.addRun(project.id, {});
    h.api.setModuleResult(
      run.id,
      'build_integrity',
      API_EXAMPLES.getModuleResult['200'].brokenBuild.document,
    );
    return { h, run, api: TestBed.inject(ApiClient) };
  };

  it('reads the result of a module with its schema and document', async () => {
    const { h, run, api } = setup();
    const result = await api.getModuleResult(run.id, 'build_integrity');
    expect(result).toMatchObject({
      ok: true,
      status: 200,
      data: { runId: run.id, moduleId: 'build_integrity', schema: 'build_integrity.summary/1' },
    });
    expect(h.api.requests.at(-1)?.path).toBe(`/runs/${run.id}/modules/build_integrity/result`);
    expect(await api.getModuleResult(run.id, 'core')).toMatchObject({
      ok: false,
      failure: { status: 404, code: 'module_run.not_found' },
    });
  });

  it('reads the preview with GET and requests a report with POST and no body', async () => {
    const { h, run, api } = setup();
    h.api.settings = structuredClone(API_EXAMPLES.getSettings['200'].aiEnabled) as never;
    expect(await api.getAiReportPreview(run.id, 'build_integrity')).toMatchObject({
      ok: true,
      data: { moduleId: 'build_integrity', instructionId: 'build_integrity.report/1' },
    });
    expect(await api.getAiReport(run.id, 'build_integrity')).toMatchObject({
      ok: false,
      failure: { status: 404, code: 'ai_report.not_found' },
    });
    const started = await api.requestAiReport(run.id, 'build_integrity');
    expect(started).toMatchObject({ ok: true, status: 202, data: { status: 'pending' } });
    const post = h.api.requests.at(-1);
    expect(post?.method).toBe('POST');
    expect(post?.path).toBe(`/runs/${run.id}/modules/build_integrity/ai-report`);
    expect(post?.body).toBe('');
    expect(await api.getAiReport(run.id, 'build_integrity')).toMatchObject({
      ok: true,
      data: { status: 'pending' },
    });
  });

  it('turns the refusals of the AI report into failures with their code and params', async () => {
    const { run, api } = setup();
    expect(await api.requestAiReport(run.id, 'build_integrity')).toMatchObject({
      ok: false,
      failure: { status: 409, code: 'ai.not_available', params: { reason: 'disabled' } },
    });
  });
});

describe('ApiClient shape guards of the 0.3.0 answers (F3 review)', () => {
  const setup = () => {
    const h = configureHarness();
    const project = h.api.addProject('Aurora');
    const run = h.api.addRun(project.id, {});
    h.api.setModuleResult(
      run.id,
      'build_integrity',
      API_EXAMPLES.getModuleResult['200'].brokenBuild.document,
    );
    h.api.settings = structuredClone(API_EXAMPLES.getSettings['200'].aiEnabled) as never;
    return { h, run, api: TestBed.inject(ApiClient) };
  };
  /** Makes the next answer of the mock a 200 with this body. */
  const answerWith = (h: ReturnType<typeof configureHarness>, body: unknown): void => {
    const original = h.api.handle.bind(h.api);
    h.api.handle = (request) => ({
      ...original(request),
      status: 200,
      body: JSON.stringify(body),
    });
  };
  const unreadable = { ok: false, failure: { source: 'client', code: 'unreadable_response' } };

  it.each([
    ['not an object', 'text'],
    ['without a document', { runId: 'r', moduleId: 'm', schema: 'build_integrity.summary/1' }],
    [
      'a summary without statuses',
      {
        schema: 'build_integrity.summary/1',
        document: { manifestState: 'ok', groups: [], expected: 1 },
      },
    ],
    [
      'a summary whose groups are not a list',
      {
        schema: 'build_integrity.summary/1',
        document: { manifestState: 'ok', statuses: {}, groups: 5, expected: 1 },
      },
    ],
  ])('turns a result that is %s into an unreadable answer', async (_name, body) => {
    const { h, run, api } = setup();
    answerWith(h, body);
    expect(await api.getModuleResult(run.id, 'build_integrity')).toMatchObject(unreadable);
  });

  it('lets a result of a schema it does not know through: the panel shows nothing for it', async () => {
    const { h, run, api } = setup();
    answerWith(h, {
      runId: run.id,
      moduleId: 'x',
      schema: 'x.summary/9',
      document: { anything: 1 },
    });
    expect(await api.getModuleResult(run.id, 'build_integrity')).toMatchObject({ ok: true });
  });

  it.each([
    ['not an object', []],
    [
      'a status that is not text',
      { status: 3, language: 'en', createdAt: 'x', facts: { sent: 1 } },
    ],
    ['facts without a count', { status: 'ready', language: 'en', createdAt: 'x', facts: {} }],
    [
      'a failure that is not an object',
      { status: 'failed', language: 'en', createdAt: 'x', facts: { sent: 1 }, failure: 'no' },
    ],
  ])(
    'turns a report that is %s into an unreadable answer, for the read and the request',
    async (_name, body) => {
      const { h, run, api } = setup();
      answerWith(h, body);
      expect(await api.getAiReport(run.id, 'build_integrity')).toMatchObject(unreadable);
      expect(await api.requestAiReport(run.id, 'build_integrity')).toMatchObject(unreadable);
    },
  );

  it.each([
    [
      'facts that are not a list',
      { instruction: 'a', systemMessage: 'b', language: 'en', truncated: false, facts: 'x' },
    ],
    [
      'a fact without a value',
      {
        instruction: 'a',
        systemMessage: 'b',
        language: 'en',
        truncated: false,
        facts: [{ label: 'x' }],
      },
    ],
    [
      'no flag for the left-out facts',
      { instruction: 'a', systemMessage: 'b', language: 'en', facts: [] },
    ],
    [
      'an instruction that is not text',
      { instruction: 1, systemMessage: 'b', language: 'en', truncated: false, facts: [] },
    ],
  ])('turns a preview with %s into an unreadable answer', async (_name, body) => {
    const { h, run, api } = setup();
    answerWith(h, body);
    expect(await api.getAiReportPreview(run.id, 'build_integrity')).toMatchObject(unreadable);
  });

  it('accepts the examples of the contract as they are', async () => {
    const { run, api } = setup();
    expect(await api.getModuleResult(run.id, 'build_integrity')).toMatchObject({ ok: true });
    expect(await api.getAiReportPreview(run.id, 'build_integrity')).toMatchObject({ ok: true });
    expect(await api.requestAiReport(run.id, 'build_integrity')).toMatchObject({ ok: true });
  });
});

describe('ApiClient Input Sequence and moduleIds (API 0.4.0)', () => {
  const setup = (document: unknown = recordedSession()) => {
    const h = configureHarness();
    const project = h.api.addProject('Aurora');
    const run = h.api.addRun(project.id, {});
    h.api.setModuleResult(run.id, 'input_sequence', document, 'input_sequence.summary/1');
    return { h, project, run, api: TestBed.inject(ApiClient) };
  };
  const unreadable = { ok: false, failure: { source: 'client', code: 'unreadable_response' } };

  it('sends moduleIds when modules are chosen, and no member when none is', async () => {
    const { h, project, api } = setup();
    const input = { kind: 'folder', path: '/home/dev/recordings/racer' } as const;
    expect(await api.startRun(project.id, input, ['input_sequence'])).toMatchObject({ ok: true });
    expect(JSON.parse(h.api.requests.at(-1)?.body ?? '')).toEqual({
      input,
      moduleIds: ['input_sequence'],
    });
    expect(await api.startRun(project.id, input)).toMatchObject({ ok: true });
    expect(JSON.parse(h.api.requests.at(-1)?.body ?? '')).toEqual({ input });
    expect(await api.startRun(project.id, input, [])).toMatchObject({ ok: true });
    expect(JSON.parse(h.api.requests.at(-1)?.body ?? '')).toEqual({ input });
  });

  it('shows the violation of a module that the backend does not have, at its position', async () => {
    const { project, api } = setup();
    const result = await api.startRun(project.id, { kind: 'folder', path: '/x' }, ['nope']);
    expect(result.ok).toBe(false);
    if (!result.ok) {
      expect(violationsOf(result.failure)).toEqual([
        { field: '/moduleIds/0', code: 'validation.invalid_value', params: {} },
      ]);
    }
  });

  it('reads the result of the module, with and without the statistics of B11', async () => {
    const { h, project, run, api } = setup();
    const full = await api.getModuleResult(run.id, 'input_sequence');
    expect(full).toMatchObject({
      ok: true,
      data: { schema: 'input_sequence.summary/1', document: { sequencesTotal: 1 } },
    });
    const second = h.api.addRun(project.id, {});
    h.api.setModuleResult(second.id, 'input_sequence', structureOnly(), 'input_sequence.summary/1');
    expect(await api.getModuleResult(second.id, 'input_sequence')).toMatchObject({
      ok: true,
      data: { document: { thresholds: null } },
    });
  });

  type Doc = ReturnType<typeof mixedSession>;
  /** A copy of the mixed session in which `change` has put one member of the document in a wrong type. */
  const broken = (change: (document: Record<string, any>) => void): Doc => {
    const document = structuredClone(mixedSession()) as unknown as Record<string, any>;
    change(document);
    return document as unknown as Doc;
  };
  const entry = (document: Record<string, any>) => document['sequences'][0];
  const control = (document: Record<string, any>) => entry(document).controls[0];

  it('accepts the mixed session, whose nulls are all documented', async () => {
    const { run, api } = setup(mixedSession());
    expect(await api.getModuleResult(run.id, 'input_sequence')).toMatchObject({ ok: true });
  });

  it('accepts the document of the B11 golden file, number for number', async () => {
    const { run, api } = setup(goldenBroken());
    expect(await api.getModuleResult(run.id, 'input_sequence')).toMatchObject({ ok: true });
  });

  it.each<[string, Doc]>([
    ['without the totals', { sequences: [] } as unknown as Doc],
    [
      'with a recording list that is not a list',
      { ...structureOnly(), sequences: {} } as unknown as Doc,
    ],
    ['with a total that is not a number', broken((d) => (d['sequencesTotal'] = '8'))],
    ['with a total that is not whole', broken((d) => (d['sequencesTotal'] = 1.5))],
    ['with an analyzed count that is null', broken((d) => (d['sequencesAnalyzed'] = null))],
    ['with thresholds that are not a record', broken((d) => (d['thresholds'] = 5))],
    ['with a threshold that is missing', broken((d) => delete d['thresholds'].maxResponseMs)],
    [
      'with a threshold that is not whole',
      broken((d) => (d['thresholds'].restNoisePermille = 2.5)),
    ],
    [
      'with a threshold that is a string',
      broken((d) => (d['thresholds'].maxAxisGapPermille = '9')),
    ],
    ['with a recording without its path', broken((d) => (entry(d).path = 1))],
    ['with a state that is not text', broken((d) => (entry(d).state = 1))],
    ['with a recording that is not a record', broken((d) => (entry(d).recording = 'x'))],
    ['with a recording name that is a number', broken((d) => (entry(d).recording.name = 7))],
    ['with a recording profile that is a number', broken((d) => (entry(d).recording.profile = 7))],
    ['with devices that are not a list', broken((d) => (entry(d).devices = {}))],
    ['with devices that are not records', broken((d) => (entry(d).devices = [1]))],
    ['with a device id that is not text', broken((d) => (entry(d).devices[0].id = 1))],
    ['with a device kind that is not text', broken((d) => (entry(d).devices[0].kind = null))],
    ['with a device that has no control count', broken((d) => delete entry(d).devices[0].controls)],
    [
      'with a device control count that is not whole',
      broken((d) => (entry(d).devices[0].controls = 0.5)),
    ],
    ['with events that are not a number', broken((d) => (entry(d).events = '3'))],
    ['with applied rows that are not a number', broken((d) => (entry(d).applied = null))],
    ['with a duration that is not a number', broken((d) => (entry(d).durationMs = '1'))],
    ['with a duration that is not whole', broken((d) => (entry(d).durationMs = 1.5))],
    ['with an activity that is not a list', broken((d) => (entry(d).activity = 5))],
    ['with an activity that is not a list of numbers', broken((d) => (entry(d).activity[3] = 'a'))],
    ['with an activity of the wrong length', broken((d) => (entry(d).activity = [1, 2, 3]))],
    ['with an activity count that is not whole', broken((d) => (entry(d).activity[0] = 0.5))],
    [
      'with omitted controls that are not a number',
      broken((d) => (entry(d).controlsOmitted = '3')),
    ],
    ['with controls that are not a list', broken((d) => (entry(d).controls = null))],
    ['with a control that is not a record', broken((d) => (entry(d).controls = [null]))],
    ['with a control device that is not text', broken((d) => (control(d).device = 1))],
    ['with a control name that is not text', broken((d) => (control(d).control = 1))],
    ['with a control type that is not text', broken((d) => (control(d).type = 1))],
    ['with samples that are not a number', broken((d) => (control(d).samples = '9'))],
    ['with applied samples that are missing', broken((d) => delete control(d).appliedSamples)],
    ['with a reach that is a string', broken((d) => (control(d).reachPositivePermille = '9'))],
    [
      'with a negative reach that is not whole',
      broken((d) => (control(d).reachNegativePermille = 9.5)),
    ],
    ['with steady samples that are a string', broken((d) => (control(d).steadySamples = '1'))],
    ['with a dead zone that is a string', broken((d) => (control(d).deadZonePermille = '1'))],
    ['with a dead zone that is missing', broken((d) => delete control(d).deadZonePermille)],
    ['with a response that is not a record', broken((d) => (control(d).response = 1))],
    [
      'with response onsets that are not a number',
      broken((d) => (control(d).response.onsets = '1')),
    ],
    [
      'with unanswered onsets that are null',
      broken((d) => (control(d).response.unanswered = null)),
    ],
    ['with a p50 that is a string', broken((d) => (control(d).response.p50Ms = '1'))],
    ['with a p95 that is not whole', broken((d) => (control(d).response.p95Ms = 1.5))],
    ['with a p95 that is missing', broken((d) => delete control(d).response.p95Ms)],
    ['with a curve that is not a list', broken((d) => (control(d).curve = {}))],
    ['with a curve of the wrong length', broken((d) => (control(d).curve = [1, 2, 3]))],
    ['with a curve point that is not a number', broken((d) => (control(d).curve[0] = 'a'))],
    ['with a curve point above 1000', broken((d) => (control(d).curve[0] = 1001))],
    ['with a curve point below 0', broken((d) => (control(d).curve[0] = -1))],
  ])(
    'answers a result %s as an unreadable answer, never as a broken template',
    async (_name, document) => {
      const { run, api } = setup(document);
      expect(await api.getModuleResult(run.id, 'input_sequence')).toMatchObject(unreadable);
    },
  );
});
