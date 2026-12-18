// The mocked API is what every other test relies on, so it is tested against the contract examples too.
import { describe, expect, it } from 'vitest';
import { API_CONTRACT_VERSION } from '../app/api/generated/api-meta';
import { API_EXAMPLES } from './generated/api-examples';
import { structureOnly } from './input-sequence-fixtures';
import { MockApi, type MockRequest, createMockFetch, exampleFindings } from './mock-api';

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
        patch({
          language: 'pt-BR',
          ai: {
            enabled: true,
            baseUrl: 'https://api.example.com/v1',
            model: 'm',
            apiKey: 'sk-secret',
          },
        }),
      );
      expect(answer.status).toBe(200);
      const settings = body(answer) as { language: string; ai: Record<string, unknown> };
      expect(settings.language).toBe('pt-BR');
      expect(settings.ai).toMatchObject({ enabled: true, model: 'm', apiKeyConfigured: true });
      expect(JSON.stringify(settings)).not.toContain('sk-secret');
      expect(body(api.handle(patch({ ai: { enabled: false, apiKey: null } })))).toMatchObject({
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

// ---------------------------------------------------------------- F2: projects, runs, findings, artifacts

const json = (method: string, path: string, value: unknown, query = ''): MockRequest =>
  request(method, path, {
    headers: { 'content-type': 'application/json' },
    body: typeof value === 'string' ? value : JSON.stringify(value),
    query,
  });
const get = (api: MockApi, path: string, query = ''): { status: number; data: any } => {
  const answer = api.handle(request('GET', path, { query }));
  return { status: answer.status, data: answer.body === '' ? undefined : body(answer) };
};
const violationsOf = (answer: { data: any }): { field: string; code: string }[] =>
  (answer.data.params.violations as { field: string; code: string }[]).map(({ field, code }) => ({
    field,
    code,
  }));

describe('MockApi projects', () => {
  it('lists the projects of the contract examples, newest first, paged and sorted', () => {
    const api = new MockApi();
    const all = get(api, '/projects');
    expect(all.status).toBe(200);
    expect(all.data.items.map((p: { name: string }) => p.name)).toEqual([
      'Starfall',
      'Moonlit Courier',
    ]);
    expect(all.data).toMatchObject({ total: 2, limit: 50, offset: 0 });
    expect(get(api, '/projects', 'sort=name').data.items[0].name).toBe('Moonlit Courier');
    expect(get(api, '/projects', 'sort=-name').data.items[0].name).toBe('Starfall');
    expect(get(api, '/projects', 'sort=createdAt').data.items[0].name).toBe('Moonlit Courier');
    const second = get(api, '/projects', 'limit=1&offset=1');
    expect(second.data).toMatchObject({ total: 2, limit: 1, offset: 1 });
    expect(second.data.items).toHaveLength(1);
  });

  it('shows the run count and the latest run of each project', () => {
    const api = new MockApi();
    const starfall = api.allProjects().find((p) => p.name === 'Starfall');
    expect(starfall?.runCount).toBe(3);
    expect(starfall?.lastRun).not.toBeNull();
    expect(api.allProjects().find((p) => p.name === 'Moonlit Courier')).toMatchObject({
      runCount: 0,
      lastRun: null,
    });
    expect(new MockApi({ empty: true }).allProjects()).toEqual([]);
  });

  it('rejects an invalid query with every violation at once', () => {
    const api = new MockApi();
    const answer = get(api, '/projects', 'limit=0&offset=x&sort=bogus');
    expect(answer.status).toBe(400);
    expect(violationsOf(answer)).toEqual([
      { field: '/query/limit', code: 'validation.out_of_range' },
      { field: '/query/offset', code: 'validation.invalid_type' },
      { field: '/query/sort', code: 'validation.invalid_value' },
    ]);
    expect(violationsOf(get(api, '/projects', 'limit=1&limit=2&sort=name&sort=-name'))).toEqual([
      { field: '/query/limit', code: 'validation.invalid_value' },
      { field: '/query/sort', code: 'validation.invalid_value' },
    ]);
  });

  it('creates a project and answers 201 with the new resource', () => {
    const api = new MockApi({ empty: true });
    const answer = api.handle(json('POST', '/projects', { name: '  Nebula  ' }));
    expect(answer.status).toBe(201);
    expect(body(answer)).toMatchObject({ name: 'Nebula', runCount: 0, lastRun: null });
    expect(api.allProjects()).toHaveLength(1);
  });

  it.each([
    [{ name: '' }, 'validation.empty'],
    [{ name: '   ' }, 'validation.empty'],
    [{ name: 'x'.repeat(121) }, 'validation.too_long'],
    [{ name: 'a\u0007b' }, 'validation.invalid_characters'],
    [{ name: 'a\u{202E}b' }, 'validation.invalid_characters'],
    [{}, 'validation.required'],
    [{ name: 3 }, 'validation.invalid_type'],
    [{ name: 'ok', other: 1 }, 'validation.unknown_field'],
  ])('rejects the project body %j with %s', (value, code) => {
    const answer = new MockApi().handle(json('POST', '/projects', value));
    expect(answer.status).toBe(400);
    expect(violationsOf({ data: body(answer) })[0]?.code).toBe(code);
  });

  it('rejects an empty body, invalid JSON, a body that is not an object and a wrong media type', () => {
    const api = new MockApi();
    expect(api.handle(json('POST', '/projects', '')).status).toBe(400);
    expect(api.handle(json('POST', '/projects', '{')).status).toBe(400);
    expect(body(api.handle(json('POST', '/projects', '[]')))).toMatchObject({
      code: 'validation.failed',
    });
    const wrong = api.handle(
      request('POST', '/projects', { headers: { 'content-type': 'text/plain' }, body: '{}' }),
    );
    expect(wrong.status).toBe(415);
  });

  it('gets and deletes a project, and answers 404 for an unknown one', () => {
    const api = new MockApi();
    const [project] = api.allProjects();
    expect(get(api, `/projects/${project?.id}`).data.name).toBe(project?.name);
    expect(get(api, '/projects/nope').status).toBe(404);
    expect(api.handle(request('DELETE', '/projects/nope')).status).toBe(404);
    const deleted = api.handle(request('DELETE', `/projects/${project?.id}`));
    expect(deleted.status).toBe(204);
    expect(deleted.body).toBe('');
    expect(deleted.headers['Content-Type']).toBeUndefined();
    expect(get(api, `/projects/${project?.id}`).status).toBe(404);
  });

  it('refuses to delete a project that has a running run (409) and cancels its queued runs with it', () => {
    const api = new MockApi({ empty: true });
    const project = api.addProject('P');
    const queued = api.addRun(project.id, { status: 'queued', phase: null });
    const running = api.addRun(project.id, { status: 'running', phase: 'analyzing' });
    const blocked = api.handle(request('DELETE', `/projects/${project.id}`));
    expect(blocked.status).toBe(409);
    api.advance(running.id);
    expect(api.handle(request('DELETE', `/projects/${project.id}`)).status).toBe(204);
    expect(api.run(queued.id)).toBeUndefined();
  });
});

describe('MockApi runs', () => {
  const start = (api: MockApi, projectId: string, input: unknown): ReturnType<MockApi['handle']> =>
    api.handle(json('POST', `/projects/${projectId}/runs`, { input }));
  const folder = (path = '/home/dev/builds/new'): { kind: string; path: string } => ({
    kind: 'folder',
    path,
  });

  it('starts a run: 202, queued, no engine yet, and listed first', () => {
    const api = new MockApi();
    const [project] = api.allProjects();
    const answer = start(api, project?.id ?? '', folder());
    expect(answer.status).toBe(202);
    expect(body(answer)).toMatchObject({
      status: 'queued',
      phase: null,
      engine: null,
      startedAt: null,
      modules: [],
      input: { kind: 'folder', path: '/home/dev/builds/new' },
    });
    const listed = get(api, `/projects/${project?.id}/runs`, 'limit=1');
    expect(listed.data.items[0].input.path).toBe('/home/dev/builds/new');
  });

  it('walks a run through queued, ingesting, analyzing and completed, one step per request', () => {
    const api = new MockApi({ empty: true });
    const project = api.addProject('P');
    api.runPlan = () => ({
      artifacts: 4,
      outcome: 'completed',
      findings: [
        {
          moduleId: 'core',
          code: 'core.input_empty',
          severity: 'medium',
          params: {},
          location: { path: null, line: null },
          evidence: { excerpt: null },
        },
      ],
    });
    const run = body(start(api, project.id, folder())) as { id: string };
    const states = [1, 2, 3, 4].map(() => {
      const current = get(api, `/runs/${run.id}`).data;
      return `${current.status}/${current.phase}`;
    });
    expect(states).toEqual([
      'running/ingesting',
      'running/analyzing',
      'completed/null',
      'completed/null',
    ]);
    const done = get(api, `/runs/${run.id}`).data;
    expect(done.summary).toMatchObject({ artifacts: 4, findings: 1, bySeverity: { medium: 1 } });
    expect(done.modules).toEqual([
      { moduleId: 'core', version: '0.1.0', status: 'completed', findings: 1, hasResult: false },
    ]);
    expect(done.finishedAt).not.toBeNull();
    expect(get(api, '/runs/nope').status).toBe(404);
  });

  it('adds core.run_failed to a run whose plan fails, and moves runs of a listing', () => {
    const api = new MockApi({ empty: true });
    const project = api.addProject('P');
    api.runPlan = () => ({ artifacts: 1, findings: [], outcome: 'failed' });
    const run = body(start(api, project.id, folder())) as { id: string };
    for (let i = 0; i < 3; i++) get(api, `/projects/${project.id}/runs`);
    expect(api.run(run.id)?.status).toBe('failed');
    expect(api.findingsOf(run.id).map((f) => f.code)).toEqual(['core.run_failed']);
    expect(api.run(run.id)?.modules[0]?.status).toBe('failed');
  });

  it('does not move a run by itself when autoAdvance is off, and a finished run stays as it is', () => {
    const api = new MockApi({ empty: true });
    api.autoAdvance = false;
    const project = api.addProject('P');
    const run = body(start(api, project.id, folder())) as { id: string };
    get(api, `/runs/${run.id}`);
    get(api, `/projects/${project.id}/runs`);
    expect(api.run(run.id)?.status).toBe('queued');
    for (let i = 0; i < 4; i++) api.advance(run.id);
    expect(api.run(run.id)?.status).toBe('completed');
    api.advance('unknown');
  });

  it.each([
    ['no path', { kind: 'folder' }, '/input/path', 'validation.required'],
    ['no kind', { path: '/x' }, '/input/kind', 'validation.required'],
    ['unknown kind', { kind: 'tar', path: '/x' }, '/input/kind', 'validation.invalid_value'],
    ['kind of a wrong type', { kind: 3, path: '/x' }, '/input/kind', 'validation.invalid_type'],
    ['empty path', { kind: 'folder', path: '' }, '/input/path', 'validation.empty'],
    ['path of a wrong type', { kind: 'folder', path: 3 }, '/input/path', 'validation.invalid_type'],
    ['relative path', { kind: 'folder', path: 'a/b' }, '/input/path', 'validation.invalid_path'],
    ['UNC path', { kind: 'folder', path: '//s/share' }, '/input/path', 'validation.invalid_path'],
    ['path with ..', { kind: 'folder', path: '/a/../b' }, '/input/path', 'validation.invalid_path'],
    [
      'path too long',
      { kind: 'folder', path: `/${'a'.repeat(4096)}` },
      '/input/path',
      'validation.too_long',
    ],
    [
      'unknown member',
      { kind: 'folder', path: '/x', extra: 1 },
      '/input/extra',
      'validation.unknown_field',
    ],
    ['input that is not an object', 'text', '/input', 'validation.invalid_type'],
  ])('rejects the input with %s: %s -> %s', (_label, input, field, code) => {
    const api = new MockApi();
    const [project] = api.allProjects();
    const answer = start(api, project?.id ?? '', input);
    expect(answer.status).toBe(400);
    expect(violationsOf({ data: body(answer) })).toContainEqual({ field, code });
  });

  it('rejects a run body without input, with an unknown member, that is not an object, or malformed', () => {
    const api = new MockApi();
    const [project] = api.allProjects();
    const path = `/projects/${project?.id}/runs`;
    expect(violationsOf({ data: body(api.handle(json('POST', path, {}))) })).toEqual([
      { field: '/input', code: 'validation.required' },
    ]);
    expect(
      violationsOf({ data: body(api.handle(json('POST', path, { input: folder(), more: 1 }))) }),
    ).toContainEqual({ field: '/more', code: 'validation.unknown_field' });
    expect(body(api.handle(json('POST', path, '[]')))).toMatchObject({
      code: 'validation.failed',
    });
    expect(api.handle(json('POST', path, '')).status).toBe(400);
    expect(
      api.handle(request('POST', path, { headers: { 'content-type': 'text/plain' }, body: '{}' }))
        .status,
    ).toBe(415);
  });

  it('answers 404 when the project of a run does not exist', () => {
    const api = new MockApi();
    expect(start(api, 'nope', folder()).status).toBe(404);
    expect(get(api, '/projects/nope/runs').status).toBe(404);
  });

  it('checks the input against the fake file system when one is set (422)', () => {
    const api = new MockApi();
    api.fileSystem = {
      '/ok': 'folder',
      '/file': 'file',
      '/pipe': 'other',
      '/locked': 'unreadable',
      '/build.zip': 'zip',
      '/broken.zip': 'bad_zip',
    };
    const [project] = api.allProjects();
    const code = (kind: string, path: string): string =>
      (body(start(api, project?.id ?? '', { kind, path })) as { code: string }).code;
    expect(start(api, project?.id ?? '', { kind: 'folder', path: '/ok' }).status).toBe(202);
    expect(start(api, project?.id ?? '', { kind: 'zip', path: '/build.zip' }).status).toBe(202);
    expect(code('folder', '/missing')).toBe('input.not_found');
    expect(code('folder', '/locked')).toBe('input.not_readable');
    expect(code('folder', '/file')).toBe('input.kind_mismatch');
    expect(body(start(api, project?.id ?? '', { kind: 'folder', path: '/build.zip' }))).toEqual({
      code: 'input.kind_mismatch',
      params: { actualKind: 'file' },
    });
    expect(body(start(api, project?.id ?? '', { kind: 'zip', path: '/ok' }))).toMatchObject({
      params: { actualKind: 'folder' },
    });
    expect(body(start(api, project?.id ?? '', { kind: 'zip', path: '/pipe' }))).toMatchObject({
      params: { actualKind: 'other' },
    });
    expect(code('zip', '/broken.zip')).toBe('input.archive_unreadable');
  });

  it('cancels a queued run, deletes a finished one, refuses a running one and answers 404', () => {
    const api = new MockApi({ empty: true });
    const project = api.addProject('P');
    const queued = api.addRun(project.id, { status: 'queued', phase: null });
    const running = api.addRun(project.id, { status: 'running', phase: 'ingesting' });
    const done = api.addRun(project.id, {});
    expect(api.handle(request('DELETE', `/runs/${running.id}`)).status).toBe(409);
    expect(api.handle(request('DELETE', `/runs/${queued.id}`)).status).toBe(204);
    expect(api.handle(request('DELETE', `/runs/${done.id}`)).status).toBe(204);
    expect(api.handle(request('DELETE', `/runs/${done.id}`)).status).toBe(404);
    expect(api.run(done.id)).toBeUndefined();
  });

  it('refuses to change a run or artifacts that do not exist', () => {
    const api = new MockApi({ empty: true });
    expect(() => api.setFindings('nope', [])).toThrow('No run nope');
    expect(() => api.setArtifacts('nope', [])).toThrow('No run nope');
  });
});

describe('MockApi findings, artifacts and modules', () => {
  const finding = (
    code: string,
    severity: string,
    path: string | null,
    moduleId = 'core',
  ): Parameters<MockApi['setFindings']>[1][number] =>
    ({
      moduleId,
      code,
      severity,
      params: {},
      location: { path, line: path === null ? null : 3 },
      evidence: { excerpt: path === null ? null : 'excerpt' },
    }) as never;
  const setup = (): { api: MockApi; runId: string } => {
    const api = new MockApi({ empty: true });
    const project = api.addProject('P');
    const run = api.addRun(project.id, { artifacts: 5 });
    api.setFindings(run.id, [
      finding('core.input_empty', 'medium', null),
      finding('core.entry_skipped', 'low', 'b/two.txt'),
      finding('core.entry_skipped', 'high', 'a/one.txt'),
      finding('core.run_failed', 'critical', 'a/zero.txt'),
      finding('core.module_failed', 'info', 'c/three.txt', 'other'),
    ]);
    return { api, runId: run.id };
  };
  const codes = (answer: { data: any }): string[] =>
    answer.data.items.map(
      (f: { severity: string; location: { path: string | null } }) =>
        `${f.severity}:${f.location.path}`,
    );

  it('sorts by severity (most severe first by default), code and path', () => {
    const { api, runId } = setup();
    const path = `/runs/${runId}/findings`;
    expect(codes(get(api, path))).toEqual([
      'critical:a/zero.txt',
      'high:a/one.txt',
      'medium:null',
      'low:b/two.txt',
      'info:c/three.txt',
    ]);
    expect(codes(get(api, path, 'sort=severity'))[0]).toBe('info:c/three.txt');
    expect(codes(get(api, path, 'sort=path'))[0]).toBe('medium:null');
    expect(codes(get(api, path, 'sort=-path'))[0]).toBe('info:c/three.txt');
    expect(get(api, path, 'sort=code').data.items[0].code).toBe('core.entry_skipped');
    expect(get(api, path, 'sort=-code').data.items[0].code).toBe('core.run_failed');
  });

  it('filters by severity, module, code and path prefix, and pages the result', () => {
    const { api, runId } = setup();
    const path = `/runs/${runId}/findings`;
    expect(get(api, path, 'severity=high&severity=low').data.total).toBe(2);
    expect(get(api, path, 'moduleId=other').data.total).toBe(1);
    expect(get(api, path, 'code=core.entry_skipped').data.total).toBe(2);
    expect(get(api, path, 'pathPrefix=a/').data.total).toBe(2);
    expect(get(api, path, 'code=core.nothing').data.total).toBe(0);
    expect(get(api, path, 'limit=2&offset=4').data).toMatchObject({ total: 5, offset: 4 });
    expect(get(api, path, 'limit=2&offset=4').data.items).toHaveLength(1);
  });

  it('rejects malformed filters like the contract: a severity or code outside its set, an empty or repeated pathPrefix', () => {
    const { api, runId } = setup();
    const answer = get(
      api,
      `/runs/${runId}/findings`,
      'severity=bogus&moduleId=Bad&code=nodots&pathPrefix=',
    );
    expect(violationsOf(answer)).toEqual([
      { field: '/query/severity', code: 'validation.invalid_value' },
      { field: '/query/moduleId', code: 'validation.invalid_value' },
      { field: '/query/code', code: 'validation.invalid_value' },
      { field: '/query/pathPrefix', code: 'validation.empty' },
    ]);
    expect(violationsOf(get(api, `/runs/${runId}/findings`, 'pathPrefix=a&pathPrefix=b'))).toEqual([
      { field: '/query/pathPrefix', code: 'validation.invalid_value' },
    ]);
    expect(get(api, '/runs/nope/findings').status).toBe(404);
  });

  it('lists artifacts sorted by path or size and filtered by prefix; 404 for an unknown run', () => {
    const { api, runId } = setup();
    const path = `/runs/${runId}/artifacts`;
    expect(get(api, path).data).toMatchObject({ total: 5 });
    expect(get(api, path, 'sort=-sizeBytes').data.items[0].sizeBytes).toBeGreaterThan(
      get(api, path, 'sort=sizeBytes').data.items[0].sizeBytes,
    );
    expect(
      get(api, path, 'sort=-path').data.items[0].path >= get(api, path).data.items[0].path,
    ).toBe(true);
    expect(get(api, path, 'pathPrefix=Assets/pack-0004').data.total).toBe(1);
    expect(get(api, '/runs/nope/artifacts').status).toBe(404);
    api.setArtifacts(runId, [{ id: 'x', path: 'only.bin', sizeBytes: 9 }]);
    expect(get(api, path).data.items).toEqual([{ id: 'x', path: 'only.bin', sizeBytes: 9 }]);
    expect(api.run(runId)?.summary.artifacts).toBe(1);
  });

  it('answers the module catalogue, and the findings of a contract example', () => {
    const api = new MockApi();
    expect(get(api, '/modules').data.items.map((m: { id: string }) => m.id)).toEqual([
      'audio_cues',
      'build_integrity',
      'core',
      'input_sequence',
      'layout_stress',
      'performance_budget',
      'session_stability',
      'ui_contrast',
    ]);
    expect(exampleFindings('page').length).toBeGreaterThan(0);
    expect(() => exampleFindings('nope')).toThrow('The contract has no example');
  });
});

describe('MockApi and the examples of API 0.3.0', () => {
  it('lists the projects exactly as the listProjects example does (three runs, the latest one failed)', () => {
    const example = API_EXAMPLES.listProjects['200'].page;
    const listed = get(new MockApi(), '/projects');
    expect(listed.data).toEqual(example);
    const starfall = example.items.find((project) => project.name === 'Starfall');
    expect(starfall?.runCount).toBe(3);
    expect(starfall?.lastRun?.status).toBe('failed');
  });

  it('answers the queued run examples of getRun and listRuns, and starts a run with the same shape', () => {
    const api = new MockApi();
    const [project] = api.allProjects();
    const queued = API_EXAMPLES.getRun['200'].queued;
    expect(queued).toMatchObject({ status: 'queued', phase: null, engine: null, startedAt: null });

    api.forceNext('getRun', '200', 'queued');
    expect(get(api, `/runs/${queued.id}`).data).toEqual(queued);
    api.forceNext('listRuns', '200', 'queued');
    expect(get(api, `/projects/${project?.id}/runs`).data).toEqual(
      API_EXAMPLES.listRuns['200'].queued,
    );

    const started = body(
      api.handle(json('POST', `/projects/${project?.id}/runs`, { input: queued.input })),
    ) as Record<string, unknown>;
    expect(Object.keys(started).sort()).toEqual(Object.keys(queued).sort());
    expect(started).toMatchObject({
      status: queued.status,
      phase: queued.phase,
      engine: queued.engine,
      startedAt: queued.startedAt,
      finishedAt: queued.finishedAt,
      summary: queued.summary,
      modules: queued.modules,
    });
  });

  it('serves the version example with the contract version of the generated client', () => {
    const version = get(new MockApi(), '/version').data;
    expect(version).toEqual(API_EXAMPLES.getVersion['200'].versions);
    expect(API_CONTRACT_VERSION).toBe('0.9.0');
  });
});

describe('MockApi settings rules of 0.2.0', () => {
  it('clears the stored key when the base URL changes, unless the same request sets a key', () => {
    const api = new MockApi();
    api.handle(patch({ ai: { baseUrl: 'https://one.example/v1', apiKey: 'k' } }));
    expect(get(api, '/settings').data.ai.apiKeyConfigured).toBe(true);
    api.handle(patch({ ai: { baseUrl: 'https://one.example/v1' } }));
    expect(get(api, '/settings').data.ai.apiKeyConfigured).toBe(true);
    api.handle(patch({ ai: { baseUrl: 'https://two.example/v1' } }));
    expect(get(api, '/settings').data.ai.apiKeyConfigured).toBe(false);
    api.handle(patch({ ai: { baseUrl: 'https://three.example/v1', apiKey: 'k2' } }));
    expect(get(api, '/settings').data.ai.apiKeyConfigured).toBe(true);
  });

  it('turns AI on only with an address, a model and a key (settings.ai_incomplete, field /ai/enabled)', () => {
    const api = new MockApi();
    const answer = api.handle(patch({ ai: { enabled: true, baseUrl: 'https://one.example/v1' } }));
    expect(answer.status).toBe(400);
    expect(body(answer)).toMatchObject({
      params: {
        violations: [
          {
            field: '/ai/enabled',
            code: 'settings.ai_incomplete',
            params: { missing: ['model', 'apiKey'] },
          },
        ],
      },
    });
    expect(get(api, '/settings').data.ai.enabled).toBe(false);
  });

  it.each([
    ['', 'validation.empty'],
    ['not a url', 'validation.invalid_url'],
    ['ftp://one.example', 'validation.invalid_url'],
    ['https://user:pw@one.example', 'validation.invalid_url'],
    ['https://one.example/v1?x=1', 'validation.invalid_url'],
    ['https://one.example/v1#frag', 'validation.invalid_url'],
    ['http://one.example/v1', 'validation.insecure_url'],
  ])('rejects the base URL %j with %s', (baseUrl, code) => {
    const answer = new MockApi().handle(patch({ ai: { baseUrl } }));
    expect(answer.status).toBe(400);
    expect(violationsOf({ data: body(answer) })).toEqual([{ field: '/ai/baseUrl', code }]);
  });

  it('accepts plain http for this computer', () => {
    const answer = new MockApi().handle(patch({ ai: { baseUrl: 'http://localhost:11434/v1' } }));
    expect(answer.status).toBe(200);
  });
});

describe('MockApi settings rules of 0.2.3', () => {
  const baseUrlCode = (baseUrl: string): string | undefined => {
    const answer = new MockApi().handle(patch({ ai: { baseUrl } }));
    return answer.status === 200 ? undefined : violationsOf({ data: body(answer) })[0]?.code;
  };

  it.each([
    'https://169.254.169.254/v1',
    'https://169.254.0.1',
    'https://0.0.0.0',
    'https://0.1.2.3',
    'https://224.0.0.1',
    'https://100.100.100.200',
    'https://168.63.129.16',
    'https://metadata',
    'https://Metadata.Google.Internal/computeMetadata',
    'https://[fe80::1]/v1',
    'https://[::]/v1',
    'https://[ff02::1]/v1',
    'https://[fd00:ec2::254]/v1',
    'https://[::169.254.169.254]/v1',
    'https://[64:ff9b::a9fe:a9fe]/v1',
    'https://2130706433',
    'https://0x7f.1',
    'https://1.2.3.256',
    'https://my_host.example',
    'https://one.example:0',
    'https://one.example:65536',
    'https://one.example:',
    'https://one\\.example',
    'https://\u{00E9}.example',
    'https://one.example/a b',
    ' https://one.example',
  ])('rejects the base URL %j as validation.invalid_url', (baseUrl) => {
    expect(baseUrlCode(baseUrl)).toBe('validation.invalid_url');
  });

  it.each([
    'https://10.0.0.5:8443/v1',
    'https://172.16.0.9',
    'https://192.168.1.20/v1',
    'https://[fd12:3456::1]/v1',
    'https://api.openai.example:443/v1',
    'https://models.internal.example./v1',
    'http://127.0.0.1:1234/v1',
    'http://[::1]:8080/v1',
    'HTTP://LOCALHOST:11434',
  ])('accepts the base URL %j (private networks and this computer are allowed)', (baseUrl) => {
    expect(baseUrlCode(baseUrl)).toBeUndefined();
  });

  it('keeps the base URL exactly as sent', () => {
    const api = new MockApi();
    api.handle(patch({ ai: { baseUrl: 'HTTPS://One.Example:443/V1/' } }));
    expect(get(api, '/settings').data.ai.baseUrl).toBe('HTTPS://One.Example:443/V1/');
  });

  it.each(['has space', 'tab\there', 'caf\u{00E9}', 'k\u{0000}', 'k\u{202E}x', 'sk-\u{1F511}'])(
    'rejects the key %j as validation.invalid_characters at /ai/apiKey, and stores nothing',
    (apiKey) => {
      const api = new MockApi();
      const answer = api.handle(patch({ ai: { apiKey } }));
      expect(answer.status).toBe(400);
      expect(violationsOf({ data: body(answer) })).toEqual([
        { field: '/ai/apiKey', code: 'validation.invalid_characters' },
      ]);
      expect(get(api, '/settings').data.ai.apiKeyConfigured).toBe(false);
    },
  );

  it('accepts a key of printable ASCII, never returns it, and rejects an empty one', () => {
    const api = new MockApi();
    const key = 'sk-proj_AbC123!"#$%&\'()*+,-./:;<=>?@[\\]^`{|}~';
    const answer = api.handle(patch({ ai: { apiKey: key } }));
    expect(answer.status).toBe(200);
    expect(answer.body).not.toContain('sk-proj');
    expect(get(api, '/settings').data.ai).toEqual({
      enabled: false,
      baseUrl: null,
      model: null,
      apiKeyConfigured: true,
    });
    expect(violationsOf({ data: body(api.handle(patch({ ai: { apiKey: '' } }))) })).toEqual([
      { field: '/ai/apiKey', code: 'validation.empty' },
    ]);
  });

  it('reports at most 20 unknown members, the body ones before those of ai, in body order', () => {
    const extra = Object.fromEntries(Array.from({ length: 25 }, (_, n) => [`x${n}`, 1]));
    const answer = new MockApi().handle(patch({ first: 1, ai: { ...extra, enabled: false } }));
    const reported = violationsOf({ data: body(answer) });
    expect(answer.status).toBe(400);
    expect(reported).toHaveLength(20);
    expect(reported.every((entry) => entry.code === 'validation.unknown_field')).toBe(true);
    expect(reported[0]).toEqual({ field: '/first', code: 'validation.unknown_field' });
    expect(reported[1]?.field).toBe('/ai/x0');
    expect(reported[19]?.field).toBe('/ai/x18');
  });

  it('echoes at most 128 characters of an unknown member name, and refuses apiKeyConfigured', () => {
    const api = new MockApi();
    const long = api.handle(patch({ ['m'.repeat(200)]: 1 }));
    expect(violationsOf({ data: body(long) })[0]?.field).toBe(`/${'m'.repeat(128)}`);
    const readOnly = api.handle(patch({ ai: { apiKeyConfigured: true } }));
    expect(violationsOf({ data: body(readOnly) })).toEqual([
      { field: '/ai/apiKeyConfigured', code: 'validation.unknown_field' },
    ]);
  });

  it('answers ai_incomplete for an enabled AI whose address changed without a key, and lets it be turned off', () => {
    const api = new MockApi();
    api.handle(
      patch({
        ai: { enabled: true, baseUrl: 'https://one.example/v1', model: 'm', apiKey: 'k' },
      }),
    );
    const moved = api.handle(patch({ ai: { baseUrl: 'https://two.example/v1' } }));
    expect(moved.status).toBe(400);
    expect(body(moved)).toMatchObject({
      params: {
        violations: [
          { field: '/ai/enabled', code: 'settings.ai_incomplete', params: { missing: ['apiKey'] } },
        ],
      },
    });
    expect(get(api, '/settings').data.ai).toMatchObject({
      enabled: true,
      baseUrl: 'https://one.example/v1',
      apiKeyConfigured: true,
    });
    const off = api.handle(patch({ ai: { enabled: false, baseUrl: 'https://two.example/v1' } }));
    expect(off.status).toBe(200);
    expect(get(api, '/settings').data.ai).toMatchObject({
      enabled: false,
      baseUrl: 'https://two.example/v1',
      apiKeyConfigured: false,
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

describe('MockApi module results and AI reports (API 0.3.0)', () => {
  const run = (api: MockApi, withResult = true): string => {
    const project = api.addProject('Aurora');
    const added = api.addRun(project.id, { findings: [], artifacts: 3 });
    if (withResult)
      api.setModuleResult(
        added.id,
        'build_integrity',
        API_EXAMPLES.getModuleResult['200'].brokenBuild.document,
      );
    return added.id;
  };
  const aiOn = (api: MockApi): void => {
    api.settings = structuredClone(API_EXAMPLES.getSettings['200'].aiEnabled) as never;
  };
  const path = (runId: string, moduleId: string, tail: string): string =>
    `/runs/${runId}/modules/${moduleId}/${tail}`;

  it('serves the result of a module that put one, with its schema, and nothing for a module that did not', () => {
    const api = new MockApi({ empty: true });
    const runId = run(api);
    const answer = get(api, path(runId, 'build_integrity', 'result'));
    expect(answer.status).toBe(200);
    expect(answer.data).toMatchObject({
      runId,
      moduleId: 'build_integrity',
      schema: 'build_integrity.summary/1',
      document: API_EXAMPLES.getModuleResult['200'].brokenBuild.document,
    });
    expect(get(api, path(runId, 'core', 'result'))).toMatchObject({
      status: 404,
      data: API_EXAMPLES.getModuleResult['404'].moduleRunNotFound,
    });
    expect(get(api, path(runId, 'ghost', 'result')).status).toBe(404);
    expect(get(api, path('not-a-uuid', 'core', 'result')).status).toBe(404);
  });

  it('answers 404 for an unknown run and 409 for a module that is still running', () => {
    const api = new MockApi({ empty: true });
    const unknown = get(api, path('0198f3ee-0000-7000-8000-000000000000', 'core', 'result'));
    expect(unknown).toMatchObject({
      status: 404,
      data: API_EXAMPLES.getModuleResult['404'].runNotFound,
    });
    const project = api.addProject('Aurora');
    const running = api.addRun(project.id, {
      status: 'running',
      phase: 'analyzing',
      modules: [
        { moduleId: 'core', version: '0.1.0', status: 'running', findings: 0, hasResult: false },
      ],
    });
    const queued = api.addRun(project.id, { status: 'queued', modules: [] });
    api.autoAdvance = false;
    expect(get(api, path(running.id, 'core', 'result'))).toMatchObject({
      status: 409,
      data: API_EXAMPLES.getModuleResult['409'].moduleRunInProgress,
    });
    expect(get(api, path(queued.id, 'core', 'result'))).toMatchObject({
      status: 409,
      data: API_EXAMPLES.getModuleResult['409'].moduleRunInProgress,
    });
  });

  it('allows only GET on the result and the preview, and GET and POST on the report', () => {
    const api = new MockApi({ empty: true });
    const runId = run(api);
    const put = api.handle(request('PUT', path(runId, 'build_integrity', 'result')));
    expect(put.status).toBe(405);
    expect(put.headers['Allow']).toBe('GET');
    expect(
      api.handle(request('POST', path(runId, 'build_integrity', 'ai-report/preview'))).status,
    ).toBe(405);
    const report = api.handle(request('DELETE', path(runId, 'build_integrity', 'ai-report')));
    expect(report.status).toBe(405);
    expect(report.headers['Allow']).toBe('GET, POST');
  });

  it('serves the preview only for a module whose catalogue entry has an AI report', () => {
    const api = new MockApi({ empty: true });
    const runId = run(api);
    const answer = get(api, path(runId, 'build_integrity', 'ai-report/preview'));
    expect(answer.status).toBe(200);
    expect(answer.data).toMatchObject({ runId, moduleId: 'build_integrity', language: 'pt-BR' });
    expect(get(api, path(runId, 'core', 'ai-report/preview')).status).toBe(404);
  });

  it('refuses a report with 409 ai.not_available when AI is off or not set up, with the reason', () => {
    const api = new MockApi({ empty: true });
    const runId = run(api);
    const target = path(runId, 'build_integrity', 'ai-report');
    const off = api.handle(request('POST', target));
    expect(off.status).toBe(409);
    expect(body(off)).toEqual(API_EXAMPLES.requestAiReport['409'].aiOff);
    aiOn(api);
    api.settings = { ...api.settings, ai: { ...api.settings.ai, apiKeyConfigured: false } };
    const incomplete = api.handle(request('POST', target));
    expect(body(incomplete)).toEqual(API_EXAMPLES.requestAiReport['409'].aiNotConfigured);
  });

  it('rejects a body on the request of a report', () => {
    const api = new MockApi({ empty: true });
    const runId = run(api);
    aiOn(api);
    const answer = api.handle(
      json('POST', path(runId, 'build_integrity', 'ai-report'), { anything: true }),
    );
    expect(answer.status).toBe(400);
    expect(body(answer)).toEqual(API_EXAMPLES.requestAiReport['400'].body);
  });

  it('starts a report (202), refuses a second while it is pending, and ends it after the planned reads', () => {
    const api = new MockApi({ empty: true });
    const runId = run(api);
    aiOn(api);
    api.aiReportPolls = 2;
    const target = path(runId, 'build_integrity', 'ai-report');
    expect(get(api, target).status).toBe(404);
    const started = api.handle(request('POST', target));
    expect(started.status).toBe(202);
    expect(body(started)).toMatchObject({ status: 'pending', runId, moduleId: 'build_integrity' });
    expect(api.handle(request('POST', target)).status).toBe(409);
    expect(get(api, target).data.status).toBe('pending');
    expect(get(api, target).data.status).toBe('pending');
    const ready = get(api, target);
    expect(ready.data).toMatchObject({ status: 'ready', text: api.aiReportText, failure: null });
    expect(api.aiReportOf(runId, 'build_integrity')?.status).toBe('ready');
    // The report is finished: a new request starts another one.
    expect(api.handle(request('POST', target)).status).toBe(202);
  });

  it('answers the request of a report with the Location of the report, and checks AI before a pending report', () => {
    const api = new MockApi({ empty: true });
    const runId = run(api);
    aiOn(api);
    const target = path(runId, 'build_integrity', 'ai-report');
    const started = api.handle(request('POST', target));
    expect(started.headers['location']).toBe(
      `/api/v1/runs/${runId}/modules/build_integrity/ai-report`,
    );
    // AI is turned off while the report is pending: ai.not_available comes before ai_report.in_progress.
    api.settings = { ...api.settings, ai: { ...api.settings.ai, enabled: false } };
    expect(body(api.handle(request('POST', target)))).toEqual(
      API_EXAMPLES.requestAiReport['409'].aiOff,
    );
    aiOn(api);
    expect(body(api.handle(request('POST', target)))).toEqual(
      API_EXAMPLES.requestAiReport['409'].reportInProgress,
    );
  });

  it('answers the read of a report with 404 only, in the order of the contract, and never 409 module_run.in_progress', () => {
    const api = new MockApi({ empty: true });
    const project = api.addProject('Borealis');
    const finished = run(api);
    const running = api.addRun(project.id, {
      status: 'running',
      modules: [
        {
          moduleId: 'build_integrity',
          version: '0.1.0',
          status: 'running',
          findings: 0,
          hasResult: false,
        },
      ],
    });
    const queued = api.addRun(project.id, { status: 'queued', modules: [] });
    api.autoAdvance = false;
    const code = (runId: string, moduleId: string) => get(api, path(runId, moduleId, 'ai-report'));
    expect(code('019b2a64-0000-7000-8000-000000000000', 'build_integrity')).toMatchObject({
      status: 404,
      data: API_EXAMPLES.getAiReport['404'].runNotFound,
    });
    // The module has no AI report, or the run is still going and nothing was asked.
    for (const answer of [
      code(finished, 'core'),
      code(running.id, 'build_integrity'),
      code(queued.id, 'build_integrity'),
    ]) {
      expect(answer).toMatchObject({
        status: 404,
        data: API_EXAMPLES.getAiReport['404'].moduleRunNotFound,
      });
    }
    // The row is completed and nobody asked.
    expect(code(finished, 'build_integrity')).toMatchObject({
      status: 404,
      data: API_EXAMPLES.getAiReport['404'].reportNotFound,
    });
  });

  it('ends a report as failed or interrupted when the test asks for it', () => {
    const api = new MockApi({ empty: true });
    const runId = run(api);
    aiOn(api);
    api.aiReportPolls = 0;
    const target = path(runId, 'build_integrity', 'ai-report');
    api.aiReportOutcome = 'failed';
    api.handle(request('POST', target));
    expect(get(api, target).data).toMatchObject({
      status: 'failed',
      text: null,
      failure: { status: 'timeout', cause: 'total_timeout' },
    });
    api.aiReportOutcome = 'interrupted';
    api.handle(request('POST', target));
    expect(get(api, target).data.failure).toEqual({ status: 'interrupted', cause: null });
  });

  it('answers the three AI operations as an unknown path when they are not implemented, as the backend does before B9', () => {
    const api = new MockApi({ empty: true });
    const runId = run(api);
    aiOn(api);
    api.aiOperations = 'unimplemented';
    for (const [method, tail] of [
      ['GET', 'ai-report/preview'],
      ['POST', 'ai-report'],
      ['GET', 'ai-report'],
    ] as const) {
      const answer = api.handle(request(method, path(runId, 'build_integrity', tail)));
      expect(answer.status, `${method} ${tail}`).toBe(404);
      expect(body(answer)).toMatchObject({ code: 'resource.not_found' });
    }
  });

  it('forgets the result and the report of a run that is deleted', () => {
    const api = new MockApi({ empty: true });
    const runId = run(api);
    aiOn(api);
    api.aiReportPolls = 0;
    api.handle(request('POST', path(runId, 'build_integrity', 'ai-report')));
    expect(api.handle(request('DELETE', `/runs/${runId}`)).status).toBe(204);
    expect(api.aiReportOf(runId, 'build_integrity')).toBeUndefined();
    expect(get(api, path(runId, 'build_integrity', 'result')).status).toBe(404);
  });

  it('puts the planned results of a run it starts, with hasResult on the row and the counts of its own findings', () => {
    const api = new MockApi({ empty: true });
    const project = api.addProject('Aurora');
    api.runPlan = () => ({
      artifacts: 2,
      findings: [
        {
          moduleId: 'build_integrity',
          code: 'build_integrity.file_missing',
          severity: 'high',
          params: { fileGroup: 'audio' },
          location: { path: 'a.bin', line: null },
          evidence: { excerpt: null },
        } as never,
      ],
      outcome: 'completed',
      results: [
        {
          moduleId: 'build_integrity',
          document: API_EXAMPLES.getModuleResult['200'].brokenBuild.document,
        },
      ],
    });
    api.autoAdvance = false;
    const started = body(
      api.handle(
        json('POST', `/projects/${project.id}/runs`, {
          input: { kind: 'folder', path: '/home/dev/b' },
        }),
      ),
    ) as { id: string };
    for (let step = 0; step < 4; step++) api.advance(started.id);
    const finished = get(api, `/runs/${started.id}`).data;
    expect(finished.modules).toEqual([
      expect.objectContaining({ moduleId: 'core', findings: 0, hasResult: false }),
      expect.objectContaining({ moduleId: 'build_integrity', findings: 1, hasResult: true }),
    ]);
    expect(get(api, path(started.id, 'build_integrity', 'result')).status).toBe(200);
  });
});

describe('MockApi moduleIds and the Input Sequence module (API 0.4.0)', () => {
  const path = (runId: string, moduleId: string, tail: string): string =>
    `/runs/${runId}/modules/${moduleId}/${tail}`;
  const start = (api: MockApi, projectId: string, extra: Record<string, unknown>) =>
    api.handle(
      json('POST', `/projects/${projectId}/runs`, {
        input: { kind: 'folder', path: '/home/dev/recordings/racer' },
        ...extra,
      }),
    );
  const violations = (answer: ReturnType<MockApi['handle']>) =>
    (body(answer) as { params: { violations: unknown[] } }).params.violations;

  it('lists the module with its ten codes, and an AI report', () => {
    const api = new MockApi({ empty: true });
    const module = (
      get(api, '/modules').data.items as {
        id: string;
        findingCodes: string[];
        aiReport: boolean;
        state: string;
      }[]
    ).find((item) => item.id === 'input_sequence') as {
      findingCodes: string[];
      aiReport: boolean;
      state: string;
    };
    expect(module.state).toBe('ready');
    expect(module.aiReport).toBe(true);
    expect(module.findingCodes).toHaveLength(10);
  });

  it('accepts a list of modules and a run without it', () => {
    const api = new MockApi({ empty: true });
    const project = api.addProject('Aurora');
    expect(start(api, project.id, {}).status).toBe(202);
    expect(start(api, project.id, { moduleIds: ['input_sequence'] }).status).toBe(202);
    expect(
      start(api, project.id, { moduleIds: ['build_integrity', 'input_sequence'] }).status,
    ).toBe(202);
  });

  it.each([
    [
      null,
      [{ field: '/moduleIds', code: 'validation.invalid_type', params: { expected: 'array' } }],
    ],
    [
      'input_sequence',
      [{ field: '/moduleIds', code: 'validation.invalid_type', params: { expected: 'array' } }],
    ],
    [[], [{ field: '/moduleIds', code: 'validation.empty', params: {} }]],
    [
      Array.from({ length: 33 }, (_, i) => `m${i}`),
      [{ field: '/moduleIds', code: 'validation.too_long', params: { max: 32 } }],
    ],
    [
      [7],
      [{ field: '/moduleIds/0', code: 'validation.invalid_type', params: { expected: 'string' } }],
    ],
    [['core'], [{ field: '/moduleIds/0', code: 'validation.invalid_value', params: {} }]],
    [['Input_Sequence'], [{ field: '/moduleIds/0', code: 'validation.invalid_value', params: {} }]],
    [['no_such_module'], [{ field: '/moduleIds/0', code: 'validation.invalid_value', params: {} }]],
    [
      ['input_sequence', 'input_sequence'],
      [{ field: '/moduleIds/1', code: 'validation.invalid_value', params: {} }],
    ],
  ])('refuses moduleIds %j with the violations of the contract', (moduleIds, expected) => {
    const api = new MockApi({ empty: true });
    const project = api.addProject('Aurora');
    const answer = start(api, project.id, { moduleIds });
    expect(answer.status).toBe(400);
    expect(violations(answer)).toEqual(expected);
  });

  it('lists the violations in the order of the real parser: input kind, input path, unknown input members, moduleIds, unknown body members', () => {
    const api = new MockApi({ empty: true });
    const project = api.addProject('Aurora');
    const answer = api.handle(
      json('POST', `/projects/${project.id}/runs`, {
        extra: 1,
        moduleIds: ['nope'],
        input: { odd: true, path: 'relative', kind: 'tape' },
      }),
    );
    expect(answer.status).toBe(400);
    expect((violations(answer) as { field: string }[]).map((entry) => entry.field)).toEqual([
      '/input/kind',
      '/input/path',
      '/input/odd',
      '/moduleIds/0',
      '/extra',
    ]);
  });

  it('gives a module that was not named a skipped row with no finding and no result, and keeps the named one', () => {
    const api = new MockApi({ empty: true });
    const project = api.addProject('Aurora');
    api.runPlan = () => ({
      artifacts: 3,
      findings: [
        {
          moduleId: 'build_integrity',
          code: 'build_integrity.manifest_missing',
          severity: 'high',
          params: {},
          location: { path: null, line: null },
          evidence: { excerpt: null },
        } as never,
      ],
      outcome: 'completed',
      results: [
        { moduleId: 'build_integrity', document: { anything: true } },
        {
          moduleId: 'input_sequence',
          schema: 'input_sequence.summary/1',
          document: structureOnly(),
        },
      ],
    });
    api.autoAdvance = false;
    const started = body(start(api, project.id, { moduleIds: ['input_sequence'] })) as {
      id: string;
    };
    for (let step = 0; step < 4; step++) api.advance(started.id);
    const run = get(api, `/runs/${started.id}`).data;
    expect(run.modules).toEqual([
      expect.objectContaining({ moduleId: 'core', status: 'completed' }),
      expect.objectContaining({ moduleId: 'input_sequence', status: 'completed', hasResult: true }),
      expect.objectContaining({
        moduleId: 'audio_cues',
        status: 'skipped',
        findings: 0,
        hasResult: false,
      }),
      expect.objectContaining({
        moduleId: 'build_integrity',
        status: 'skipped',
        findings: 0,
        hasResult: false,
      }),
      expect.objectContaining({
        moduleId: 'layout_stress',
        status: 'skipped',
        findings: 0,
        hasResult: false,
      }),
      expect.objectContaining({
        moduleId: 'performance_budget',
        status: 'skipped',
        findings: 0,
        hasResult: false,
      }),
      expect.objectContaining({
        moduleId: 'session_stability',
        status: 'skipped',
        findings: 0,
        hasResult: false,
      }),
      expect.objectContaining({
        moduleId: 'ui_contrast',
        status: 'skipped',
        findings: 0,
        hasResult: false,
      }),
    ]);
    expect(get(api, `/runs/${started.id}/findings`).data.total).toBe(0);
    expect(get(api, path(started.id, 'build_integrity', 'result')).status).toBe(404);
    expect(get(api, path(started.id, 'input_sequence', 'result')).data.schema).toBe(
      'input_sequence.summary/1',
    );
    // A module that was named and has nothing to judge keeps a skipped row too.
    const empty = body(
      start(api, project.id, { moduleIds: ['build_integrity', 'input_sequence'] }),
    ) as {
      id: string;
    };
    api.runPlan = () => ({ artifacts: 1, findings: [], outcome: 'completed' });
    for (let step = 0; step < 4; step++) api.advance(empty.id);
    expect(
      (get(api, `/runs/${empty.id}`).data.modules as { moduleId: string; status: string }[]).filter(
        (row) => row.status === 'skipped',
      ),
    ).toHaveLength(7);
  });

  it('names the instruction of the module in the AI report and its preview', () => {
    const api = new MockApi({ empty: true });
    const project = api.addProject('Aurora');
    const added = api.addRun(project.id, {});
    api.setModuleResult(added.id, 'input_sequence', structureOnly(), 'input_sequence.summary/1');
    api.settings = structuredClone(API_EXAMPLES.getSettings['200'].aiEnabled) as never;
    api.aiReportPolls = 0;
    const target = path(added.id, 'input_sequence', 'ai-report');
    expect(get(api, `${target}/preview`).data.instructionId).toBe('input_sequence.report/1');
    const started = api.handle(request('POST', target));
    expect(started.status).toBe(202);
    expect(body(started)).toMatchObject({
      moduleId: 'input_sequence',
      instructionId: 'input_sequence.report/1',
    });
    expect(get(api, target).data).toMatchObject({
      status: 'ready',
      instructionId: 'input_sequence.report/1',
    });
    api.aiReportOutcome = 'failed';
    api.handle(request('POST', target));
    expect(get(api, target).data).toMatchObject({
      status: 'failed',
      instructionId: 'input_sequence.report/1',
    });
  });
});
