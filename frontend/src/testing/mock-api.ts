// The mocked backend of the frontend lane (F1, extended by F2): answers the endpoints of docs/api.openapi.yaml.
// Error answers are the examples of that file (src/testing/generated/api-examples.ts is generated from it) and
// the data of a fresh instance is built from its examples, so tests never depend on a real backend and never
// invent an answer the contract does not show. The behavior follows docs/api.md 0.3.0: ids, paging, sorting,
// filters, the run lifecycle (a request for an active run moves it one step: queued, ingesting, analyzing, done),
// project and run deletion with 409, and the settings rules (a new base URL clears the key).
// Framework free on purpose: unit and component tests use it as a `fetch`, Playwright tests as a route handler.
import type {
  AiReport,
  AiReportPreview,
  Artifact,
  Finding,
  Module,
  Project,
  Run,
  RunModule,
  Severity,
} from '../app/api/models';
import { API_EXAMPLES } from './generated/api-examples';

export interface MockRequest {
  readonly method: string;
  /** Path under the API base, e.g. `/settings`. */
  readonly path: string;
  /** The query string without the leading `?`. */
  readonly query?: string;
  readonly headers: Readonly<Record<string, string>>;
  readonly body: string;
}

export interface MockResponse {
  readonly status: number;
  readonly headers: Readonly<Record<string, string>>;
  readonly body: string;
}

type Operation = keyof typeof API_EXAMPLES;
type Answer = { status: number; body: unknown; headers?: Record<string, string> };
type Violation = { field: string; code: string; params: Record<string, unknown> };

interface Forced {
  readonly operation: Operation;
  readonly status: string;
  readonly example: string;
}

const clone = <T>(value: T): T => JSON.parse(JSON.stringify(value)) as T;

const LANGUAGE_TAG = /^[a-z]{2,3}(-[A-Za-z0-9]{2,8})*$/;
/** The members `PATCH /settings` defines (docs/api.md): any other is `validation.unknown_field`, at most 20 (0.2.3). */
const SETTINGS_MEMBERS = ['language', 'ai'];
const AI_MEMBERS = ['enabled', 'baseUrl', 'model', 'apiKey'];
const MAX_UNKNOWN_FIELD_VIOLATIONS = 20;
const MAX_FIELD_ECHO = 128;
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const MODULE_ID = /^[a-z][a-z0-9_]{0,39}$/;
const CODE = /^[a-z][a-z0-9_]*(\.[a-z][a-z0-9_]*){1,2}$/;
const INTEGER = /^-?\d+$/;
const SEVERITIES: readonly Severity[] = ['critical', 'high', 'medium', 'low', 'info'];
const FORBIDDEN_NAME_CHARACTERS =
  /[\p{Cc}\p{Zl}\p{Zp}\p{Cs}\p{Co}\u{061C}\u{200E}\u{200F}\u{202A}-\u{202E}\u{2066}-\u{2069}]/u;

/** The five severities, most severe first. */
const severityRank = (severity: string): number => {
  const index = SEVERITIES.indexOf(severity as Severity);
  return index < 0 ? SEVERITIES.length : index;
};

const compare = (a: string, b: string): number => (a < b ? -1 : a > b ? 1 : 0);

const example = (operation: Operation, status: string, name: string): unknown => {
  const byStatus = API_EXAMPLES[operation] as Record<string, Record<string, unknown> | undefined>;
  const body = byStatus[status]?.[name];
  if (body === undefined)
    throw new Error(`The contract has no example ${operation} ${status} ${name}`);
  return clone(body);
};

/** What the modules find in a run, as the mock will store it when the run reaches its end. */
export type PlannedFinding = Omit<Finding, 'id' | 'runId'>;

/** A result document that a module puts for a run (`GET /runs/{runId}/modules/{moduleId}/result`). */
export interface PlannedResult {
  readonly moduleId: string;
  readonly version?: string;
  readonly schema?: string;
  readonly document: unknown;
}

export interface RunPlan {
  /** Files the ingestion reads. */
  readonly artifacts: number;
  readonly findings: readonly PlannedFinding[];
  readonly outcome: 'completed' | 'failed';
  /** The modules besides `core` that take part and put a result; their rows end `completed` with `hasResult`. */
  readonly results?: readonly PlannedResult[];
}

/** What a path is on the machine of the (fake) backend; see `MockApi.fileSystem`. */
export type FileSystemEntry = 'folder' | 'zip' | 'file' | 'other' | 'unreadable' | 'bad_zip';

const NO_FINDINGS: RunPlan = { artifacts: 12, findings: [], outcome: 'completed' };
const EMPTY_SEVERITIES = { critical: 0, high: 0, medium: 0, low: 0, info: 0 };

/** The findings of one example of `listFindings` (`page`, `filesLimitExceeded`, ...), for tests that need real data. */
export function exampleFindings(name: string): Finding[] {
  return (example('listFindings', '200', name) as { items: Finding[] }).items;
}

export interface MockApiOptions {
  /** No projects at all (the default is the data of the contract's examples). */
  readonly empty?: boolean;
}

/**
 * A stateful fake of the backend. Settings, projects, runs and their findings persist between calls;
 * `health` selects the `/health` example; `forceNext` makes the next call of an operation answer with any
 * example of the contract (for instance a 500 `internal` for `updateSettings`).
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
  /** A request for an active run moves it one step (default). Off: only `advance` does. */
  autoAdvance = true;
  /** What a run that starts will find. */
  runPlan: (run: Run) => RunPlan = () => NO_FINDINGS;
  /**
   * The files and folders of the (fake) backend machine, by absolute path. `undefined` (default): every
   * path that follows the grammar is accepted. Set: a path that is not listed is `input.not_found`.
   */
  fileSystem: Record<string, FileSystemEntry> | undefined;
  modules: Module[] = (example('listModules', '200', 'builtIn') as { items: Module[] }).items;
  /**
   * `unimplemented`: the three AI operations answer as an unknown path (404 `resource.not_found`), as the real
   * backend does until B9 (docs/api.md 0.3.0).
   */
  aiOperations: 'available' | 'unimplemented' = 'available';
  /** How many reads of a `pending` AI report still answer `pending` before it ends. */
  aiReportPolls = 2;
  /** How a requested AI report ends. */
  aiReportOutcome: 'ready' | 'failed' | 'interrupted' = 'ready';
  /** The text of a report that ends `ready`. */
  aiReportText = 'The build is missing two files of the audio group.\nCheck the manifest first.';

  private readonly forced: Forced[] = [];
  /** The `moduleIds` that a run was started with (absent: every module). */
  private readonly runModuleIds = new Map<string, readonly string[]>();
  private readonly results = new Map<string, { schema: string; document: unknown }>();
  private readonly reports = new Map<string, { report: AiReport; remaining: number }>();
  private readonly projects = new Map<string, Pick<Project, 'id' | 'name' | 'createdAt'>>();
  private readonly runs = new Map<string, Run>();
  private readonly findings = new Map<string, Finding[]>();
  private readonly artifacts = new Map<string, Artifact[]>();
  private sequence = 0;

  constructor(options: MockApiOptions = {}) {
    if (options.empty !== true) this.seed();
  }

  forceNext(operation: Operation, status: string, example: string): void {
    this.forced.push({ operation, status, example });
  }

  // ------------------------------------------------------------------ data

  /** The projects as the API shows them (newest first). */
  allProjects(): Project[] {
    return [...this.projects.values()]
      .map((project) => this.view(project))
      .sort((a, b) => compare(b.createdAt, a.createdAt) || compare(b.id, a.id));
  }

  project(id: string): Project | undefined {
    const stored = this.projects.get(id);
    return stored && this.view(stored);
  }

  run(id: string): Run | undefined {
    const run = this.runs.get(id);
    return run && clone(run);
  }

  findingsOf(runId: string): Finding[] {
    return clone(this.findings.get(runId) ?? []);
  }

  addProject(name: string, createdAt: string = this.timestamp()): Project {
    const project = { id: this.nextId(), name, createdAt };
    this.projects.set(project.id, project);
    return this.view(project);
  }

  /** A run in any state, with the counts of its findings and artifacts derived from what is given. */
  addRun(
    projectId: string,
    init: Partial<Omit<Run, 'projectId' | 'summary'>> & {
      findings?: readonly PlannedFinding[];
      artifacts?: number | readonly Artifact[];
    } = {},
  ): Run {
    const { findings = [], artifacts, ...fields } = init;
    const id = fields.id ?? this.nextId();
    const files =
      typeof artifacts === 'number' || artifacts === undefined
        ? this.generatedArtifacts(artifacts ?? 0)
        : clone([...artifacts]);
    const stored = findings.map((finding): Finding => ({
      ...clone(finding),
      id: this.nextId(),
      runId: id,
    }));
    const run: Run = {
      projectId,
      status: 'completed',
      phase: null,
      input: { kind: 'folder', path: '/home/dev/builds/starfall-0.3.2' },
      engine: 'generic',
      createdAt: this.timestamp(),
      startedAt: this.timestamp(),
      finishedAt: this.timestamp(),
      modules: [
        {
          moduleId: 'core',
          version: '0.1.0',
          status: 'completed',
          findings: stored.length,
          hasResult: false,
        },
      ],
      ...clone(fields),
      id,
      summary: this.summaryOf(files.length, stored),
    };
    this.runs.set(id, run);
    this.findings.set(id, stored);
    this.artifacts.set(id, files);
    return clone(run);
  }

  /** Replaces the findings of a run (their run id and ids are set here) and the counts that follow from them. */
  setFindings(runId: string, findings: readonly (PlannedFinding | Finding)[]): void {
    const run = this.runs.get(runId);
    if (!run) throw new Error(`No run ${runId}`);
    const stored = findings.map((finding): Finding => ({
      ...clone(finding),
      id: 'id' in finding ? finding.id : this.nextId(),
      runId,
    }));
    this.findings.set(runId, stored);
    run.summary = this.summaryOf(run.summary.artifacts, stored);
    const core = run.modules.find((module) => module.moduleId === 'core');
    if (core) core.findings = stored.length;
  }

  setArtifacts(runId: string, artifacts: readonly Artifact[]): void {
    const run = this.runs.get(runId);
    if (!run) throw new Error(`No run ${runId}`);
    this.artifacts.set(runId, clone([...artifacts]));
    run.summary = { ...run.summary, artifacts: artifacts.length };
  }

  /** Moves a `queued` or `running` run one step; a terminal run does not change. */
  advance(runId: string): void {
    const run = this.runs.get(runId);
    if (!run) return;
    const plan = this.runPlan(clone(run));
    if (run.status === 'queued') {
      run.status = 'running';
      run.phase = 'ingesting';
      run.startedAt = this.timestamp();
      run.modules = [
        { moduleId: 'core', version: '0.1.0', status: 'running', findings: 0, hasResult: false },
      ];
      run.summary = { ...run.summary, artifacts: Math.floor(plan.artifacts / 2) };
    } else if (run.status === 'running' && run.phase === 'ingesting') {
      run.phase = 'analyzing';
      run.engine = 'generic';
      run.summary = { ...run.summary, artifacts: plan.artifacts };
    } else if (run.status === 'running') {
      const failed = plan.outcome === 'failed';
      // `moduleIds`: a module that was not named is not run (a row `skipped`, no finding, no result).
      const chosen = this.runModuleIds.get(runId);
      const takes = (moduleId: string): boolean =>
        chosen === undefined || moduleId === 'core' || chosen.includes(moduleId);
      const planned = plan.findings.filter((finding) => takes(finding.moduleId));
      const resultsPlanned = (plan.results ?? []).filter((result) => takes(result.moduleId));
      if (failed && !planned.some((finding) => finding.code === 'core.run_failed')) {
        planned.push({
          moduleId: 'core',
          code: 'core.run_failed',
          severity: 'critical',
          params: { cause: 'internal' },
          location: { path: null, line: null },
          evidence: { excerpt: null },
        });
      }
      const stored = planned.map((finding): Finding => ({
        ...clone(finding),
        id: this.nextId(),
        runId,
      }));
      this.findings.set(runId, stored);
      this.artifacts.set(runId, this.generatedArtifacts(plan.artifacts));
      run.status = plan.outcome;
      run.phase = null;
      run.finishedAt = this.timestamp();
      run.summary = this.summaryOf(plan.artifacts, stored);
      const others = resultsPlanned.map((result): RunModule => ({
        moduleId: result.moduleId,
        version: result.version ?? '0.1.0',
        status: 'completed',
        findings: stored.filter((finding) => finding.moduleId === result.moduleId).length,
        hasResult: true,
      }));
      const skipped =
        chosen === undefined
          ? []
          : this.modules
              .filter(
                (module) =>
                  module.id !== 'core' && !others.some((row) => row.moduleId === module.id),
              )
              .map((module): RunModule => ({
                moduleId: module.id,
                version: module.version,
                status: 'skipped',
                findings: 0,
                hasResult: false,
              }));
      run.modules = [
        {
          moduleId: 'core',
          version: '0.1.0',
          status: failed ? 'failed' : 'completed',
          findings: stored.length - others.reduce((sum, row) => sum + row.findings, 0),
          hasResult: false,
        },
        ...others,
        ...skipped,
      ];
      for (const result of resultsPlanned) {
        this.results.set(`${runId}/${result.moduleId}`, {
          schema: result.schema ?? 'build_integrity.summary/1',
          document: clone(result.document),
        });
      }
    }
  }

  /**
   * Gives a finished run the result document of a module (its row ends `completed` with `hasResult`), the way a
   * run that was planned with `RunPlan.results` ends.
   */
  setModuleResult(
    runId: string,
    moduleId: string,
    document: unknown,
    schema = 'build_integrity.summary/1',
  ): void {
    const run = this.runs.get(runId);
    if (!run) throw new Error(`No run ${runId}`);
    this.results.set(`${runId}/${moduleId}`, { schema, document: clone(document) });
    const findings = (this.findings.get(runId) ?? []).filter(
      (finding) => finding.moduleId === moduleId,
    ).length;
    const row = run.modules.find((module) => module.moduleId === moduleId);
    if (row) Object.assign(row, { status: 'completed', hasResult: true, findings });
    else
      run.modules.push({
        moduleId,
        version: '0.1.0',
        status: 'completed',
        findings,
        hasResult: true,
      });
  }

  /** The AI report of a run and module as the mock holds it, for tests. */
  aiReportOf(runId: string, moduleId: string): AiReport | undefined {
    const held = this.reports.get(`${runId}/${moduleId}`);
    return held && clone(held.report);
  }

  // ------------------------------------------------------------------ requests

  handle(request: MockRequest): MockResponse {
    this.requests.push(request);
    const answer = this.route(request);
    return {
      status: answer.status,
      headers: {
        ...(answer.status === 204 ? {} : { 'Content-Type': 'application/json' }),
        'Cache-Control': 'no-store',
        ...answer.headers,
      },
      body: answer.status === 204 ? '' : JSON.stringify(answer.body),
    };
  }

  private route(request: MockRequest): Answer {
    const authorization = request.headers['authorization'];
    if (this.requireToken !== undefined) {
      if (authorization === undefined)
        return this.example('getHealth', '401', 'tokenMissing', this.challenge());
      if (authorization !== `Bearer ${this.requireToken}`) {
        return this.example('getHealth', '401', 'tokenInvalid', this.challenge());
      }
    }
    const match = this.match(request);
    if (match.kind === 'none') return this.example('getHealth', '404', 'notFound');
    if (match.kind === 'method') return this.notAllowed(match.allow);
    const forced = this.forced.findIndex((entry) => entry.operation === match.operation);
    if (forced >= 0) {
      const [entry] = this.forced.splice(forced, 1);
      return this.example(entry!.operation, entry!.status, entry!.example);
    }
    const query = new URLSearchParams(request.query ?? '');
    const { operation, id, ids } = match;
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
        return this.patchSettings(request);
      case 'listProjects':
        return this.listProjects(query);
      case 'createProject':
        return this.createProject(request);
      case 'getProject': {
        const project = this.project(id);
        return project
          ? { status: 200, body: project }
          : this.example('getProject', '404', 'projectNotFound');
      }
      case 'deleteProject':
        return this.deleteProject(id);
      case 'listRuns':
        return this.listRuns(id, query);
      case 'startRun':
        return this.startRun(id, request);
      case 'getRun': {
        if (!this.runs.has(id)) return this.example('getRun', '404', 'runNotFound');
        if (this.autoAdvance) this.advance(id);
        return { status: 200, body: this.run(id) };
      }
      case 'deleteRun':
        return this.deleteRun(id);
      case 'listFindings':
        return this.listFindings(id, query);
      case 'listArtifacts':
        return this.listArtifacts(id, query);
      case 'listModules':
        return { status: 200, body: { items: clone(this.modules) } };
      case 'getModuleResult':
        return this.getModuleResult(ids[0] ?? '', ids[1] ?? '');
      case 'getAiReportPreview':
        return this.aiOperations === 'unimplemented'
          ? this.example('getHealth', '404', 'notFound')
          : this.getAiReportPreview(ids[0] ?? '', ids[1] ?? '');
      case 'requestAiReport':
        return this.aiOperations === 'unimplemented'
          ? this.example('getHealth', '404', 'notFound')
          : this.requestAiReport(ids[0] ?? '', ids[1] ?? '', request);
      case 'getAiReport':
        return this.aiOperations === 'unimplemented'
          ? this.example('getHealth', '404', 'notFound')
          : this.getAiReport(ids[0] ?? '', ids[1] ?? '');
      default:
        return this.example('getHealth', '404', 'notFound');
    }
  }

  private match(
    request: MockRequest,
  ):
    | { kind: 'operation'; operation: Operation; id: string; ids: readonly string[] }
    | { kind: 'method'; allow: readonly string[] }
    | { kind: 'none' } {
    const table: readonly {
      pattern: RegExp;
      methods: Readonly<Record<string, Operation>>;
    }[] = [
      { pattern: /^\/health$/, methods: { GET: 'getHealth' } },
      { pattern: /^\/version$/, methods: { GET: 'getVersion' } },
      { pattern: /^\/settings$/, methods: { GET: 'getSettings', PATCH: 'updateSettings' } },
      { pattern: /^\/projects$/, methods: { GET: 'listProjects', POST: 'createProject' } },
      {
        pattern: /^\/projects\/([^/]+)$/,
        methods: { GET: 'getProject', DELETE: 'deleteProject' },
      },
      {
        pattern: /^\/projects\/([^/]+)\/runs$/,
        methods: { GET: 'listRuns', POST: 'startRun' },
      },
      { pattern: /^\/runs\/([^/]+)$/, methods: { GET: 'getRun', DELETE: 'deleteRun' } },
      { pattern: /^\/runs\/([^/]+)\/findings$/, methods: { GET: 'listFindings' } },
      { pattern: /^\/runs\/([^/]+)\/artifacts$/, methods: { GET: 'listArtifacts' } },
      { pattern: /^\/modules$/, methods: { GET: 'listModules' } },
      {
        pattern: /^\/runs\/([^/]+)\/modules\/([^/]+)\/result$/,
        methods: { GET: 'getModuleResult' },
      },
      {
        pattern: /^\/runs\/([^/]+)\/modules\/([^/]+)\/ai-report\/preview$/,
        methods: { GET: 'getAiReportPreview' },
      },
      {
        pattern: /^\/runs\/([^/]+)\/modules\/([^/]+)\/ai-report$/,
        methods: { GET: 'getAiReport', POST: 'requestAiReport' },
      },
    ];
    for (const { pattern, methods } of table) {
      const found = pattern.exec(request.path);
      if (!found) continue;
      const operation = methods[request.method];
      if (operation === undefined) return { kind: 'method', allow: Object.keys(methods) };
      const ids = found.slice(1).map((part) => decodeURIComponent(part));
      return { kind: 'operation', operation, id: ids[0] ?? '', ids };
    }
    return { kind: 'none' };
  }

  private notAllowed(allow: readonly string[]): Answer {
    const name =
      allow.length === 1
        ? 'readOnlyPath'
        : allow.join() === 'GET,PATCH'
          ? 'settingsPath'
          : allow.join() === 'GET,POST'
            ? 'collectionPath'
            : 'itemPath';
    return this.example('getHealth', '405', name, { Allow: allow.join(', ') });
  }

  // ------------------------------------------------------------------ settings

  /** `PATCH /settings`: media type, JSON, the rules of the contract, then the merge. */
  private patchSettings(request: MockRequest): Answer {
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
    const ai = typeof patch.ai === 'object' && patch.ai !== null ? patch.ai : {};
    // Members the contract does not define, body members first and then those of `ai`, at most 20 (0.2.3).
    const echo = (name: string): string => [...name].slice(0, MAX_FIELD_ECHO).join('');
    const violations: Violation[] = [
      ...Object.keys(patch)
        .filter((name) => !SETTINGS_MEMBERS.includes(name))
        .map((name) => `/${echo(name)}`),
      ...Object.keys(ai)
        .filter((name) => !AI_MEMBERS.includes(name))
        .map((name) => `/ai/${echo(name)}`),
    ]
      .slice(0, MAX_UNKNOWN_FIELD_VIOLATIONS)
      .map((field) => violation(field, 'validation.unknown_field'));
    if (typeof patch.language === 'string' && !LANGUAGE_TAG.test(patch.language)) {
      violations.push(violation('/language', 'validation.invalid_language'));
    }
    for (const field of ['baseUrl', 'model', 'apiKey'] as const) {
      const value = ai[field];
      if (value === '') violations.push(violation(`/ai/${field}`, 'validation.empty'));
      else if (field === 'baseUrl' && typeof value === 'string') {
        const problem = baseUrlProblem(value);
        if (problem) violations.push(violation('/ai/baseUrl', problem));
      } else if (field === 'apiKey' && typeof value === 'string' && /[^!-~]/.test(value)) {
        violations.push(violation('/ai/apiKey', 'validation.invalid_characters'));
      }
    }
    if (violations.length > 0) return failed(violations);

    const next = clone(this.settings);
    if (typeof patch.language === 'string') next.language = patch.language;
    const keyWasConfigured = next.ai['apiKeyConfigured'] === true;
    let keyConfigured = keyWasConfigured;
    if ('baseUrl' in ai && (ai['baseUrl'] ?? null) !== (next.ai['baseUrl'] ?? null)) {
      keyConfigured = false; // a new address clears the stored key (docs/api.md, decision 40)
    }
    for (const field of ['enabled', 'baseUrl', 'model'] as const)
      if (field in ai) next.ai[field] = ai[field];
    if ('apiKey' in ai) keyConfigured = ai['apiKey'] !== null; // write-only: the key itself is never kept
    next.ai['apiKeyConfigured'] = keyConfigured;

    if (next.ai['enabled'] === true) {
      const missing = [
        next.ai['baseUrl'] ? undefined : 'baseUrl',
        next.ai['model'] ? undefined : 'model',
        keyConfigured ? undefined : 'apiKey',
      ].filter((name) => name !== undefined);
      if (missing.length > 0)
        return failed([violation('/ai/enabled', 'settings.ai_incomplete', { missing })]);
    }
    this.settings = next;
    return { status: 200, body: clone(this.settings) };
  }

  // ------------------------------------------------------------------ projects

  private listProjects(query: URLSearchParams): Answer {
    const parsed = this.listQuery(
      query,
      ['name', '-name', 'createdAt', '-createdAt'],
      '-createdAt',
    );
    if ('answer' in parsed) return parsed.answer;
    const sign = parsed.sort.startsWith('-') ? -1 : 1;
    const key = parsed.sort.replace(/^-/, '') as 'name' | 'createdAt';
    const items = this.allProjects().sort(
      (a, b) => sign * compare(a[key], b[key]) || compare(a.id, b.id),
    );
    return { status: 200, body: page(items, parsed) };
  }

  private createProject(request: MockRequest): Answer {
    const body = this.jsonBody(request, 'createProject', 'unsupportedMediaTypeJson');
    if ('answer' in body) return body.answer;
    if (typeof body.value !== 'object' || body.value === null || Array.isArray(body.value)) {
      return this.example('createProject', '400', 'bodyNotObject');
    }
    const fields = body.value as Record<string, unknown>;
    const violations: Violation[] = Object.keys(fields)
      .filter((name) => name !== 'name')
      .map((name) => violation(`/${name}`, 'validation.unknown_field'));
    const raw = fields['name'];
    if (raw === undefined) violations.push(violation('/name', 'validation.required'));
    else if (typeof raw !== 'string')
      violations.push(violation('/name', 'validation.invalid_type', { expected: 'string' }));
    else {
      const name = raw.trim();
      if (name === '') violations.push(violation('/name', 'validation.empty'));
      else if ([...name].length > 120)
        violations.push(violation('/name', 'validation.too_long', { max: 120 }));
      else if (FORBIDDEN_NAME_CHARACTERS.test(name))
        violations.push(violation('/name', 'validation.invalid_characters'));
    }
    if (violations.length > 0) return failed(violations);
    return { status: 201, body: this.addProject((raw as string).trim()) };
  }

  private deleteProject(id: string): Answer {
    if (!this.projects.has(id)) return this.example('getProject', '404', 'projectNotFound');
    const owned = [...this.runs.values()].filter((run) => run.projectId === id);
    if (owned.some((run) => run.status === 'running'))
      return this.example('deleteProject', '409', 'runInProgress');
    for (const run of owned) this.removeRun(run.id);
    this.projects.delete(id);
    return { status: 204, body: undefined };
  }

  // ------------------------------------------------------------------ runs

  private listRuns(projectId: string, query: URLSearchParams): Answer {
    const parsed = this.listQuery(query, [], undefined);
    if ('answer' in parsed) return parsed.answer;
    if (!this.projects.has(projectId)) return this.example('listRuns', '404', 'projectNotFound');
    const items = [...this.runs.values()]
      .filter((run) => run.projectId === projectId)
      .sort((a, b) => compare(b.createdAt, a.createdAt) || compare(b.id, a.id));
    const shown = page(items, parsed);
    if (this.autoAdvance) for (const run of shown.items) this.advance(run.id);
    return { status: 200, body: clone(shown) };
  }

  private startRun(projectId: string, request: MockRequest): Answer {
    const body = this.jsonBody(request, 'startRun', 'unsupportedMediaTypeJson');
    if ('answer' in body) return body.answer;
    if (typeof body.value !== 'object' || body.value === null || Array.isArray(body.value)) {
      return failed([violation('', 'validation.invalid_type', { expected: 'object' })]);
    }
    const fields = body.value as Record<string, unknown>;
    // The order of the real `StartRun.parse`: /input/kind, /input/path, the unknown /input members, /moduleIds,
    // then the unknown members of the body.
    const violations: Violation[] = [];
    let moduleIds: readonly string[] | undefined;
    const input = fields['input'];
    let kind: string | undefined;
    let path: string | undefined;
    if (input === undefined) violations.push(violation('/input', 'validation.required'));
    else if (typeof input !== 'object' || input === null || Array.isArray(input))
      violations.push(violation('/input', 'validation.invalid_type', { expected: 'object' }));
    else {
      const members = input as Record<string, unknown>;
      const rawKind = members['kind'];
      if (rawKind === undefined) violations.push(violation('/input/kind', 'validation.required'));
      else if (typeof rawKind !== 'string')
        violations.push(
          violation('/input/kind', 'validation.invalid_type', { expected: 'string' }),
        );
      else if (rawKind !== 'folder' && rawKind !== 'zip')
        violations.push(violation('/input/kind', 'validation.invalid_value'));
      else kind = rawKind;
      const rawPath = members['path'];
      if (rawPath === undefined) violations.push(violation('/input/path', 'validation.required'));
      else if (typeof rawPath !== 'string')
        violations.push(
          violation('/input/path', 'validation.invalid_type', { expected: 'string' }),
        );
      else if (rawPath === '') violations.push(violation('/input/path', 'validation.empty'));
      else if ([...rawPath].length > 4096)
        violations.push(violation('/input/path', 'validation.too_long', { max: 4096 }));
      else if (!isAbsolutePath(rawPath))
        violations.push(violation('/input/path', 'validation.invalid_path'));
      else path = rawPath;
      for (const name of Object.keys(members).filter((n) => n !== 'kind' && n !== 'path'))
        violations.push(violation(`/input/${name}`, 'validation.unknown_field'));
    }
    if ('moduleIds' in fields) {
      const checked = this.checkModuleIds(fields['moduleIds']);
      violations.push(...checked.violations);
      moduleIds = checked.ids;
    }
    for (const name of Object.keys(fields).filter((n) => n !== 'input' && n !== 'moduleIds'))
      violations.push(violation(`/${name}`, 'validation.unknown_field'));
    if (violations.length > 0) return failed(violations);
    if (!this.projects.has(projectId)) return this.example('startRun', '404', 'projectNotFound');
    const refusal = this.checkInput(kind as string, path as string);
    if (refusal) return refusal;
    const run = this.addRun(projectId, {
      status: 'queued',
      phase: null,
      input: { kind: kind as 'folder' | 'zip', path: path as string },
      engine: null,
      startedAt: null,
      finishedAt: null,
      modules: [],
      createdAt: this.timestamp(),
    });
    if (moduleIds !== undefined) this.runModuleIds.set(run.id, moduleIds);
    return { status: 202, body: run };
  }

  /**
   * `moduleIds` of `POST .../runs` (docs/api.md 0.4.0): 1 to 32 distinct module ids that the backend has, never
   * `core`; the violations use the codes that exist (`validation.invalid_type` with `expected` `array` or `string`,
   * `validation.empty`, `validation.too_long` with `max` 32, `validation.invalid_value` at `/moduleIds/<i>`).
   */
  private checkModuleIds(value: unknown): { violations: Violation[]; ids: readonly string[] } {
    const problems: Violation[] = [];
    if (!Array.isArray(value)) {
      return {
        violations: [violation('/moduleIds', 'validation.invalid_type', { expected: 'array' })],
        ids: [],
      };
    }
    if (value.length === 0)
      return { violations: [violation('/moduleIds', 'validation.empty')], ids: [] };
    if (value.length > 32) {
      return {
        violations: [violation('/moduleIds', 'validation.too_long', { max: 32 })],
        ids: [],
      };
    }
    const known = new Set(this.modules.map((module) => module.id));
    const seen = new Set<string>();
    const ids: string[] = [];
    value.forEach((item: unknown, index) => {
      const field = `/moduleIds/${index}`;
      if (typeof item !== 'string') {
        problems.push(violation(field, 'validation.invalid_type', { expected: 'string' }));
      } else if (!MODULE_ID.test(item) || item === 'core' || !known.has(item) || seen.has(item)) {
        problems.push(violation(field, 'validation.invalid_value'));
      } else {
        seen.add(item);
        ids.push(item);
      }
    });
    return { violations: problems, ids };
  }

  private checkInput(kind: string, path: string): Answer | undefined {
    if (this.fileSystem === undefined) return undefined;
    const entry = this.fileSystem[path];
    if (entry === undefined) return this.example('startRun', '422', 'notFound');
    if (entry === 'unreadable') return this.example('startRun', '422', 'notReadable');
    const actual = entry === 'zip' || entry === 'bad_zip' ? 'file' : entry;
    const wanted = kind === 'folder' ? 'folder' : 'file';
    if (actual !== wanted) {
      return { status: 422, body: { code: 'input.kind_mismatch', params: { actualKind: actual } } };
    }
    if (kind === 'zip' && entry === 'bad_zip')
      return this.example('startRun', '422', 'archiveUnreadable');
    return undefined;
  }

  private deleteRun(id: string): Answer {
    const run = this.runs.get(id);
    if (!run) return this.example('deleteRun', '404', 'runNotFound');
    if (run.status === 'running') return this.example('deleteRun', '409', 'runInProgress');
    this.removeRun(id);
    return { status: 204, body: undefined };
  }

  private listFindings(runId: string, query: URLSearchParams): Answer {
    const parsed = this.listQuery(
      query,
      ['-severity', 'severity', 'code', '-code', 'path', '-path'],
      '-severity',
      { severity: true, moduleId: true, code: true, pathPrefix: true },
    );
    if ('answer' in parsed) return parsed.answer;
    if (!this.runs.has(runId)) return this.example('listFindings', '404', 'runNotFound');
    const filters = parsed.filters;
    const sign = parsed.sort.startsWith('-') ? -1 : 1;
    const byDefault = (a: Finding, b: Finding): number =>
      compare(a.code, b.code) ||
      compare(a.location.path ?? '', b.location.path ?? '') ||
      (a.location.line ?? 0) - (b.location.line ?? 0) ||
      compare(a.id, b.id);
    const items = (this.findings.get(runId) ?? [])
      .filter(
        (finding) =>
          (filters['severity']?.length ?? 0) === 0 ||
          filters['severity']?.includes(finding.severity),
      )
      .filter(
        (finding) =>
          (filters['moduleId']?.length ?? 0) === 0 ||
          filters['moduleId']?.includes(finding.moduleId),
      )
      .filter(
        (finding) =>
          (filters['code']?.length ?? 0) === 0 || filters['code']?.includes(finding.code),
      )
      .filter(
        (finding) =>
          !filters['pathPrefix']?.[0] ||
          (finding.location.path ?? '').startsWith(filters['pathPrefix'][0]),
      )
      .sort((a, b) => {
        switch (parsed.sort.replace(/^-/, '')) {
          case 'severity':
            return (
              (parsed.sort === '-severity' ? 1 : -1) *
                (severityRank(a.severity) - severityRank(b.severity)) || byDefault(a, b)
            );
          case 'code':
            return sign * compare(a.code, b.code) || compare(a.id, b.id);
          default:
            return (
              sign * compare(a.location.path ?? '', b.location.path ?? '') || compare(a.id, b.id)
            );
        }
      });
    return { status: 200, body: page(clone(items), parsed) };
  }

  private listArtifacts(runId: string, query: URLSearchParams): Answer {
    const parsed = this.listQuery(query, ['path', '-path', 'sizeBytes', '-sizeBytes'], 'path', {
      pathPrefix: true,
    });
    if ('answer' in parsed) return parsed.answer;
    if (!this.runs.has(runId)) return this.example('listArtifacts', '404', 'runNotFound');
    const sign = parsed.sort.startsWith('-') ? -1 : 1;
    const key = parsed.sort.replace(/^-/, '');
    const prefix = parsed.filters['pathPrefix']?.[0];
    const items = (this.artifacts.get(runId) ?? [])
      .filter((artifact) => !prefix || artifact.path.startsWith(prefix))
      .sort(
        (a, b) =>
          sign * (key === 'path' ? compare(a.path, b.path) : a.sizeBytes - b.sizeBytes) ||
          compare(a.id, b.id),
      );
    return { status: 200, body: page(clone(items), parsed) };
  }

  // ------------------------------------------------------------------ helpers

  /** `limit`, `offset`, `sort` and the filters of a list operation; the 400 of the contract when one is invalid. */
  private listQuery(
    query: URLSearchParams,
    sorts: readonly string[],
    defaultSort: string | undefined,
    filterNames: Readonly<Record<string, boolean>> = {},
  ):
    | {
        limit: number;
        offset: number;
        sort: string;
        filters: Record<string, string[]>;
      }
    | { answer: Answer } {
    const violations: Violation[] = [];
    const integer = (name: string, min: number, max: number, fallback: number): number => {
      const values = query.getAll(name);
      if (values.length === 0) return fallback;
      const text = values[0] as string;
      if (values.length > 1)
        violations.push(violation(`/query/${name}`, 'validation.invalid_value'));
      else if (!INTEGER.test(text))
        violations.push(
          violation(`/query/${name}`, 'validation.invalid_type', { expected: 'integer' }),
        );
      else if (Number(text) < min || Number(text) > max)
        violations.push(violation(`/query/${name}`, 'validation.out_of_range', { min, max }));
      else return Number(text);
      return fallback;
    };
    const limit = integer('limit', 1, 200, 50);
    const offset = integer('offset', 0, 1_000_000, 0);
    let sort = defaultSort ?? '';
    if (query.has('sort')) {
      const values = query.getAll('sort');
      if (values.length > 1 || !sorts.includes(values[0] as string))
        violations.push(violation('/query/sort', 'validation.invalid_value'));
      else sort = values[0] as string;
    }
    const filters: Record<string, string[]> = {};
    for (const name of Object.keys(filterNames)) {
      const values = query.getAll(name);
      if (values.length === 0) continue;
      filters[name] = values;
      if (name === 'pathPrefix') {
        if (values.length > 1)
          violations.push(violation('/query/pathPrefix', 'validation.invalid_value'));
        else if (values[0] === '')
          violations.push(violation('/query/pathPrefix', 'validation.empty'));
      } else {
        const valid =
          name === 'severity'
            ? (value: string) => (SEVERITIES as readonly string[]).includes(value)
            : name === 'moduleId'
              ? (value: string) => MODULE_ID.test(value)
              : (value: string) => CODE.test(value);
        if (!values.every(valid))
          violations.push(violation(`/query/${name}`, 'validation.invalid_value'));
      }
    }
    if (violations.length > 0) return { answer: failed(violations) };
    return { limit, offset, sort, filters };
  }

  private jsonBody(
    request: MockRequest,
    operation: Operation,
    unsupported: string,
  ): { value: unknown } | { answer: Answer } {
    if (request.body.trim() === '') return { answer: this.example(operation, '400', 'malformed') };
    if (!(request.headers['content-type'] ?? '').startsWith('application/json'))
      return { answer: this.example(operation, '415', unsupported) };
    try {
      return { value: JSON.parse(request.body) as unknown };
    } catch {
      return { answer: this.example(operation, '400', 'malformed') };
    }
  }

  private view(project: Pick<Project, 'id' | 'name' | 'createdAt'>): Project {
    const runs = [...this.runs.values()].filter((run) => run.projectId === project.id);
    const last = runs.sort((a, b) => compare(b.createdAt, a.createdAt) || compare(b.id, a.id))[0];
    return { ...project, runCount: runs.length, lastRun: last ? clone(last) : null };
  }

  private removeRun(id: string): void {
    this.runs.delete(id);
    this.runModuleIds.delete(id);
    this.findings.delete(id);
    this.artifacts.delete(id);
    for (const key of [...this.results.keys(), ...this.reports.keys()]) {
      if (key.startsWith(`${id}/`)) {
        this.results.delete(key);
        this.reports.delete(key);
      }
    }
  }

  // ------------------------------------------------------------------ results and AI reports

  /**
   * The checks every path of a module in a run shares (docs/api.md 0.3.0, "The paths of a module in a run"):
   * the run, then the module's row. `undefined` when the row can be used.
   */
  private moduleRow(
    operation: Operation,
    runId: string,
    moduleId: string,
  ): { answer: Answer } | { row: RunModule } {
    const run = this.runs.get(runId);
    if (!run) return { answer: this.example(operation, '404', 'runNotFound') };
    const row = MODULE_ID.test(moduleId)
      ? run.modules.find((module) => module.moduleId === moduleId)
      : undefined;
    if (!MODULE_ID.test(moduleId))
      return { answer: this.example(operation, '404', 'moduleRunNotFound') };
    if (!row) {
      return {
        answer:
          run.status === 'queued' || run.status === 'running'
            ? this.example(operation, '409', 'moduleRunInProgress')
            : this.example(operation, '404', 'moduleRunNotFound'),
      };
    }
    if (row.status === 'running')
      return { answer: this.example(operation, '409', 'moduleRunInProgress') };
    if (row.status !== 'completed')
      return { answer: this.example(operation, '404', 'moduleRunNotFound') };
    return { row };
  }

  private getModuleResult(runId: string, moduleId: string): Answer {
    const found = this.moduleRow('getModuleResult', runId, moduleId);
    if ('answer' in found) return found.answer;
    const stored = this.results.get(`${runId}/${moduleId}`);
    if (!found.row.hasResult || !stored)
      return this.example('getModuleResult', '404', 'moduleRunNotFound');
    return {
      status: 200,
      body: {
        runId,
        moduleId,
        moduleVersion: found.row.version,
        schema: stored.schema,
        document: clone(stored.document),
      },
    };
  }

  /** The module has an AI report, and the module's row can be used; else the answer to give. */
  private aiModule(operation: Operation, runId: string, moduleId: string): Answer | undefined {
    const found = this.moduleRow(operation, runId, moduleId);
    if ('answer' in found) return found.answer;
    return this.modules.find((module) => module.id === moduleId)?.aiReport === true
      ? undefined
      : this.example(operation, '404', 'moduleRunNotFound');
  }

  private getAiReportPreview(runId: string, moduleId: string): Answer {
    const refusal = this.aiModule('getAiReportPreview', runId, moduleId);
    if (refusal) return refusal;
    const preview = example('getAiReportPreview', '200', 'preview') as AiReportPreview;
    return {
      status: 200,
      body: { ...preview, runId, moduleId, instructionId: `${moduleId}.report/1` },
    };
  }

  private requestAiReport(runId: string, moduleId: string, request: MockRequest): Answer {
    if (request.body.trim() !== '') return this.example('requestAiReport', '400', 'body');
    const refusal = this.aiModule('requestAiReport', runId, moduleId);
    if (refusal) return refusal;
    const ai = this.settings.ai;
    if (ai['enabled'] !== true) return this.example('requestAiReport', '409', 'aiOff');
    if (!ai['baseUrl'] || !ai['model'] || ai['apiKeyConfigured'] !== true)
      return this.example('requestAiReport', '409', 'aiNotConfigured');
    const key = `${runId}/${moduleId}`;
    if (this.reports.get(key)?.report.status === 'pending')
      return this.example('requestAiReport', '409', 'reportInProgress');
    const started = example('requestAiReport', '202', 'started') as AiReport;
    const report: AiReport = {
      ...started,
      runId,
      moduleId,
      instructionId: `${moduleId}.report/1`,
      createdAt: this.timestamp(),
    };
    this.reports.set(key, { report, remaining: this.aiReportPolls });
    return {
      status: 202,
      body: clone(report),
      headers: { location: `/api/v1/runs/${runId}/modules/${moduleId}/ai-report` },
    };
  }

  /**
   * The errors of this operation are 404 only (`docs/api.md`, `getAiReport`): the run; the module row (none
   * `completed`, no AI report for the module, or a run still `queued` or `running` with no report: never the 409
   * `module_run.in_progress`); then "nobody asked". A report that exists is served in any state of the run.
   */
  private getAiReport(runId: string, moduleId: string): Answer {
    const run = this.runs.get(runId);
    if (!run) return this.example('getAiReport', '404', 'runNotFound');
    const held = this.reports.get(`${runId}/${moduleId}`);
    if (!held) {
      const row = run.modules.find((module) => module.moduleId === moduleId);
      const capable = this.modules.find((module) => module.id === moduleId)?.aiReport === true;
      if (row?.status !== 'completed' || !capable)
        return this.example('getAiReport', '404', 'moduleRunNotFound');
      return this.example('getAiReport', '404', 'reportNotFound');
    }
    if (held.report.status === 'pending') {
      if (held.remaining > 0) held.remaining -= 1;
      else held.report = this.finishedReport(held.report);
    }
    return { status: 200, body: clone(held.report) };
  }

  private finishedReport(pending: AiReport): AiReport {
    const finishedAt = this.timestamp();
    if (this.aiReportOutcome === 'ready') {
      const ready = example('getAiReport', '200', 'ready') as AiReport;
      return {
        ...ready,
        runId: pending.runId,
        moduleId: pending.moduleId,
        instructionId: pending.instructionId,
        createdAt: pending.createdAt,
        finishedAt,
        text: this.aiReportText,
      };
    }
    const failed = example('getAiReport', '200', 'failed') as AiReport;
    const failure =
      this.aiReportOutcome === 'interrupted'
        ? { status: 'interrupted' as const, cause: null }
        : failed.failure;
    return {
      ...failed,
      runId: pending.runId,
      moduleId: pending.moduleId,
      instructionId: pending.instructionId,
      createdAt: pending.createdAt,
      finishedAt,
      failure,
    };
  }

  private summaryOf(artifacts: number, findings: readonly Finding[]): Run['summary'] {
    const bySeverity: Record<string, number> = { ...EMPTY_SEVERITIES };
    for (const finding of findings)
      bySeverity[finding.severity] = (bySeverity[finding.severity] ?? 0) + 1;
    return { artifacts, findings: findings.length, bySeverity: bySeverity as never };
  }

  /** Deterministic file names and sizes; the three files of the contract's example come first. */
  private generatedArtifacts(count: number): Artifact[] {
    const known = (example('listArtifacts', '200', 'page') as { items: Artifact[] }).items;
    const items: Artifact[] = [];
    for (let index = 0; index < count; index++) {
      const base = known[index];
      items.push(
        base
          ? clone(base)
          : {
              id: this.nextId(),
              path: `Assets/pack-${String(index).padStart(4, '0')}.dat`,
              sizeBytes: 1024 * (index + 1),
            },
      );
    }
    return items;
  }

  private nextId(): string {
    this.sequence += 1;
    return `0198f400-${this.sequence.toString(16).padStart(4, '0')}-7000-8000-000000000000`;
  }

  private timestamp(): string {
    this.sequence += 1;
    return new Date(Date.UTC(2026, 11, 15, 15, 0, 0, this.sequence * 1000)).toISOString();
  }

  /** The data of the contract's examples: two projects, three runs of the first one with their findings. */
  private seed(): void {
    const listed = (example('listProjects', '200', 'page') as { items: Project[] }).items;
    for (const project of listed)
      this.projects.set(project.id, {
        id: project.id,
        name: project.name,
        createdAt: project.createdAt,
      });
    const runs = [
      ...(example('listRuns', '200', 'page') as { items: Run[] }).items,
      example('getRun', '200', 'failed') as Run,
    ];
    const findingsByRun: Record<string, Finding[]> = {
      '0198f3c9-4d02-7a10-8e55-2c9b7d6a1f30': exampleFindings('page'),
      '0198f3ee-1c58-7d92-b374-5e8a9f0c6b21': exampleFindings('failedRun'),
    };
    for (const run of runs) {
      this.runs.set(run.id, run);
      this.findings.set(run.id, findingsByRun[run.id] ?? []);
      this.artifacts.set(run.id, this.generatedArtifacts(run.summary.artifacts));
    }
  }

  private challenge(): Record<string, string> {
    return { 'WWW-Authenticate': 'Bearer' };
  }

  private example(
    operation: Operation,
    status: string,
    name: string,
    headers?: Record<string, string>,
  ): Answer {
    return {
      status: Number(status),
      body: example(operation, status, name),
      ...(headers ? { headers } : {}),
    };
  }
}

const violation = (
  field: string,
  code: string,
  params: Record<string, unknown> = {},
): Violation => ({
  field,
  code,
  params,
});

const failed = (violations: Violation[]): Answer => ({
  status: 400,
  body: { code: 'validation.failed', params: { violations } },
});

const page = <T>(
  items: T[],
  query: { limit: number; offset: number },
): { items: T[]; total: number; limit: number; offset: number } => ({
  items: items.slice(query.offset, query.offset + query.limit),
  total: items.length,
  limit: query.limit,
  offset: query.offset,
});

/** The path grammar of docs/api.md (both platforms accepted: the fake backend does not know its operating system). */
function isAbsolutePath(path: string): boolean {
  if (/\p{Cc}/u.test(path)) return false;
  if (/^[/\\]{2}/.test(path)) return false;
  if (!path.startsWith('/') && !/^[A-Za-z]:[\\/]/.test(path)) return false;
  return !path.split(/[\\/]/).includes('..');
}

/** The violation code of a base URL that is not acceptable, or `undefined`. */
function baseUrlProblem(value: string): string | undefined {
  // The strict parse of 0.2.3: ASCII only, no backslash, `@`, `?` or `#`, a port from 1 to 65535.
  if (/[^!-~]|[\\@?#]/.test(value)) return 'validation.invalid_url';
  const parts = /^(https?):\/\/(\[[0-9A-Fa-f:.]+\]|[^/:]*)(?::(\d{1,5}))?(\/.*)?$/i.exec(value);
  if (!parts) return 'validation.invalid_url';
  const scheme = parts[1]!.toLowerCase();
  const host = parts[2]!.toLowerCase();
  const port = parts[3];
  if (port !== undefined && (Number(port) < 1 || Number(port) > 65535))
    return 'validation.invalid_url';
  if (!hostIsAcceptable(host)) return 'validation.invalid_url';
  if (scheme === 'http' && !['127.0.0.1', 'localhost', '[::1]'].includes(host))
    return 'validation.insecure_url';
  return undefined;
}

const METADATA_NAMES = ['metadata', 'metadata.google.internal'];
const METADATA_ADDRESSES = ['100.100.100.200', '168.63.129.16'];

/** `false` for a host that is malformed or never a valid place for the key (docs/api.md, 0.2.3). */
function hostIsAcceptable(host: string): boolean {
  if (host.startsWith('[')) return ipv6IsAcceptable(host.slice(1, -1));
  if (!/^[a-z0-9.-]+$/.test(host) || /^\.|\.\.|^-/.test(host)) return false; // no underscore, no empty label
  const name = host.replace(/\.$/, '');
  if (name === '' || METADATA_NAMES.includes(name)) return false;
  if (/^(0x[0-9a-f]*|\d+)(\.(0x[0-9a-f]*|\d+))*$/.test(name)) {
    // A numeric host is only a plain dotted quad (`2130706433` and `0x7f.1` are not hosts).
    if (!/^\d{1,3}(\.\d{1,3}){3}$/.test(name)) return false;
    const octets = name.split('.').map(Number) as [number, number, number, number];
    return octets.every((octet) => octet <= 255) && ipv4IsAcceptable(octets);
  }
  return true;
}

function ipv4IsAcceptable([a, b, c, d]: [number, number, number, number]): boolean {
  if (a === 0 || a >= 224) return false; // unspecified (0.0.0.0/8) and multicast, which also takes the reserved range
  if (a === 169 && b === 254) return false; // link-local, the metadata address 169.254.169.254 included
  return !METADATA_ADDRESSES.includes(`${a}.${b}.${c}.${d}`);
}

function ipv6IsAcceptable(text: string): boolean {
  let groups: number[];
  try {
    // The URL parser compresses and lower-cases the address and turns a dotted tail into two groups.
    const hostname = new URL(`http://[${text}]/`).hostname.slice(1, -1);
    const [head = '', tail] = hostname.split('::');
    const left = head === '' ? [] : head.split(':');
    const right = tail === undefined || tail === '' ? [] : tail.split(':');
    const zeros = tail === undefined ? 0 : 8 - left.length - right.length;
    groups = [...left, ...Array<string>(zeros).fill('0'), ...right].map((g) => parseInt(g, 16));
  } catch {
    return false;
  }
  if (groups.length !== 8 || groups.some(Number.isNaN)) return false;
  const [first = 0] = groups;
  if (groups.every((group) => group === 0)) return false; // ::
  if ((first & 0xffc0) === 0xfe80) return false; // fe80::/10
  if (first >> 8 === 0xff) return false; // multicast
  if (groups[0] === 0xfd00 && groups[1] === 0x0ec2 && groups[7] === 0x254) return false;
  const tail = groups.slice(6);
  const embedded =
    groups.slice(0, 6).every((group) => group === 0) || // IPv4-compatible
    (groups[0] === 0x64 && groups[1] === 0xff9b && groups.slice(2, 6).every((g) => g === 0)); // NAT64
  const loopback = groups.slice(0, 7).every((group) => group === 0) && groups[7] === 1;
  if (embedded && !loopback) {
    const [x = 0, y = 0] = tail;
    return ipv4IsAcceptable([x >> 8, x & 0xff, y >> 8, y & 0xff]);
  }
  return true;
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
      query: url.search.slice(1),
      headers,
      body: request.method === 'GET' || request.method === 'HEAD' ? '' : await request.text(),
    });
    return new Response(answer.status === 204 ? null : answer.body, {
      status: answer.status,
      headers: answer.headers as Record<string, string>,
    });
  };
}
