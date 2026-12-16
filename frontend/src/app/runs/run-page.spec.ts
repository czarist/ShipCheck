import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { afterEach, describe, expect, it, vi } from 'vitest';
import en from '../../locales/en.json';
import ptBR from '../../locales/pt-BR.json';
import {
  type RenderOptions,
  createFakeDesktop,
  renderComponent,
  settle,
} from '../../testing/harness';
import { createGate, sleep } from '../../testing/gate';
import { API_EXAMPLES } from '../../testing/generated/api-examples';
import { structureOnly } from '../../testing/input-sequence-fixtures';
import { MockApi, type PlannedFinding } from '../../testing/mock-api';
import {
  all,
  check,
  idle,
  pick,
  text,
  type as typeInto,
  until,
  withText,
} from '../../testing/page-helpers';
import { POLL_INTERVAL_MS } from '../core/tokens';
import { I18nService } from '../i18n/i18n.service';
import { INCOMPLETE_INPUT_CODES, RunPage, SEVERITIES } from './run-page';

const STARFALL = '0198f3c2-7b1e-7c3a-9d41-5a6f0e2b8c11';
const RUN_DONE = '0198f3d4-90ab-7b3c-b6e2-4f1a8c0d7e19';
const RUN_WITH_FINDINGS = '0198f3c9-4d02-7a10-8e55-2c9b7d6a1f30';
const RUN_FAILED = '0198f3ee-1c58-7d92-b374-5e8a9f0c6b21';

afterEach(() => {
  vi.restoreAllMocks();
  document.body.innerHTML = '';
});

async function open(runId = RUN_WITH_FINDINGS, options: RenderOptions = {}) {
  const rendered = await renderComponent(RunPage, {
    ...options,
    inputs: { runId },
    providers: [
      provideRouter([]),
      { provide: POLL_INTERVAL_MS, useValue: 5 },
      ...(options.providers ?? []),
    ],
  });
  await idle(rendered.fixture);
  return rendered;
}

/** The code is any string: a newer backend may send one this version does not know. */
const finding = (over: Partial<Omit<PlannedFinding, 'code'>> & { code: string }): PlannedFinding =>
  ({
    moduleId: 'core',
    severity: 'medium',
    params: {},
    location: { path: null, line: null },
    evidence: { excerpt: null },
    ...over,
  }) as PlannedFinding;

const skipped = (path: string, severity: PlannedFinding['severity'] = 'medium'): PlannedFinding =>
  finding({
    code: 'core.entry_skipped',
    severity,
    params: { skipReason: 'invalid_name' },
    location: { path, line: null },
  });

/** A project with one finished run that has these findings. */
function withFindings(findings: readonly PlannedFinding[], artifacts: number | undefined = 3) {
  const api = new MockApi({ empty: true });
  const project = api.addProject('Aurora');
  const run = api.addRun(project.id, { findings, artifacts });
  return { api, project, run };
}

const items = (el: HTMLElement): HTMLElement[] => all(el, '#findings-title ~ ul > li');
const titles = (el: HTMLElement): string[] =>
  items(el).map((item) => text(item.querySelector('h3')));
/** The queries of the findings list (the check for an incomplete input also reads findings, with limit=1). */
const listQueries = (api: MockApi, runId: string): string[] =>
  queries(api, `/runs/${runId}/findings`).filter((query) => query.includes('sort='));
const queries = (api: MockApi, operation: string): string[] =>
  api.requests
    .filter((request) => request.method === 'GET' && request.path.endsWith(operation))
    .map((request) => decodeURIComponent(request.query ?? ''));

describe('RunPage summary', () => {
  it('shows what the run read, the engine, the dates, the totals and the findings by severity', async () => {
    const { el } = await open();
    expect(text(el.querySelector('h1'))).toBe(en.runs.page.title);
    expect(text(el.querySelector('header app-run-status-badge'))).toContain(
      en.runs.status.completed,
    );
    const summary = text(el.querySelector('header dl'));
    expect(summary).toContain(en.runs.input_kind.zip);
    expect(summary).toContain('/home/dev/builds/starfall-0.3.1.zip');
    expect(summary).toContain(en.runs.engine.generic);
    expect(summary).toContain('3 findings');
    const bySeverity = all(el, 'header ul[aria-label] li');
    expect(bySeverity).toHaveLength(SEVERITIES.length);
    expect(bySeverity.map((li) => text(li.querySelector(':scope > span')))).toEqual([
      '0',
      '1',
      '2',
      '0',
      '0',
    ]);
    expect(text(bySeverity[0])).toContain(en.results.severity.critical);
    expect(text(bySeverity[1])).toContain(en.results.severity.high);
    expect(text(bySeverity[2])).toContain(en.results.severity.medium);
    expect(text(el.querySelector('a[href^="/projects/"] span'))).toBe(en.runs.page.back);
    expect(el.querySelector('a[href^="/projects/"]')?.getAttribute('href')).toBe(
      `/projects/${STARFALL}`,
    );
  });

  it.each([
    ['en', en.runs.summary],
    ['pt-BR', ptBR.runs.summary],
  ])(
    'says which date is the creation, the start and the end of the run, in %s',
    async (tag, summary) => {
      const { el, fixture } = await open(RUN_DONE);
      if (tag !== 'en') {
        await TestBed.inject(I18nService).activate(tag, false);
        await settle(fixture);
      }
      const term = (label: string) => withText(el, 'header dl dt', label) as HTMLElement;
      for (const label of [summary.created, summary.started, summary.finished]) {
        const value = text(term(label).nextElementSibling);
        // The label carries the words; the value is only the date and the time.
        expect(value).toMatch(/\d{4}/);
        expect(value).not.toContain(label);
      }
    },
  );

  it('writes a line number without a thousands separator: it labels a place, it does not count', async () => {
    const { api, run } = withFindings([
      finding({
        code: 'core.entry_skipped',
        params: { skipReason: 'invalid_name' },
        location: { path: 'a/long.log', line: 1234 },
      }),
    ]);
    const { el } = await open(run.id, { api });
    expect(text(items(el)[0].querySelector('dl'))).toContain(
      en.results.finding.line.replace('{line}', '1234'),
    );
    expect(text(items(el)[0])).not.toContain('1,234');
  });

  it('lists the modules of the run with version, status and number of findings', async () => {
    const { el } = await open();
    const cells = all(el, 'table tbody tr').map((row) =>
      all(row, 'th, td').map((cell) => text(cell)),
    );
    expect(cells).toEqual([[en.modules.name.core, '0.1.0', en.modules.status.completed, '3']]);
    expect(el.querySelector('[role="note"]')).toBeNull();
  });

  it('shows the plain failure of a run that failed with its finding', async () => {
    const { el } = await open(RUN_FAILED);
    expect(text(el.querySelector('header app-run-status-badge'))).toContain(en.runs.status.failed);
    expect(titles(el)).toEqual([en.findings.core.run_failed.title]);
    expect(text(items(el)[0])).toContain(en.values.cause.interrupted);
    expect(text(items(el)[0])).toContain(en.results.finding.location_run);
  });

  it('shows why the run could not load, with a way back to the projects, and tries again', async () => {
    const api = new MockApi();
    api.forceNext('getRun', '404', 'runNotFound');
    const { el, fixture } = await open(RUN_DONE, { api });
    expect(text(el.querySelector('[role="alert"]'))).toContain(en.runs.page.failed);
    expect(text(el.querySelector('[role="alert"]'))).toContain(en.errors.run.not_found);
    expect(el.querySelector('a[href="/projects"]')).not.toBeNull();
    (withText(el, 'button', en.common.retry) as HTMLButtonElement).click();
    await idle(fixture);
    expect(text(el.querySelector('h1'))).toBe(en.runs.page.title);
  });

  it('reads the other run when the route changes', async () => {
    const { el, fixture } = await open(RUN_WITH_FINDINGS);
    expect(items(el)).toHaveLength(3);
    fixture.componentRef.setInput('runId', RUN_DONE);
    await idle(fixture);
    expect(items(el)).toHaveLength(0);
    expect(text(el)).toContain('/home/dev/builds/starfall-0.3.2');
  });

  it('follows the language', async () => {
    const { el, fixture } = await open();
    await TestBed.inject(I18nService).activate('pt-BR', false);
    await settle(fixture);
    expect(text(el.querySelector('h1'))).toBe(ptBR.runs.page.title);
    expect(text(el.querySelector('header app-run-status-badge'))).toContain(
      ptBR.runs.status.completed,
    );
    expect(titles(el)).toContain(ptBR.findings.core.entry_skipped.title);
    expect(text(el.querySelector('table'))).toContain(ptBR.modules.name.core);
  });

  it('keeps asking about a run that is in progress, shows the findings as they arrive and stops at the end', async () => {
    const api = new MockApi({ empty: true });
    const project = api.addProject('Aurora');
    const run = api.addRun(project.id, {
      status: 'queued',
      engine: null,
      startedAt: null,
      finishedAt: null,
      modules: [],
    });
    api.runPlan = () => ({
      artifacts: 8,
      outcome: 'completed',
      findings: [skipped('a/one.txt'), skipped('b/two.txt', 'high')],
    });
    const { el, fixture } = await open(run.id, { api });
    expect(el.querySelector('header dl')).not.toBeNull();
    await until(fixture, () =>
      text(el.querySelector('header app-run-status-badge')).includes(en.runs.status.completed),
    );
    expect(el.querySelector('[role="status"].card')).toBeNull();
    await until(fixture, () => items(el).length === 2);
    expect(withText(el, 'header', '2 findings')).toBeDefined();
    const reads = api.requests.length;
    await new Promise<void>((resolve) => setTimeout(resolve, 40));
    expect(api.requests.length).toBe(reads);
  });

  it('says that the run is in progress while it is queued or running', async () => {
    const api = new MockApi({ empty: true });
    const project = api.addProject('Aurora');
    api.autoAdvance = false;
    const run = api.addRun(project.id, {
      status: 'running',
      phase: 'ingesting',
      engine: null,
      finishedAt: null,
      modules: [],
    });
    const { el } = await open(run.id, { api });
    expect(text(el.querySelector('[role="status"].card'))).toContain(en.runs.page.in_progress);
    expect(text(el.querySelector('header app-run-status-badge'))).toContain(
      en.runs.phase.ingesting,
    );
    expect(text(el)).toContain(en.runs.modules.empty);
    expect(el.querySelector('table')).toBeNull();
  });
});

describe('RunPage polling interval', () => {
  it('asks again after the default interval of one second, not after a value that only the tests set', async () => {
    const api = new MockApi({ empty: true });
    const project = api.addProject('Aurora');
    api.autoAdvance = false;
    const run = api.addRun(project.id, {
      status: 'running',
      phase: 'ingesting',
      engine: null,
      finishedAt: null,
      modules: [],
    });
    const timeout = vi.spyOn(globalThis, 'setTimeout');
    const { fixture } = await renderComponent(RunPage, {
      api,
      inputs: { runId: run.id },
      providers: [provideRouter([])],
    });
    await idle(fixture);
    expect(timeout.mock.calls.some(([, delay]) => delay === 1000)).toBe(true);
    fixture.destroy();
  });
});

describe('RunPage regression: polling-after-destroy', () => {
  it('asks for nothing once the page is destroyed, not even when the answer that was on its way arrives later', async () => {
    const api = new MockApi({ empty: true });
    const project = api.addProject('Aurora');
    api.autoAdvance = false;
    const run = api.addRun(project.id, {
      status: 'running',
      phase: 'ingesting',
      engine: null,
      finishedAt: null,
      modules: [],
    });
    const gate = createGate(api);
    const { fixture, harness } = await open(run.id, { api, apiFetch: gate.apiFetch });
    gate.hold((request) => new URL(request.url).pathname.endsWith(`/runs/${run.id}`));
    await until(fixture, () => gate.waiting() > 0);

    fixture.destroy();
    const sent = harness.seen.length;
    gate.release();
    await sleep(60);
    expect(harness.seen.length).toBe(sent);
  });
});

describe('RunPage findings', () => {
  it('writes the title, description and remediation of each finding from its code and params', async () => {
    const { el } = await open();
    expect(titles(el)).toEqual([
      en.findings.core.entry_skipped.title,
      en.findings.core.entry_skipped.title,
      en.findings.core.entry_skipped.title,
    ]);
    const first = items(el)[0];
    expect(text(first)).toContain(en.results.severity.high);
    expect(text(first)).toContain('ShipCheck did not read this entry because');
    expect(text(first)).toContain(en.values.skip_reason.path_traversal);
    expect(text(first)).toContain(
      `${en.results.finding.remediation} ${en.findings.core.entry_skipped.remediation}`,
    );
    expect(text(first)).toContain(en.results.finding.location_run);
    const second = items(el)[1];
    expect(text(second)).toContain('Docs/notes:v2.txt');
    expect(text(second.querySelector('dl'))).toContain('core.entry_skipped');
    expect(text(second.querySelector('dl'))).toContain(en.modules.name.core);
  });

  it('shows location, line and the excerpt of the file as plain text in a bidi isolate', async () => {
    const { api, run } = withFindings([
      finding({
        code: 'core.entry_skipped',
        params: { skipReason: 'invalid_name' },
        location: { path: '<img src=x onerror=alert(1)>/evil\u{202E}gnp.exe', line: 42 },
        evidence: { excerpt: '<script>alert(1)</script>\nline 2 \u{202E}' },
      }),
    ]);
    const { el } = await open(run.id, { api });
    expect(el.querySelector('img, script')).toBeNull();
    const row = items(el)[0];
    expect(text(row.querySelector('dl'))).toContain('line 42');
    const bdis = all(row, 'bdi').map((bdi) => bdi.textContent);
    expect(bdis).toContain('<img src=x onerror=alert(1)>/evil\u{202E}gnp.exe');
    expect(row.querySelector('pre bdi')?.textContent).toBe(
      '<script>alert(1)</script>\nline 2 \u{202E}',
    );
    expect(text(row)).toContain(en.results.finding.evidence);
  });

  it('isolates the params that come from the input (a module id) inside the sentence', async () => {
    const { api, run } = withFindings([
      finding({
        code: 'core.module_failed',
        severity: 'high',
        params: { module: 'evil\u{202E}module', cause: 'timeout' },
      }),
    ]);
    const { el } = await open(run.id, { api });
    const description = text(items(el)[0]);
    expect(description).toContain('\u{2068}evil\u{202E}module\u{2069}');
    expect(description).toContain(en.values.cause.timeout);
  });

  it('cannot be closed early by a pop in text from the input: U+2069 then U+202E stay inside the isolate', async () => {
    const { api, run } = withFindings([
      finding({
        code: 'core.module_failed',
        severity: 'high',
        params: { module: 'evil\u{2069}\u{202E}module', cause: 'timeout' },
        location: { path: 'a\u{2069}\u{202E}b.exe', line: null },
        evidence: { excerpt: 'x\u{2069}\u{202E}y' },
      }),
    ]);
    const { el } = await open(run.id, { api });
    const row = items(el)[0];
    expect(text(row)).toContain('\u{2068}evil\u{FFFD}\u{202E}module\u{2069}');
    const bdis = all(row, 'bdi').map((bdi) => bdi.textContent as string);
    expect(bdis).toContain('a\u{FFFD}\u{202E}b.exe');
    expect(bdis).toContain('x\u{FFFD}\u{202E}y');
    for (const bdi of bdis) expect(bdi).not.toContain('\u{2069}');
  });

  it('shows a finding code this version does not know with the generic text and the code, without failing', async () => {
    vi.spyOn(console, 'warn').mockImplementation(() => undefined);
    const { api, run } = withFindings([
      finding({ code: 'future.new_rule', severity: 'high', params: { anything: 'x' } }),
    ]);
    const { el } = await open(run.id, { api });
    expect(titles(el)).toEqual([en.fallback.finding.title]);
    expect(text(items(el)[0])).toContain(
      en.fallback.finding.description.replace('{code}', 'future.new_rule'),
    );
    expect(text(items(el)[0])).not.toContain(en.results.finding.remediation);
    expect(text(items(el)[0].querySelector('dl'))).toContain('future.new_rule');
  });

  it('does not show a remediation for a finding without one', async () => {
    const { api, run } = withFindings([
      finding({
        code: 'core.findings_truncated',
        severity: 'low',
        params: { findingCode: 'core.entry_skipped', keptPerCode: 1000, dropped: 4210 },
      }),
    ]);
    const { el } = await open(run.id, { api });
    expect(text(items(el)[0])).not.toContain(en.results.finding.remediation);
    expect(text(items(el)[0])).toContain('4,210');
  });

  it('shows an empty state for a run without findings', async () => {
    const { el } = await open(RUN_DONE);
    expect(el.querySelector('#findings-title ~ ul')).toBeNull();
    expect(text(el.querySelector('#findings-title ~ .card h3'))).toBe(
      en.results.findings.empty_title,
    );
  });

  it('shows why the findings could not load and loads them again on Try again', async () => {
    const api = new MockApi();
    api.forceNext('listFindings', '500', 'internal');
    const { el, fixture } = await open(RUN_WITH_FINDINGS, { api });
    expect(text(el.querySelector('#findings-title ~ app-failure-alert'))).toContain(
      en.results.findings.failed,
    );
    (
      withText(
        el,
        '#findings-title ~ app-failure-alert button',
        en.common.retry,
      ) as HTMLButtonElement
    ).click();
    await idle(fixture);
    expect(items(el)).toHaveLength(3);
  });

  it('pages the findings by 25', async () => {
    const many = Array.from({ length: 30 }, (_, index) =>
      skipped(`files/f${String(index).padStart(2, '0')}.txt`),
    );
    const { api, run } = withFindings(many);
    const { el, fixture } = await open(run.id, { api });
    expect(items(el)).toHaveLength(25);
    expect(text(el.querySelector('#findings-title ~ app-pager p'))).toBe('1 to 25 of 30');
    (withText(el, 'button', en.common.pager.next) as HTMLButtonElement).click();
    await idle(fixture);
    expect(items(el)).toHaveLength(5);
    expect(listQueries(api, run.id).some((query) => query.includes('offset=25'))).toBe(true);
  });
});

describe('RunPage filters and sorting', () => {
  const mixed = [
    skipped('Docs/a.txt', 'low'),
    skipped('Data/b.txt', 'high'),
    finding({ code: 'core.input_empty', severity: 'medium' }),
    finding({
      code: 'core.module_failed',
      severity: 'high',
      params: { module: 'x', cause: 'timeout' },
    }),
  ];

  it('filters by severity, by module, by code and by the start of the path, and sends nothing for an empty filter', async () => {
    const { api, run } = withFindings(mixed);
    const { el, fixture } = await open(run.id, { api });
    expect(items(el)).toHaveLength(4);
    expect(listQueries(api, run.id).at(-1)).not.toMatch(/severity=|code=|moduleId=|pathPrefix=/);

    const boxes = all<HTMLInputElement>(el, 'fieldset input[type="checkbox"]');
    expect(boxes).toHaveLength(SEVERITIES.length);
    check(boxes[1], true); // high
    await idle(fixture);
    expect(items(el)).toHaveLength(2);
    expect(listQueries(api, run.id).at(-1)).toContain('severity=high');
    check(boxes[3], true); // low
    await idle(fixture);
    expect(items(el)).toHaveLength(3);
    expect(listQueries(api, run.id).at(-1)).toMatch(
      /severity=high.*severity=low|severity=low.*severity=high/,
    );
    check(boxes[3], false);
    check(boxes[1], false);
    await idle(fixture);
    expect(items(el)).toHaveLength(4);

    pick(el.querySelector('#filter-code') as HTMLSelectElement, 'core.input_empty');
    await idle(fixture);
    expect(titles(el)).toEqual([en.findings.core.input_empty.title]);
    expect(listQueries(api, run.id).at(-1)).toContain('code=core.input_empty');
    pick(el.querySelector('#filter-code') as HTMLSelectElement, '');

    pick(el.querySelector('#filter-module') as HTMLSelectElement, 'core');
    await idle(fixture);
    expect(listQueries(api, run.id).at(-1)).toContain('moduleId=core');
    expect(items(el)).toHaveLength(4);

    typeInto(el.querySelector('#filter-path') as HTMLInputElement, 'Docs/', 'change');
    await idle(fixture);
    expect(items(el)).toHaveLength(1);
    expect(listQueries(api, run.id).at(-1)).toContain('pathPrefix=Docs/');
  });

  it('offers the finding codes of the module catalogue and the modules of the run', async () => {
    const { el } = await open();
    const codes = all(el, '#filter-code option').map((option) => option.getAttribute('value'));
    expect(codes).toEqual(['', ...catalogueCodes()]);
    const modules = all(el, '#filter-module option').map((option) => text(option));
    expect(modules).toEqual([en.results.filters.all_modules, en.modules.name.core]);
  });

  it('says so when the filters match nothing, and Clear filters brings everything back', async () => {
    const { api, run } = withFindings(mixed);
    const { el, fixture } = await open(run.id, { api });
    expect(withText(el, 'button', en.results.filters.clear)).toBeUndefined();
    typeInto(el.querySelector('#filter-path') as HTMLInputElement, 'Nowhere/', 'change');
    await idle(fixture);
    expect(items(el)).toHaveLength(0);
    expect(text(el.querySelector('#findings-title ~ .card h3'))).toBe(
      en.results.findings.empty_filtered_title,
    );
    const clear = withText(el, 'button', en.results.filters.clear) as HTMLButtonElement;
    clear.focus();
    expect(document.activeElement).toBe(clear);
    clear.click();
    await idle(fixture);
    expect(items(el)).toHaveLength(4);
    expect((el.querySelector('#filter-path') as HTMLInputElement).value).toBe('');
    expect(withText(el, 'button', en.results.filters.clear)).toBeUndefined();
    // The button is gone: the focus is on the group of filters, not lost to the document.
    const group = el.querySelector('#findings-filters') as HTMLElement;
    expect(group.getAttribute('role')).toBe('group');
    expect(group.getAttribute('aria-label')).toBe(en.results.filters.heading);
    expect(document.activeElement).toBe(group);
  });

  it('filters by a path prefix that has &, #, % and spaces in it, and finds exactly the findings under it', async () => {
    const prefix = 'Docs & Notes/#1 100%/';
    const { api, run } = withFindings([
      skipped(`${prefix}a.txt`),
      skipped(`${prefix}sub/b.txt`),
      skipped('Docs/other.txt'),
    ]);
    const { el, fixture, harness } = await open(run.id, { api });
    expect(items(el)).toHaveLength(3);
    typeInto(el.querySelector('#filter-path') as HTMLInputElement, prefix, 'change');
    await idle(fixture);
    expect(items(el)).toHaveLength(2);
    const asked = new URL(
      harness.seen.filter((request) => request.url.includes('/findings')).at(-1)?.url ?? '',
    );
    expect(asked.searchParams.get('pathPrefix')).toBe(prefix);
    expect(asked.search).not.toMatch(/[ #]|&Notes/);
    expect(asked.hash).toBe('');
  });

  it('sorts by severity, code or path and goes back to the first page', async () => {
    const many = Array.from({ length: 30 }, (_, index) =>
      skipped(`files/f${String(index).padStart(2, '0')}.txt`),
    );
    const { api, run } = withFindings(many);
    const { el, fixture } = await open(run.id, { api });
    (withText(el, 'button', en.common.pager.next) as HTMLButtonElement).click();
    await idle(fixture);
    expect(items(el)).toHaveLength(5);
    pick(el.querySelector('#filter-sort') as HTMLSelectElement, '-path');
    await idle(fixture);
    expect(items(el)).toHaveLength(25);
    expect(text(items(el)[0])).toContain('files/f29.txt');
    expect(listQueries(api, run.id).at(-1)).toContain('sort=-path');
    pick(el.querySelector('#filter-sort') as HTMLSelectElement, 'path');
    await idle(fixture);
    expect(text(items(el)[0])).toContain('files/f00.txt');
    pick(el.querySelector('#filter-sort') as HTMLSelectElement, 'code');
    await idle(fixture);
    expect(listQueries(api, run.id).at(-1)).toContain('sort=code');
  });

  it('goes to the last page that exists when the page it was on has no findings any more', async () => {
    const many = Array.from({ length: 26 }, (_, index) =>
      skipped(`files/f${String(index).padStart(2, '0')}.txt`),
    );
    const { api, run } = withFindings(many);
    const { el, fixture } = await open(run.id, { api });
    // The findings of the run shrink while the user is on page 1: the second page no longer exists.
    api.setFindings(run.id, many.slice(0, 20));
    (withText(el, 'button', en.common.pager.next) as HTMLButtonElement).click();
    await idle(fixture);
    expect(items(el)).toHaveLength(20);
    expect(text(el.querySelector('#findings-title ~ app-pager p'))).toBe('1 to 20 of 20');
  });
});

const catalogueCodes = (): string[] =>
  new MockApi().modules.flatMap((module) => module.findingCodes).sort();

describe('RunPage incomplete input', () => {
  it.each(INCOMPLETE_INPUT_CODES.map((code) => [code]))(
    'shows the hint when the run has %s',
    async (code) => {
      const { api, run } = withFindings([
        finding({
          code,
          severity: 'high',
          params: code.includes('files') ? { maxFiles: 200000 } : { maxBytes: 21474836480 },
        }),
      ]);
      const { el } = await open(run.id, { api });
      expect(text(el.querySelector('[role="note"]'))).toContain(en.runs.incomplete.title);
      expect(text(el.querySelector('[role="note"]'))).toContain(en.runs.incomplete.description);
      const asked = queries(api, `/runs/${run.id}/findings`).find((query) =>
        query.includes('limit=1'),
      );
      expect(asked).toContain('code=core.files_limit_exceeded');
      expect(asked).toContain('code=core.bytes_limit_exceeded');
    },
  );

  it('shows no hint for a run whose other findings are not about limits', async () => {
    const { el } = await open();
    expect(el.querySelector('[role="note"]')).toBeNull();
  });

  it('asks once the run has finished and shows the hint then', async () => {
    const api = new MockApi({ empty: true });
    const project = api.addProject('Aurora');
    const run = api.addRun(project.id, {
      status: 'queued',
      engine: null,
      startedAt: null,
      finishedAt: null,
      modules: [],
    });
    api.runPlan = () => ({
      artifacts: 4,
      outcome: 'completed',
      findings: [
        finding({
          code: 'core.files_limit_exceeded',
          severity: 'high',
          params: { maxFiles: 200000 },
        }),
      ],
    });
    const { el, fixture } = await open(run.id, { api });
    await until(fixture, () => el.querySelector('[role="note"]') !== null);
    expect(text(el.querySelector('header app-run-status-badge'))).toContain(
      en.runs.status.completed,
    );
  });

  it('shows the hint in Portuguese too', async () => {
    const { api, run } = withFindings([
      finding({
        code: 'core.files_limit_exceeded',
        severity: 'high',
        params: { maxFiles: 200000 },
      }),
    ]);
    const { el, fixture } = await open(run.id, { api });
    await TestBed.inject(I18nService).activate('pt-BR', false);
    await settle(fixture);
    expect(text(el.querySelector('[role="note"]'))).toContain(ptBR.runs.incomplete.title);
  });
});

describe('RunPage files', () => {
  const toggle = (el: HTMLElement) =>
    el.querySelector('#artifacts-title button') as HTMLButtonElement;
  const panel = (el: HTMLElement) => el.querySelector('#artifacts-panel') as HTMLElement;

  it('keeps the inventory closed and asks for nothing until it is opened', async () => {
    const { el, fixture, harness } = await open(RUN_DONE);
    expect(toggle(el).getAttribute('aria-expanded')).toBe('false');
    expect(toggle(el).getAttribute('aria-controls')).toBe('artifacts-panel');
    expect(panel(el).hidden).toBe(true);
    expect(text(toggle(el))).toContain('842');
    expect(harness.api.requests.some((request) => request.path.endsWith('/artifacts'))).toBe(false);
    toggle(el).click();
    await idle(fixture);
    expect(toggle(el).getAttribute('aria-expanded')).toBe('true');
    expect(panel(el).hidden).toBe(false);
    expect(harness.api.requests.some((request) => request.path.endsWith('/artifacts'))).toBe(true);
    toggle(el).click();
    await settle(fixture);
    expect(panel(el).hidden).toBe(true);
  });

  it('lists the files with their sizes written for the language, 50 to a page, and sorts them', async () => {
    const { el, fixture, harness } = await open(RUN_DONE);
    toggle(el).click();
    await idle(fixture);
    const rows = all(panel(el), 'ul > li');
    expect(rows).toHaveLength(50);
    expect(text(rows[0])).toContain('Assets/pack-0003.dat');
    expect(text(rows[0])).toContain('4 kB');
    (withText(panel(el), 'button', en.common.pager.next) as HTMLButtonElement).click();
    await idle(fixture);
    expect(
      harness.api.requests.some((request) => (request.query ?? '').includes('offset=50')),
    ).toBe(true);
    pick(panel(el).querySelector('#artifact-sort') as HTMLSelectElement, '-sizeBytes');
    await idle(fixture);
    expect(text(all(panel(el), 'ul > li')[0])).toContain('Starfall.exe');
    expect(text(all(panel(el), 'ul > li')[0])).toContain('18 MB');
    expect(
      harness.api.requests.some((request) => (request.query ?? '').includes('sort=-sizeBytes')),
    ).toBe(true);
  });

  it('shows a path of the input as plain text', async () => {
    const api = new MockApi({ empty: true });
    const project = api.addProject('Aurora');
    const run = api.addRun(project.id, {
      artifacts: [
        {
          id: '0198f3c9-5a01-7001-8c10-6d2e4f9a1b01',
          path: '<b>x</b>/\u{202E}txt.exe',
          sizeBytes: 5,
        },
      ],
    });
    const { el, fixture } = await open(run.id, { api });
    toggle(el).click();
    await idle(fixture);
    expect(panel(el).querySelector('b')).toBeNull();
    expect(panel(el).querySelector('li bdi')?.textContent).toBe('<b>x</b>/\u{202E}txt.exe');
  });

  it('says so when no file was read', async () => {
    const api = new MockApi({ empty: true });
    const project = api.addProject('Aurora');
    const run = api.addRun(project.id, { artifacts: 0 });
    const { el, fixture } = await open(run.id, { api });
    toggle(el).click();
    await idle(fixture);
    expect(text(panel(el))).toContain(en.results.artifacts.empty);
  });

  it('shows why the files could not load and tries again', async () => {
    const api = new MockApi();
    api.forceNext('listArtifacts', '500', 'internal');
    const { el, fixture } = await open(RUN_DONE, { api });
    toggle(el).click();
    await idle(fixture);
    expect(text(panel(el))).toContain(en.results.artifacts.failed);
    (withText(panel(el), 'button', en.common.retry) as HTMLButtonElement).click();
    await idle(fixture);
    expect(all(panel(el), 'ul > li').length).toBeGreaterThan(0);
  });

  it('writes the sizes for the language', async () => {
    const api = new MockApi({ empty: true });
    const project = api.addProject('Aurora');
    const run = api.addRun(project.id, {
      artifacts: [
        { id: '0198f3c9-5a01-7001-8c10-6d2e4f9a1b01', path: 'Data/level01.json', sizeBytes: 48213 },
      ],
    });
    const { el, fixture } = await open(run.id, { api });
    toggle(el).click();
    await idle(fixture);
    expect(text(panel(el))).toContain('47.1 kB');
    await TestBed.inject(I18nService).activate('pt-BR', false);
    await settle(fixture);
    expect(text(toggle(el))).toContain(ptBR.results.artifacts.heading.split('(')[0].trim());
    expect(text(panel(el))).toContain('47,1 kB');
  });
});

describe('RunPage with the desktop shell', () => {
  it('asks nothing before the backend is ready, loads when it is, and again after a restart', async () => {
    const desktop = createFakeDesktop();
    const { el, fixture, harness } = await open(RUN_WITH_FINDINGS, { desktop });
    expect(harness.seen).toHaveLength(0);
    desktop.emitStatus({ state: 'ready' });
    await idle(fixture);
    expect(text(el.querySelector('h1'))).toBe(en.runs.page.title);
    expect(items(el)).toHaveLength(3);
    desktop.emitStatus({ state: 'restarting', attempt: 1 });
    await idle(fixture);
    expect(el.querySelector('h1')).toBeNull();
    desktop.emitStatus({ state: 'ready' });
    await idle(fixture);
    expect(items(el)).toHaveLength(3);
  });
});

describe('RunPage Build Integrity and AI report (F3)', () => {
  type Summary = (typeof API_EXAMPLES.getModuleResult)['200']['brokenBuild']['document'];
  const summary = (): Summary =>
    structuredClone(API_EXAMPLES.getModuleResult['200'].brokenBuild.document) as Summary;
  const bi = (
    code: string,
    params: Record<string, unknown>,
    path: string | null,
    severity: PlannedFinding['severity'] = 'high',
  ): PlannedFinding =>
    finding({
      moduleId: 'build_integrity',
      code,
      severity,
      params,
      location: { path, line: null },
    });

  function integrityRun(
    findings: readonly PlannedFinding[] = [],
    document: unknown = summary(),
    configure?: (api: MockApi) => void,
  ) {
    const api = new MockApi({ empty: true });
    const project = api.addProject('Aurora');
    const run = api.addRun(project.id, { findings, artifacts: 7 });
    api.setModuleResult(run.id, 'build_integrity', document);
    configure?.(api);
    return { api, run };
  }

  it('shows the Build Integrity panel for a finished run that has a result, and the AI report next to it', async () => {
    const { api, run } = integrityRun();
    const { el } = await open(run.id, { api });
    expect(text(el.querySelector('#integrity-title'))).toBe(en.integrity.heading);
    expect(text(el.querySelector('#integrity-state'))).toBe(en.integrity.manifest_state.ok);
    expect(text(el.querySelector('#ai-report-title-build_integrity'))).toBe(
      en.ai_report.heading.replace('{module}', en.modules.name.build_integrity),
    );
    expect(
      api.requests.some((request) => request.path.endsWith('/modules/build_integrity/result')),
    ).toBe(true);
  });

  it('shows neither panel for a run whose modules have no result, and asks for none', async () => {
    const { api, run } = withFindings([]);
    const { el } = await open(run.id, { api });
    expect(el.querySelector('#integrity-title')).toBeNull();
    expect(el.querySelector('#ai-report-title-build_integrity')).toBeNull();
    expect(api.requests.some((request) => request.path.includes('/modules/'))).toBe(false);
  });

  it('shows no AI report when the catalogue says the module has none', async () => {
    const { api, run } = integrityRun([], summary(), (mock) => {
      mock.modules = mock.modules.map((module) => ({ ...module, aiReport: false }));
    });
    const { el } = await open(run.id, { api });
    expect(el.querySelector('#integrity-title')).not.toBeNull();
    expect(el.querySelector('#ai-report-title-build_integrity')).toBeNull();
  });

  it('shows no AI report while the module list could not be read', async () => {
    const { api, run } = integrityRun();
    api.forceNext('listModules', '500', 'internal');
    const { el } = await open(run.id, { api });
    expect(el.querySelector('#integrity-title')).not.toBeNull();
    expect(el.querySelector('#ai-report-title-build_integrity')).toBeNull();
  });

  it('writes the findings of the module from their code and params, with the path as text', async () => {
    const hostile = 'Data/<img src=x>\u{202E}.bin';
    const { api, run } = integrityRun([
      bi('build_integrity.file_missing', { fileGroup: 'audio' }, hostile),
      bi(
        'build_integrity.file_hash_mismatch',
        { fileGroup: 'default', expectedSha256: 'a'.repeat(64), actualSha256: 'b'.repeat(64) },
        'Data/core.bin',
      ),
      bi('build_integrity.hash_not_checked', { fileGroup: 'default' }, 'Data/big.bin', 'info'),
      bi('build_integrity.unexpected_file', {}, 'Data/extra.bin', 'low'),
    ]);
    const { el } = await open(run.id, { api });
    const shown = titles(el);
    expect(shown).toContain(en.findings.build_integrity.file_missing.title);
    expect(shown).toContain(en.findings.build_integrity.file_hash_mismatch.title);
    expect(shown).toContain(en.findings.build_integrity.hash_not_checked.title);
    expect(shown).toContain(en.findings.build_integrity.unexpected_file.title);
    expect(el.querySelector('#findings-title ~ ul img')).toBeNull();
    expect(text(el.querySelector('#findings-title ~ ul'))).toContain('<img src=x>');
    expect(text(el.querySelector('#findings-title ~ ul'))).toContain('audio');
    expect(text(el.querySelector('#findings-title ~ ul'))).toContain('a'.repeat(64));
  });

  it('writes those findings in Portuguese when the language changes, without asking again', async () => {
    const { api, run } = integrityRun([
      bi('build_integrity.file_missing', { fileGroup: 'audio' }, 'a.bin'),
    ]);
    const { el, fixture } = await open(run.id, { api });
    const asked = api.requests.length;
    await TestBed.inject(I18nService).activate('pt-BR', false);
    await settle(fixture);
    expect(titles(el)).toContain(ptBR.findings.build_integrity.file_missing.title);
    expect(text(el.querySelector('#integrity-title'))).toBe(ptBR.integrity.heading);
    expect(api.requests).toHaveLength(asked);
  });

  it('"Show these findings" filters the list by the module and moves the focus to the filters', async () => {
    const { api, run } = integrityRun([
      bi('build_integrity.file_missing', { fileGroup: 'audio' }, 'a.bin'),
      skipped('weird-name'),
    ]);
    const { el, fixture } = await open(run.id, { api });
    expect(items(el)).toHaveLength(2);
    (withText(el, 'button', en.integrity.show_findings) as HTMLButtonElement).click();
    await idle(fixture);
    expect((el.querySelector('#filter-module') as HTMLSelectElement).value).toBe('build_integrity');
    expect(titles(el)).toEqual([en.findings.build_integrity.file_missing.title]);
    expect(listQueries(api, run.id).at(-1)).toContain('moduleId=build_integrity');
    expect(document.activeElement?.id).toBe('findings-filters');
  });

  it('marks the panel when the findings were cut by the limit of the run, and only then', async () => {
    const cut = finding({
      code: 'core.findings_truncated',
      severity: 'info',
      params: { findingCode: 'build_integrity.file_missing', keptPerCode: 1000, dropped: 12 },
    });
    const truncated = integrityRun([cut]);
    const first = await open(truncated.run.id, { api: truncated.api });
    expect(text(first.el.querySelector('#integrity-truncated'))).toBe(en.integrity.truncated);
    document.body.innerHTML = '';
    TestBed.resetTestingModule();
    const plain = integrityRun();
    const second = await open(plain.run.id, { api: plain.api });
    expect(second.el.querySelector('#integrity-truncated')).toBeNull();
  });

  it('shows the invalid manifest without the build, the totals or the groups', async () => {
    const invalid = structuredClone(API_EXAMPLES.getModuleResult['200'].invalidManifest.document);
    const { api, run } = integrityRun(
      [
        bi(
          'build_integrity.manifest_invalid',
          { manifestProblem: 'syntax', manifestPointer: '' },
          null,
        ),
      ],
      invalid,
    );
    const { el } = await open(run.id, { api });
    expect(text(el.querySelector('#integrity-state'))).toBe(en.integrity.manifest_state.invalid);
    expect(text(el.querySelector('#integrity-note'))).toBe(en.integrity.note.invalid);
    expect(el.querySelector('#integrity-totals-title')).toBeNull();
    expect(titles(el)).toContain(en.findings.build_integrity.manifest_invalid.title);
  });

  it('shows the states and codes of the later rules (unverified, hash and reference findings)', async () => {
    const document = summary();
    Object.assign(document.statuses, { ok: 4, unverified: 3, hash_mismatch: 0 });
    const { api, run } = integrityRun(
      [
        bi(
          'build_integrity.broken_reference',
          { referenceTarget: 'Data/missing.bin' },
          'Data/a.json',
        ),
        bi(
          'build_integrity.hashing_limited',
          { limitedBy: 'time', maxHashedBytes: 8589934592, notChecked: 3 },
          null,
          'medium',
        ),
      ],
      document,
    );
    const { el } = await open(run.id, { api });
    expect(
      el.querySelector('#integrity-status-title ~ ul > li[data-status="unverified"]'),
    ).not.toBeNull();
    expect(titles(el)).toContain(en.findings.build_integrity.broken_reference.title);
    expect(titles(el)).toContain(en.findings.build_integrity.hashing_limited.title);
  });

  it('keeps the page working when the result cannot be read', async () => {
    const { api, run } = integrityRun();
    api.forceNext('getModuleResult', '404', 'moduleRunNotFound');
    const { el } = await open(run.id, { api });
    expect(text(el.querySelector('#integrity-title'))).toBe(en.integrity.heading);
    expect(el.querySelector('[role="alert"]')).not.toBeNull();
    expect(el.querySelector('#findings-title')).not.toBeNull();
  });

  it('does not show the panels of the previous run on the next one', async () => {
    const first = integrityRun();
    const { el, fixture } = await open(first.run.id, { api: first.api });
    expect(el.querySelector('#integrity-title')).not.toBeNull();
    const project = first.api.addProject('Other');
    const next = first.api.addRun(project.id, { findings: [], artifacts: 1 });
    fixture.componentRef.setInput('runId', next.id);
    await idle(fixture);
    expect(el.querySelector('#integrity-title')).toBeNull();
    expect(el.querySelector('#ai-report-title-build_integrity')).toBeNull();
  });
});

describe('RunPage checks of the findings list (F3 review)', () => {
  const cutQueries = (api: MockApi): string[] =>
    api.requests
      .filter(
        (request) =>
          request.method === 'GET' && (request.query ?? '').includes('findings_truncated'),
      )
      .map((request) => request.path);

  it('does not ask whether the findings were cut for a run without the module Build Integrity', async () => {
    const { api, run } = withFindings([]);
    await open(run.id, { api });
    expect(cutQueries(api)).toEqual([]);
  });

  it('asks once for a run that has the module', async () => {
    const api = new MockApi({ empty: true });
    const project = api.addProject('Aurora');
    const run = api.addRun(project.id, { findings: [], artifacts: 3 });
    api.setModuleResult(
      run.id,
      'build_integrity',
      API_EXAMPLES.getModuleResult['200'].brokenBuild.document,
    );
    await open(run.id, { api });
    expect(cutQueries(api)).toHaveLength(1);
  });

  it('says that it is not known whether the list is complete when that question fails, instead of saying nothing', async () => {
    const api = new MockApi({ empty: true });
    const project = api.addProject('Aurora');
    const run = api.addRun(project.id, { findings: [], artifacts: 3 });
    api.setModuleResult(
      run.id,
      'build_integrity',
      API_EXAMPLES.getModuleResult['200'].brokenBuild.document,
    );
    const original = api.handle.bind(api);
    api.handle = (request) =>
      (request.query ?? '').includes('findings_truncated')
        ? {
            status: 500,
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify(API_EXAMPLES.listFindings['500'].internal),
          }
        : original(request);
    const { el } = await open(run.id, { api });
    expect(text(el.querySelector('#integrity-truncated-unknown'))).toBe(
      en.integrity.truncated_unknown,
    );
    expect(el.querySelector('#integrity-truncated')).toBeNull();
  });

  it('"Show these findings" filters by the module even when the catalogue of modules could not be read', async () => {
    const api = new MockApi({ empty: true });
    const project = api.addProject('Aurora');
    const run = api.addRun(project.id, {
      findings: [
        finding({
          moduleId: 'build_integrity',
          code: 'build_integrity.unexpected_file',
          severity: 'low',
        }),
        skipped('weird-name'),
      ],
      artifacts: 3,
    });
    api.setModuleResult(
      run.id,
      'build_integrity',
      API_EXAMPLES.getModuleResult['200'].brokenBuild.document,
    );
    api.forceNext('listModules', '500', 'internal');
    const { el, fixture } = await open(run.id, { api });
    (withText(el, 'button', en.integrity.show_findings) as HTMLButtonElement).click();
    await idle(fixture);
    expect((el.querySelector('#filter-module') as HTMLSelectElement).value).toBe('build_integrity');
    expect(titles(el)).toEqual([en.findings.build_integrity.unexpected_file.title]);
  });
});

describe('RunPage Input Sequence (F4)', () => {
  const sequence = (
    code: string,
    params: Record<string, unknown>,
    path: string | null,
    severity: PlannedFinding['severity'] = 'high',
  ): PlannedFinding =>
    finding({ moduleId: 'input_sequence', code, severity, params, location: { path, line: null } });

  function sequenceRun(findings: readonly PlannedFinding[] = [], document = structureOnly()) {
    const api = new MockApi({ empty: true });
    const project = api.addProject('Aurora');
    const run = api.addRun(project.id, { findings, artifacts: 4 });
    api.setModuleResult(run.id, 'input_sequence', document, 'input_sequence.summary/1');
    return { api, run };
  }

  it('shows the panel of the module, its findings from their codes, and the AI report of the module', async () => {
    const { api, run } = sequenceRun([
      sequence(
        'input_sequence.sequence_invalid',
        { sequenceProblem: 'time_order', sequencePointer: '/events/3/0' },
        'takes/a.input-sequence.json',
      ),
      sequence(
        'input_sequence.sequences_not_analyzed',
        { maxSequences: 6, sequencesTotal: 9 },
        null,
        'medium',
      ),
    ]);
    const { el } = await open(run.id, { api });
    expect(text(el.querySelector('#input-sequence-title'))).toBe(en.input_sequence.heading);
    expect(text(el.querySelector('#ai-report-title-input_sequence'))).toBe(
      en.ai_report.heading.replace('{module}', en.modules.name.input_sequence),
    );
    expect(titles(el).sort()).toEqual(
      [
        en.findings.input_sequence.sequence_invalid.title,
        en.findings.input_sequence.sequences_not_analyzed.title,
      ].sort(),
    );
    const modules = text(el.querySelector('#modules-title ~ div table'));
    expect(modules).toContain(en.modules.name.input_sequence);
    expect(text(el.querySelector('main, body'))).not.toContain('findings.input_sequence');
  });

  it('shows the two panels of two modules, each AI report named for its module, with no id twice', async () => {
    const { api, run } = sequenceRun();
    api.setModuleResult(
      run.id,
      'build_integrity',
      API_EXAMPLES.getModuleResult['200'].brokenBuild.document,
    );
    const { el } = await open(run.id, { api });
    expect(text(el.querySelector('#ai-report-title-build_integrity'))).toContain(
      en.modules.name.build_integrity,
    );
    expect(text(el.querySelector('#ai-report-title-input_sequence'))).toContain(
      en.modules.name.input_sequence,
    );
    const ids = all(el, '[id]').map((node) => node.id);
    expect(new Set(ids).size).toBe(ids.length);
  });

  it('"Show the findings of this module" filters the list by the module and moves the focus to the filters', async () => {
    const { api, run } = sequenceRun([
      sequence('input_sequence.sequence_empty', {}, 'takes/a.input-sequence.json', 'medium'),
      skipped('weird-name'),
    ]);
    const { el, fixture } = await open(run.id, { api });
    expect(items(el)).toHaveLength(2);
    (withText(el, 'button', en.input_sequence.show_findings) as HTMLButtonElement).click();
    await idle(fixture);
    expect((el.querySelector('#filter-module') as HTMLSelectElement).value).toBe('input_sequence');
    expect(titles(el)).toEqual([en.findings.input_sequence.sequence_empty.title]);
    expect(listQueries(api, run.id).at(-1)).toContain('moduleId=input_sequence');
    expect(document.activeElement?.id).toBe('findings-filters');
  });

  it('shows no panel for a module that was left out of the run, and says so in the table of modules', async () => {
    const api = new MockApi({ empty: true });
    const project = api.addProject('Aurora');
    const run = api.addRun(project.id, {
      artifacts: 4,
      modules: [
        { moduleId: 'core', version: '0.1.0', status: 'completed', findings: 0, hasResult: false },
        {
          moduleId: 'input_sequence',
          version: '0.1.0',
          status: 'skipped',
          findings: 0,
          hasResult: false,
        },
      ],
    });
    const { el } = await open(run.id, { api });
    expect(el.querySelector('#input-sequence-title')).toBeNull();
    expect(el.querySelector('#ai-report-title-input_sequence')).toBeNull();
    expect(text(el.querySelector('#modules-title ~ div table'))).toContain(
      en.modules.status.skipped,
    );
  });
});
