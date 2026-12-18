import { TestBed } from '@angular/core/testing';
import { afterEach, describe, expect, it } from 'vitest';
import en from '../../locales/en.json';
import ptBR from '../../locales/pt-BR.json';
import { createFakeDesktop, renderComponent, settle } from '../../testing/harness';
import { MockApi } from '../../testing/mock-api';
import { all, idle, text, until, withText } from '../../testing/page-helpers';
import {
  hostileLogs,
  judged,
  soakLogs,
  structureOnly,
} from '../../testing/session-stability-fixtures';
import { I18nService } from '../i18n/i18n.service';
import { SessionStabilityPanel } from './session-stability-panel';

afterEach(() => {
  document.body.innerHTML = '';
});

interface Setup {
  readonly schema?: string;
  readonly hasResult?: boolean;
  readonly desktop?: ReturnType<typeof createFakeDesktop>;
}

async function open(document: unknown = soakLogs(), setup: Setup = {}) {
  const api = new MockApi({ empty: true });
  const project = api.addProject('Aurora');
  const run = api.addRun(project.id, {});
  api.setModuleResult(
    run.id,
    'session_stability',
    document,
    setup.schema ?? 'session_stability.summary/1',
  );
  const rendered = await renderComponent(SessionStabilityPanel, {
    api,
    ...(setup.desktop ? { desktop: setup.desktop } : {}),
    inputs: {
      runId: run.id,
      row: { moduleId: 'session_stability', hasResult: setup.hasResult ?? true },
    },
  });
  await idle(rendered.fixture);
  return { ...rendered, api, run, project };
}

const resource = (el: ParentNode, index: number) =>
  el.querySelector(`li[data-resource="${index}"]`) as HTMLElement;
const part = (root: ParentNode, name: string) => text(root.querySelector(`[data-part="${name}"]`));

describe('SessionStabilityPanel with what the rules write', () => {
  it('shows the totals, the limits in force and, for the log, its state, labels and counts', async () => {
    const { el } = await open();
    expect(text(el.querySelector('h2'))).toBe(en.session_stability.heading);
    expect(text(el.querySelector('#session-stability-scope-note'))).toBe(
      en.session_stability.scope_note,
    );
    expect(text(el.querySelector('#session-stability-found'))).toBe('5');
    expect(text(el.querySelector('#session-stability-analyzed'))).toBe('3');
    expect(text(el.querySelector('#session-stability-not-analyzed'))).toBe(
      'Only 3 of 5 logs were analyzed; the others, in the order of their paths, were left out.',
    );
    expect(part(el, 'max-growth-bytes')).toBe('5 MB per minute');
    expect(part(el, 'max-growth-items')).toBe('10 per minute');
    const log = el.querySelector('li[data-log="0"]') as HTMLElement;
    expect(text(log.querySelector('h4'))).toBe('soak.session-stability.json');
    expect(text(log.querySelector('[data-state]'))).toContain(en.session_stability.state.ok);
    expect(text(log.querySelector('dl'))).toContain('Soak test, 60 minutes');
    expect(text(log.querySelector('dl'))).toContain('Godot 4.4');
    expect(text(log.querySelector('dl'))).toContain(en.session_stability.log.not_given);
    expect(part(log, 'declared-resources')).toBe('8');
    expect(part(log, 'samples')).toBe('2,100');
    expect(part(log, 'duration')).toBe('60 min');
    expect(part(log, 'warmup')).toBe('5 min');
    expect(text(log.querySelector('[data-part="resources-omitted"]'))).toBe(
      '2 more resources are not listed here; the resources with a finding come first.',
    );
    expect(text(el.querySelector('.card > p'))).toContain('at most 3 logs');
  });

  it('shows each resource with its rate beside its limit, its levels and the step, in the unit of the resource', async () => {
    const { el } = await open();
    const memory = resource(el, 0);
    expect(memory.getAttribute('aria-labelledby')).toBe('session-stability-resource-0-0');
    expect(part(memory, 'resource-id')).toBe('process_memory');
    expect(text(memory.querySelector('[data-trend]'))).toContain(
      en.session_stability.trend.growing,
    );
    expect(part(memory, 'kind')).toBe('Memory');
    expect(part(memory, 'unit')).toBe('Bytes');
    expect(part(memory, 'rate')).toBe('15 MB per minute');
    expect(part(memory, 'limit')).toBe('5 MB per minute');
    expect(part(memory, 'tail-rate')).toBe('15.2 MB per minute');
    expect(part(memory, 'start-level')).toBe('800 MB');
    expect(part(memory, 'end-level')).toBe('1.5 GB');
    expect(part(memory, 'peak-level')).toBe('1.5 GB');
    expect(part(memory, 'window')).toBe('55 min');
    expect(part(memory, 'window-samples')).toBe('331');
    expect(part(memory, 'bins')).toBe('32 of 32');
    expect(part(memory, 'longest-gap')).toBe('10 s');
    expect(part(memory, 'step')).toBe(en.session_stability.resource.no_step);
    expect(memory.querySelector('[data-part="gaps-note"]')).toBeNull();

    const step = resource(el, 1);
    expect(step.getAttribute('data-resource')).toBe('1');
    expect(text(step.querySelector('[data-trend]'))).toContain(en.session_stability.trend.step);
    expect(part(step, 'kind')).toBe('GPU memory');
    expect(part(step, 'step')).toBe('120 MB about 30 min into the session');
    expect(step.querySelector('[data-chart-part="step"]')).not.toBeNull();

    const handles = resource(el, 2);
    expect(part(handles, 'unit')).toBe('Units');
    expect(part(handles, 'rate')).toBe('-3 per minute');
    expect(part(handles, 'tail-rate')).toBe('-14 per minute');
    expect(part(handles, 'limit')).toBe('10 per minute');
    expect(part(handles, 'start-level')).toBe('200');
    expect(text(handles.querySelector('[data-trend]'))).toContain(
      en.session_stability.trend.recovered,
    );
  });

  it('marks the gaps and the empty slots of the chart, and has the same values in a table', async () => {
    const { el } = await open();
    const objects = resource(el, 4);
    expect(part(objects, 'gaps')).toBe('2');
    expect(part(objects, 'longest-gap')).toBe('90 s');
    expect(text(objects.querySelector('[data-part="gaps-note"]'))).toContain('2 gaps');
    expect(objects.querySelectorAll('[data-chart-part="empty-slot"]')).toHaveLength(3);
    expect(objects.querySelectorAll('[data-chart-part="line"]')).toHaveLength(3);
    const rows = all(objects, 'details[data-part="trend-table"] tbody tr');
    expect(rows).toHaveLength(32);
    expect(text(rows[3]!.querySelector('[data-part="slot-level"]'))).toBe(
      en.session_stability.trend_chart.no_samples,
    );
    expect(text(rows[0]!.querySelector('[data-part="slot-level"]'))).not.toBe(
      en.session_stability.trend_chart.no_samples,
    );
    const svg = objects.querySelector('svg') as SVGElement;
    expect(svg.getAttribute('role')).toBe('img');
    expect(svg.getAttribute('aria-label')).toContain('scene_objects');
    expect(svg.getAttribute('aria-label')).toContain(en.session_stability.trend.stable);
    const stepRows = all(resource(el, 1), 'tr[data-slot]');
    expect(stepRows.filter((row) => row.querySelector('[data-part="slot-step"]'))).toHaveLength(1);
    expect(resource(el, 1).querySelector('svg')?.getAttribute('aria-label')).toContain(
      'a step marked',
    );
  });

  it('shows a resource without enough evidence as not judged, never with a 0, and without a chart', async () => {
    const { el } = await open();
    const audio = resource(el, 5);
    expect(text(audio.querySelector('[data-trend]'))).toContain(
      en.session_stability.trend.not_judged,
    );
    for (const name of ['rate', 'limit', 'tail-rate', 'start-level', 'end-level', 'peak-level']) {
      expect(part(audio, name)).toBe(en.session_stability.not_judged);
    }
    expect(part(audio, 'window')).toBe('10 min');
    expect(part(audio, 'window-samples')).toBe('12');
    expect(part(audio, 'bins')).toBe('5 of 32');
    expect(audio.querySelector('svg')).toBeNull();
    expect(text(audio.querySelector('[data-part="resource-too-little"]'))).toBe(
      en.session_stability.resource.too_little_note,
    );
  });

  it('says what an empty log and an invalid log mean, and does not describe the invalid one', async () => {
    const { el } = await open();
    const states = all(el, 'li[data-log] [data-state]').map((one) =>
      one.getAttribute('data-state'),
    );
    expect(states).toEqual(['ok', 'empty', 'invalid']);
    const empty = el.querySelector('li[data-log="1"]') as HTMLElement;
    expect(text(empty.querySelector('[data-part="empty-note"]'))).toBe(
      en.session_stability.log.empty_note,
    );
    expect(empty.querySelector('li[data-resource]')).toBeNull();
    const invalid = el.querySelector('li[data-log="2"]') as HTMLElement;
    expect(text(invalid.querySelector('[data-part="invalid-note"]'))).toBe(
      en.session_stability.log.invalid_note,
    );
    expect(invalid.querySelector('dl')).toBeNull();
  });

  it('shows text from the log as plain text in a bidi isolate, never as markup', async () => {
    const { el } = await open(hostileLogs());
    const log = el.querySelector('li[data-log="0"]') as HTMLElement;
    expect(log.querySelector('b')).toBeNull();
    expect(log.querySelector('img')).toBeNull();
    expect(text(log.querySelector('dl'))).toContain('<b>x</b>');
    expect(log.querySelector('h4 bdi')).not.toBeNull();
    expect(text(log.querySelector('h4'))).toContain('<img src=x onerror=alert(1)>');
    expect(text(log.querySelector('dl'))).toContain('\uFFFD');
  });

  it('says when no log was found', async () => {
    const { el } = await open({ logsTotal: 1, logsAnalyzed: 1, thresholds: null, logs: [] });
    expect(text(el.querySelector('#session-stability-none'))).toBe(en.session_stability.none);
  });

  it('shows a trend or a state this build does not know with a generic label', async () => {
    const document = soakLogs();
    (document.logs[0] as { state: string }).state = 'half';
    const { el } = await open(document);
    expect(text(el.querySelector('[data-state="half"]'))).toContain(
      en.session_stability.state.unknown,
    );
  });

  it('shows a resource that was judged but has no series, without a chart', async () => {
    const document = soakLogs();
    document.logs[0]!.resources = [judged('x', { series: null })];
    const { el } = await open(document);
    expect(el.querySelector('svg')).toBeNull();
    expect(text(el.querySelector('[data-part="no-series"]'))).toBe(
      en.session_stability.resource.no_series,
    );
  });
});

describe('SessionStabilityPanel with only the structure (the rules are not written yet)', () => {
  it('shows every statistic as not judged, never as 0, and says that nothing passed', async () => {
    const { el } = await open(structureOnly());
    expect(text(el.querySelector('#session-stability-thresholds-not-judged'))).toContain(
      en.session_stability.thresholds.not_judged,
    );
    expect(el.querySelector('#session-stability-thresholds')).toBeNull();
    const first = resource(el, 0);
    expect(part(first, 'resource-id')).toBe('process_memory');
    expect(part(first, 'kind')).toBe('Memory');
    expect(part(first, 'window')).toBe('55 min');
    expect(part(first, 'step')).toBe(en.session_stability.not_judged);
    for (const name of ['rate', 'limit', 'tail-rate', 'start-level', 'end-level', 'peak-level']) {
      expect(part(first, name)).toBe(en.session_stability.not_judged);
    }
    expect(text(first.querySelector('[data-trend="null"]'))).toContain(
      en.session_stability.not_judged,
    );
    expect(first.querySelector('svg')).toBeNull();
    expect(el.querySelectorAll('[data-part="resource-not-judged"]')).toHaveLength(3);
  });
});

describe('SessionStabilityPanel in Portuguese', () => {
  it('writes the panel from the locale file and formats the numbers with the separators of the language', async () => {
    const { el, fixture } = await open();
    await TestBed.inject(I18nService).activate('pt-BR', false);
    await settle(fixture);
    expect(text(el.querySelector('h2'))).toBe(ptBR.session_stability.heading);
    expect(part(el, 'samples')).toBe('2.100');
    expect(part(resource(el, 0), 'rate')).toContain('por minuto');
    expect(text(resource(el, 0).querySelector('[data-trend]'))).toContain(
      ptBR.session_stability.trend.growing,
    );
  });
});

describe('SessionStabilityPanel loading and failing', () => {
  it('leaves the section out when the module has no result, without asking for one', async () => {
    const { el, api } = await open(soakLogs(), { hasResult: false });
    expect(el.querySelector('section')).toBeNull();
    expect(api.requests.filter((request) => request.path.endsWith('/result'))).toHaveLength(0);
  });

  it('leaves the section out for a result of a schema this build does not know', async () => {
    const { el } = await open(soakLogs(), { schema: 'session_stability.summary/2' });
    expect(el.querySelector('section')).toBeNull();
  });

  it('shows why the result could not be loaded and loads it again on Try again', async () => {
    const api = new MockApi({ empty: true });
    const project = api.addProject('Aurora');
    const run = api.addRun(project.id, {});
    api.setModuleResult(run.id, 'session_stability', soakLogs(), 'session_stability.summary/1');
    api.forceNext('getModuleResult', '404', 'moduleRunNotFound');
    const { el, fixture } = await renderComponent(SessionStabilityPanel, {
      api,
      inputs: { runId: run.id, row: { moduleId: 'session_stability', hasResult: true } },
    });
    await idle(fixture);
    expect(text(el.querySelector('[role="alert"]'))).toContain(en.session_stability.failed);
    (withText(el, 'button', en.common.retry) as HTMLButtonElement).click();
    await idle(fixture);
    expect(el.querySelector('[role="alert"]')).toBeNull();
    expect(text(el.querySelector('#session-stability-found'))).toBe('5');
  });

  it('shows an answer of the wrong shape as an unreadable answer, never as a broken template', async () => {
    const wrong = soakLogs() as unknown as { logs: { resources: { series: unknown }[] }[] };
    wrong.logs[0]!.resources[0]!.series = [1, 2, 3];
    const { el } = await open(wrong);
    expect(el.querySelector('li[data-log]')).toBeNull();
    expect(text(el.querySelector('[role="alert"]'))).toContain(
      en.client_errors.unreadable_response,
    );
  });

  it('reads the result of another run when the run changes, and nothing is left of the first', async () => {
    const { el, fixture, api, project } = await open(soakLogs());
    const second = api.addRun(project.id, {});
    api.setModuleResult(
      second.id,
      'session_stability',
      hostileLogs(),
      'session_stability.summary/1',
    );
    fixture.componentRef.setInput('runId', second.id);
    await until(fixture, () => text(el.querySelector('#session-stability-found')) === '1');
    expect(all(el, 'li[data-log]')).toHaveLength(1);
  });

  it('asks nothing before the shell says the backend is ready and forgets the result while it restarts', async () => {
    const desktop = createFakeDesktop();
    const { el, fixture, api } = await open(soakLogs(), { desktop });
    expect(api.requests).toHaveLength(0);
    expect(text(el.querySelector('[role="status"]'))).toContain(en.common.loading);
    desktop.emitStatus({ state: 'ready' } as never);
    await idle(fixture);
    expect(text(el.querySelector('#session-stability-found'))).toBe('5');
    desktop.emitStatus({ state: 'restarting', attempt: 1 } as never);
    await idle(fixture);
    expect(el.querySelector('#session-stability-found')).toBeNull();
    desktop.emitStatus({ state: 'ready' } as never);
    await idle(fixture);
    expect(text(el.querySelector('#session-stability-found'))).toBe('5');
  });

  it('emits when the user asks for the findings of the module', async () => {
    const { el, fixture } = await open();
    let asked = 0;
    fixture.componentInstance.showFindings.subscribe(() => (asked += 1));
    (el.querySelector('#session-stability-show-findings') as HTMLButtonElement).click();
    expect(asked).toBe(1);
  });
});
