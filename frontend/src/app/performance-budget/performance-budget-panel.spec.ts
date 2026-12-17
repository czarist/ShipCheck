import { TestBed } from '@angular/core/testing';
import { afterEach, describe, expect, it } from 'vitest';
import en from '../../locales/en.json';
import ptBR from '../../locales/pt-BR.json';
import { createFakeDesktop, renderComponent, settle } from '../../testing/harness';
import { API_EXAMPLES } from '../../testing/generated/api-examples';
import { MockApi } from '../../testing/mock-api';
import { all, idle, text, until, withText } from '../../testing/page-helpers';
import {
  brokenPlaytest,
  completePlaytest,
  mixedPlaytest,
  structureOnly,
} from '../../testing/performance-budget-fixtures';
import { I18nService } from '../i18n/i18n.service';
import { PerformanceBudgetPanel } from './performance-budget-panel';

afterEach(() => {
  document.body.innerHTML = '';
});

interface Setup {
  readonly schema?: string;
  readonly hasResult?: boolean;
  readonly desktop?: ReturnType<typeof createFakeDesktop>;
}

async function open(document: unknown = brokenPlaytest(), setup: Setup = {}) {
  const api = new MockApi({ empty: true });
  const project = api.addProject('Aurora');
  const run = api.addRun(project.id, {});
  api.setModuleResult(
    run.id,
    'performance_budget',
    document,
    setup.schema ?? 'performance_budget.summary/1',
  );
  const rendered = await renderComponent(PerformanceBudgetPanel, {
    api,
    ...(setup.desktop ? { desktop: setup.desktop } : {}),
    inputs: {
      runId: run.id,
      row: { moduleId: 'performance_budget', hasResult: setup.hasResult ?? true },
    },
  });
  await idle(rendered.fixture);
  return { ...rendered, api, run, project };
}

const scene = (el: HTMLElement, index: number) =>
  el.querySelector(`li[data-scene="${index}"]`) as HTMLElement;
const row = (root: ParentNode, name: string) =>
  root.querySelector(`tr[data-row="${name}"]`) as HTMLElement;
const cells = (root: ParentNode, name: string): string[] =>
  all(row(root, name), 'th, td').map((cell) => text(cell));

describe('PerformanceBudgetPanel with what the rules write (perf-broken)', () => {
  it('shows the totals, the budget in force and, for each capture, its state, labels and counts', async () => {
    const { el } = await open();
    expect(text(el.querySelector('h2'))).toBe(en.performance_budget.heading);
    expect(text(el.querySelector('#performance-budget-scope-note'))).toBe(
      en.performance_budget.scope_note,
    );
    expect(text(el.querySelector('#performance-budget-found'))).toBe('1');
    expect(text(el.querySelector('#performance-budget-analyzed'))).toBe('1');
    expect(el.querySelector('#performance-budget-not-analyzed')).toBeNull();
    expect(text(el.querySelector('#performance-budget-thresholds'))).toBe(
      'Minimum FPS30Longest time under that FPS (ms)1,000A frame is a spike from (ms)100Spikes allowed per scene0',
    );
    const capture = el.querySelector('li[data-capture="0"]') as HTMLElement;
    expect(text(capture.querySelector('h4'))).toBe('playtest.perf-capture.json');
    expect(text(capture.querySelector('[data-state]'))).toContain(en.performance_budget.state.ok);
    const details = text(capture.querySelector('dl'));
    expect(details).toContain('Racer playtest');
    expect(details).toContain('godot 4.4');
    expect(details).toContain('Steam Deck');
    expect(details).toContain('Draw calls and Memory');
    expect(details).toContain('3,250');
    expect(details).toContain('69.3 s');
    expect(details).not.toContain(en.performance_budget.capture.unscoped);
  });

  it('writes a card for each scene, in the order of the document, each number beside the budget in force', async () => {
    const { el } = await open();
    expect(all(el, 'li[data-scene]').map((card) => text(card.querySelector('h6')))).toEqual([
      'Scene \u2068forest\u2069',
      'Scene \u2068boss_arena\u2069',
      'Scene \u2068menu\u2069',
    ]);
    const boss = scene(el, 1);
    expect(text(boss.querySelector('[data-part="scene-facts"]'))).toBe(
      '1 visit, 1,000 frames, 23 s of play.',
    );
    expect(cells(boss, 'frame-time-p95')).toEqual([
      'Frame time, 95th percentile',
      '40 ms (25 FPS)',
      'No limit of its own',
    ]);
    expect(cells(boss, 'low-fps')).toEqual([
      'Stretches under the FPS budget',
      '1 stretch; longest 6,320 ms, lowest 25 FPS; first at frame 2,652, 53,340 ms',
      'At least 45 FPS, for no longer than 2,000 ms in a row',
    ]);
    expect(cells(boss, 'spikes')[1]).toBe('No spike');
    expect(cells(boss, 'draw-calls')).toEqual([
      'Draw calls per frame',
      'Median 1,800, 95th percentile 3,400, peak 3,400',
      'At most 3,000 (95th percentile)',
    ]);
    expect(cells(boss, 'memory-peak')).toEqual(['Memory, peak', '900 MB', 'At most 2 GB']);
    expect(cells(boss, 'memory-growth')).toEqual([
      'Memory growth within a visit',
      'No growth measured',
      'No limit set',
    ]);
    expect(cells(boss, 'gaps')[1]).toBe('1 gap; longest 1,000 ms');
    const forest = scene(el, 0);
    expect(cells(forest, 'spikes')).toEqual([
      'Frame-time spikes',
      '2 frames; worst 150 ms',
      'At most 0 frames over 100 ms',
    ]);
    expect(cells(forest, 'low-fps')[1]).toBe('No stretch under the budget');
    expect(cells(forest, 'memory-growth')[1]).toBe('150 MB per minute, from 604 MB to 694 MB');
    expect(cells(forest, 'memory-growth')[2]).toBe('At most 60 MB per minute');
    expect(cells(forest, 'gaps')[1]).toBe('No gap');
  });

  it('says "not measured" for a metric the capture does not have, never 0', async () => {
    const { el } = await open();
    const menu = scene(el, 2);
    expect(cells(menu, 'draw-calls')[1]).toBe(en.performance_budget.not_measured);
    expect(cells(menu, 'memory-peak')[1]).toBe(en.performance_budget.not_measured);
    expect(cells(menu, 'memory-growth')[1]).toBe(en.performance_budget.not_measured);
    expect(cells(menu, 'draw-calls')[2]).toBe(en.performance_budget.budget.off);
  });

  it('draws the heatmap of the stretches and the timeline of each scene, and says when a scene has no stretch', async () => {
    const { el } = await open();
    const boss = scene(el, 1);
    expect(boss.querySelectorAll('svg[data-chart="low-fps-heatmap"]')).toHaveLength(1);
    expect(boss.querySelectorAll('svg[data-chart="frame-timeline"]')).toHaveLength(1);
    expect(text(boss.querySelector('[data-section="heatmap"] h6'))).toBe(
      en.performance_budget.heatmap.heading,
    );
    expect(scene(el, 0).querySelector('svg[data-chart="low-fps-heatmap"]')).toBeNull();
    expect(text(scene(el, 0).querySelector('[data-part="heatmap-none"]'))).toBe(
      en.performance_budget.heatmap.none,
    );
  });

  it('names the table of a scene, which is reached by the keyboard', async () => {
    const { el } = await open();
    const region = scene(el, 1).querySelector('[role="region"]') as HTMLElement;
    expect(region.getAttribute('tabindex')).toBe('0');
    expect(region.getAttribute('aria-label')).toBe(
      'Measurements of the scene \u2068boss_arena\u2069, each beside its budget',
    );
  });

  it('asks the backend for the findings of the module on the button', async () => {
    const { el, fixture } = await open();
    let asked = 0;
    fixture.componentInstance.showFindings.subscribe(() => (asked += 1));
    (withText(el, 'button', en.performance_budget.show_findings) as HTMLButtonElement).click();
    expect(asked).toBe(1);
  });

  it('writes a complete result as a result: no stretch, no spike, nothing over', async () => {
    const { el } = await open(completePlaytest());
    for (const index of [0, 1, 2]) {
      expect(cells(scene(el, index), 'low-fps')[1]).toBe('No stretch under the budget');
      expect(cells(scene(el, index), 'spikes')[1]).toBe('No spike');
      expect(cells(scene(el, index), 'gaps')[1]).toBe('No gap');
    }
  });

  it('writes the numbers and the words in the language of the page, which changes at run time', async () => {
    const { el, fixture } = await open();
    await TestBed.inject(I18nService).activate('pt-BR', false);
    await settle(fixture);
    expect(text(el.querySelector('h2'))).toBe(ptBR.performance_budget.heading);
    expect(cells(scene(el, 1), 'low-fps')[2]).toBe(
      'No mínimo 45 FPS, por no máximo 2.000 ms seguidos',
    );
    expect(cells(scene(el, 1), 'frame-time-p95')[1]).toBe('40 ms (25 FPS)');
  });
});

describe('PerformanceBudgetPanel with a judged scene whose statistics are missing', () => {
  it('keeps the frame-time rows and says "not measured" in them, never 0', async () => {
    const document = brokenPlaytest();
    document.captures[0]!.scenes[2]!.frameTimeUs = null;
    document.captures[0]!.scenes[2]!.strip = null;
    const { el } = await open(document);
    const menu = scene(el, 2);
    for (const name of ['frame-time-p50', 'frame-time-p95', 'frame-time-p99', 'frame-time-max'])
      expect(cells(menu, name)[1]).toBe(en.performance_budget.not_measured);
    expect(menu.querySelector('svg[data-chart="frame-timeline"]')).toBeNull();
    expect(cells(scene(el, 1), 'frame-time-max')[1]).toBe('40 ms (25 FPS)');
  });

  it('writes the limits of a run from the constants of the document, in the note', async () => {
    const { el } = await open();
    expect(el.textContent).toContain('at most 6 captures');
    expect(el.textContent).toContain('at most 3 scenes of each');
  });
});

describe('PerformanceBudgetPanel with the example of the contract (what the backend writes)', () => {
  it('reads the document of the API example without a problem, with a table and a timeline for every scene', async () => {
    const example = API_EXAMPLES.getModuleResult['200'].recordedPlaytest.document;
    const { el } = await open(example);
    expect(el.querySelector('[role="alert"]')).toBeNull();
    const scenes = example.captures[0].scenes.length;
    expect(all(el, 'li[data-scene]')).toHaveLength(scenes);
    expect(text(el.querySelector('#performance-budget-found'))).toBe('1');
  });
});

describe('PerformanceBudgetPanel with what B14 writes (every statistic null: not judged)', () => {
  it('says "not judged", with no number and no zero, for the budget and for every scene', async () => {
    const { el } = await open(structureOnly());
    expect(el.querySelector('#performance-budget-thresholds')).toBeNull();
    expect(text(el.querySelector('#performance-budget-thresholds-not-judged'))).toContain(
      en.performance_budget.thresholds.not_judged,
    );
    const card = scene(el, 0);
    expect(text(card.querySelector('h6'))).toBe('Scene \u2068session\u2069');
    expect(text(card.querySelector('[data-part="scene-facts"]'))).toBe(
      '1 visit, 3,250 frames, 65 s of play.',
    );
    expect(text(card.querySelector('[data-part="not-judged"]'))).toBe(
      en.performance_budget.scene.not_judged,
    );
    expect(card.querySelector('table')).toBeNull();
    expect(card.querySelector('svg')).toBeNull();
    expect(text(card)).not.toMatch(/\b0 ms|\b0 FPS/);
  });
});

describe('PerformanceBudgetPanel with every state at once', () => {
  it('shows the captures that were not judged as such, hostile text as plain text, and what was left out', async () => {
    const { el } = await open(mixedPlaytest());
    expect(text(el.querySelector('#performance-budget-not-analyzed'))).toBe(
      'Only 3 of 8 captures were analyzed; the others, in the order of their paths, were left out.',
    );
    const [ok, empty, invalid] = all(el, 'li[data-capture]');
    expect(ok?.querySelector('b, img')).toBeNull();
    expect(text(ok?.querySelector('dl'))).toContain('<b>Boss fight</b>');
    expect(text(ok?.querySelector('dl'))).toContain('<img src=x onerror=alert(1)>');
    expect(text(ok?.querySelector('dl'))).toContain(en.performance_budget.capture.unscoped);
    expect(text(ok?.querySelector('[data-part="scenes-omitted"]'))).toBe(
      '2 more scenes are not listed here.',
    );
    expect(text(empty?.querySelector('[role="note"]'))).toBe(
      en.performance_budget.capture.empty_note,
    );
    expect(text(empty?.querySelector('[data-state]'))).toContain(en.performance_budget.state.empty);
    expect(text(invalid?.querySelector('[role="note"]'))).toBe(
      en.performance_budget.capture.invalid_note,
    );
    expect(invalid?.querySelector('table')).toBeNull();
    expect(text(invalid?.querySelector('[data-state]'))).toContain(
      en.performance_budget.state.invalid,
    );
  });

  it('keeps the first stretches of a scene that has more, and leaves an empty slice empty', async () => {
    const { el } = await open(mixedPlaytest());
    const first = el.querySelector('li[data-scene="0"]') as HTMLElement;
    expect(all(first, '[data-chart="low-fps-heatmap"] rect')).toHaveLength(5);
    expect(text(first.querySelector('[data-chart-part="more"]'))).toBe(
      '7 stretches were counted; the first 4 are shown.',
    );
    expect(all(first, '[data-chart="frame-timeline"] rect')).toHaveLength(14);
  });

  it('is a plain list when there is no capture, and says so', async () => {
    const { el } = await open({
      ...brokenPlaytest(),
      capturesTotal: 0,
      capturesAnalyzed: 0,
      captures: [],
    });
    expect(text(el.querySelector('#performance-budget-none'))).toBe(en.performance_budget.none);
  });
});

describe('PerformanceBudgetPanel loading and failing', () => {
  it('leaves the section out when the module has no result', async () => {
    const { el, api } = await open(brokenPlaytest(), { hasResult: false });
    expect(el.querySelector('section')).toBeNull();
    expect(api.requests.filter((request) => request.path.endsWith('/result'))).toHaveLength(0);
  });

  it('leaves the section out for a result of a schema this build does not know', async () => {
    const { el } = await open(brokenPlaytest(), { schema: 'performance_budget.summary/2' });
    expect(el.querySelector('section')).toBeNull();
  });

  it('shows why the result could not be loaded and loads it again on Try again', async () => {
    const api = new MockApi({ empty: true });
    const project = api.addProject('Aurora');
    const run = api.addRun(project.id, {});
    api.setModuleResult(
      run.id,
      'performance_budget',
      brokenPlaytest(),
      'performance_budget.summary/1',
    );
    api.forceNext('getModuleResult', '404', 'moduleRunNotFound');
    const { el, fixture } = await renderComponent(PerformanceBudgetPanel, {
      api,
      inputs: { runId: run.id, row: { moduleId: 'performance_budget', hasResult: true } },
    });
    await idle(fixture);
    expect(text(el.querySelector('[role="alert"]'))).toContain(en.performance_budget.failed);
    (withText(el, 'button', en.common.retry) as HTMLButtonElement).click();
    await idle(fixture);
    expect(el.querySelector('[role="alert"]')).toBeNull();
    expect(text(el.querySelector('#performance-budget-found'))).toBe('1');
  });

  it('shows an answer of the wrong shape as an unreadable answer, never as a broken template', async () => {
    const wrong = brokenPlaytest() as unknown as {
      captures: { scenes: { strip: unknown }[] }[];
    };
    wrong.captures[0]!.scenes[0]!.strip = { avgUs: [1], maxUs: [1] };
    const { el } = await open(wrong);
    expect(el.querySelector('li[data-capture]')).toBeNull();
    expect(text(el.querySelector('[role="alert"]'))).toContain(
      en.client_errors.unreadable_response,
    );
  });

  it('reads the result of another run when the run changes, and nothing is left of the first', async () => {
    const { el, fixture, api, project } = await open(brokenPlaytest());
    const second = api.addRun(project.id, {});
    api.setModuleResult(
      second.id,
      'performance_budget',
      mixedPlaytest(),
      'performance_budget.summary/1',
    );
    fixture.componentRef.setInput('runId', second.id);
    await until(fixture, () => text(el.querySelector('#performance-budget-found')) === '8');
    expect(all(el, 'li[data-capture]')).toHaveLength(3);
  });

  it('asks nothing before the shell says the backend is ready and forgets the result while it restarts', async () => {
    const desktop = createFakeDesktop();
    const { el, fixture, api } = await open(brokenPlaytest(), { desktop });
    expect(api.requests).toHaveLength(0);
    expect(text(el.querySelector('[role="status"]'))).toContain(en.common.loading);
    desktop.emitStatus({ state: 'ready' } as never);
    await idle(fixture);
    expect(text(el.querySelector('#performance-budget-found'))).toBe('1');
    desktop.emitStatus({ state: 'restarting', attempt: 1 } as never);
    await idle(fixture);
    expect(el.querySelector('#performance-budget-found')).toBeNull();
    desktop.emitStatus({ state: 'ready' } as never);
    await idle(fixture);
    expect(text(el.querySelector('#performance-budget-found'))).toBe('1');
  });
});
