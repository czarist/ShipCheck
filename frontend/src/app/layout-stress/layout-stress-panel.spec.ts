import { TestBed } from '@angular/core/testing';
import { afterEach, describe, expect, it } from 'vitest';
import en from '../../locales/en.json';
import ptBR from '../../locales/pt-BR.json';
import { createFakeDesktop, renderComponent, settle } from '../../testing/harness';
import {
  brokenExports,
  completeExports,
  mixedExports,
  structureOnly,
} from '../../testing/layout-stress-fixtures';
import { MockApi } from '../../testing/mock-api';
import { all, idle, text, until, withText } from '../../testing/page-helpers';
import { I18nService } from '../i18n/i18n.service';
import { LayoutStressPanel } from './layout-stress-panel';

afterEach(() => {
  document.body.innerHTML = '';
});

interface Setup {
  readonly schema?: string;
  readonly hasResult?: boolean;
  readonly desktop?: ReturnType<typeof createFakeDesktop>;
}

async function open(document: unknown = brokenExports(), setup: Setup = {}) {
  const api = new MockApi({ empty: true });
  const project = api.addProject('Aurora');
  const run = api.addRun(project.id, {});
  api.setModuleResult(run.id, 'layout_stress', document, setup.schema ?? 'layout_stress.summary/1');
  const rendered = await renderComponent(LayoutStressPanel, {
    api,
    ...(setup.desktop ? { desktop: setup.desktop } : {}),
    inputs: {
      runId: run.id,
      row: { moduleId: 'layout_stress', hasResult: setup.hasResult ?? true },
    },
  });
  await idle(rendered.fixture);
  return { ...rendered, api, run, project };
}

const layout = (el: ParentNode, index: number) =>
  el.querySelector(`li[data-layout="${index}"]`) as HTMLElement;
const part = (root: ParentNode, name: string) => text(root.querySelector(`[data-part="${name}"]`));
const row = (root: ParentNode, index: number) =>
  root.querySelector(`tr[data-item="${index}"]`) as HTMLElement;

describe('LayoutStressPanel with what the rules write (layout-broken)', () => {
  it('shows the totals, the level in force with what it requires and, for the export, its state, labels and counts', async () => {
    const { el } = await open();
    expect(text(el.querySelector('h2'))).toBe(en.layout_stress.heading);
    expect(text(el.querySelector('#layout-stress-scope-note'))).toBe(en.layout_stress.scope_note);
    expect(text(el.querySelector('#layout-stress-found'))).toBe('1');
    expect(text(el.querySelector('#layout-stress-analyzed'))).toBe('1');
    expect(el.querySelector('#layout-stress-not-analyzed')).toBeNull();
    expect(part(el, 'level')).toBe('AA');
    expect(part(el, 'min-target')).toBe('24 px');
    expect(part(el, 'overlap-min')).toBe('10%');
    const entry = el.querySelector('li[data-export="0"]') as HTMLElement;
    expect(text(entry.querySelector('h4'))).toBe('layouts.layout-stress.json');
    expect(text(entry.querySelector('[data-state]'))).toContain(en.layout_stress.state.ok);
    expect(text(entry.querySelector('dl'))).toContain('Inventory and HUD, stressed');
    expect(text(entry.querySelector('dl'))).toContain('Engine' + en.layout_stress.export.not_given);
    expect(part(entry, 'layouts-total')).toBe('4');
    expect(part(entry, 'elements-total')).toBe('21');
    expect(part(entry, 'judged-elements')).toBe('16');
    expect(part(entry, 'interactive-elements')).toBe('11');
    expect(part(entry, 'decor-elements')).toBe('2');
    expect(part(entry, 'failing-elements')).toBe('11');
  });

  it('shows how many findings each rule has, one row per rule of issueBits', async () => {
    const { el } = await open();
    const entry = el.querySelector('li[data-export="0"]') as HTMLElement;
    const counts = {
      offscreen: '1',
      outside_viewport: '2',
      outside_safe_area: '1',
      clipped: '1',
      overlap: '1',
      covered: '1',
      too_small: '2',
      text_overflow: '1',
    };
    for (const [rule, count] of Object.entries(counts))
      expect(part(entry, `rule-${rule}`), rule).toBe(count);
    expect(
      text(entry.querySelector('[data-part="rule-too_small"]')?.previousElementSibling ?? null),
    ).toBe('Findings: Touch target too small');
  });

  it('describes each layout, the failing ones first as the document orders them, with the viewport and the safe area', async () => {
    const { el } = await open();
    expect(all(el, 'li[data-layout]')).toHaveLength(4);
    const first = layout(el, 0);
    expect(text(first.querySelector('h6'))).toBe('Screen ⁨inventory⁩ at 3,440 by 1,440 pixels');
    expect(part(first, 'layout-viewport')).toBe('3,440 by 1,440 pixels');
    expect(part(first, 'layout-safe-area')).toBe('x 120, y 0, 3,200 by 1,440 pixels');
    expect(part(first, 'layout-judged')).toBe('4');
    expect(part(first, 'layout-failing')).toBe('3');
    const third = layout(el, 2);
    expect(part(third, 'layout-safe-area')).toBe(en.layout_stress.layout.safe_area_none);
    expect(el.querySelector('[data-part="layouts-omitted"]')).toBeNull();
  });

  it('draws the failing elements to scale, numbered, and says the same in a table with the rules in words', async () => {
    const { el } = await open();
    const first = layout(el, 0);
    const svg = first.querySelector('svg[data-chart="layout-figure"]') as SVGElement;
    expect(svg.getAttribute('role')).toBe('img');
    expect(svg.getAttribute('aria-label')).toContain('⁨inventory⁩');
    expect(svg.getAttribute('aria-label')).toContain('3 elements with a problem');
    // The item at -20 is partly outside: the picture reaches out to show it.
    expect(svg.getAttribute('viewBox')).toBe('-20 0 3600 1440');
    expect(all(svg, 'rect[data-chart-part="box"]')).toHaveLength(3);
    expect(svg.querySelector('rect[data-chart-part="safe-area"]')?.getAttribute('width')).toBe(
      '3200',
    );
    expect(all(svg, 'text[data-chart-part="box-number"]').map((one) => text(one))).toEqual([
      '1',
      '2',
      '3',
    ]);
    expect(text(first.querySelector('figcaption'))).toBe(en.layout_stress.figure.legend);
    expect(text(first.querySelector('caption'))).toBe(en.layout_stress.items.caption);
    expect(all(first, 'tr[data-item]')).toHaveLength(3);
    const use = row(first, 2);
    expect(part(use, 'item-id')).toBe('use_button');
    expect(part(use, 'item-kind')).toBe('Button (interactive)');
    expect(part(use, 'item-box')).toBe('3,400, 1,040, 180, 56');
    expect(all(use, 'li[data-issue]').map((one) => one.getAttribute('data-issue'))).toEqual([
      'outside_viewport',
      'clipped',
    ]);
    expect(text(use.querySelector('[data-part="item-problems"]'))).toContain(
      en.layout_stress.issue.clipped,
    );
    expect(part(row(first, 0), 'item-kind')).toBe('Text');
    // A non-interactive element is drawn with a dashed edge, never by colour alone.
    expect(svg.querySelectorAll('rect[data-interactive="false"]')).toHaveLength(2);
    expect(
      svg.querySelector('rect[data-interactive="false"]')?.getAttribute('stroke-dasharray'),
    ).toBe('2 3');
    expect(
      svg.querySelector('rect[data-interactive="true"]')?.hasAttribute('stroke-dasharray'),
    ).toBe(false);
  });

  it('says how many failing elements a layout leaves out, and draws no figure for a layout with none', async () => {
    const { el } = await open();
    const hud = layout(el, 1);
    expect(text(hud.querySelector('[data-part="items-omitted"]'))).toBe(
      '3 more elements are not listed here.',
    );
    expect(all(hud, 'tr[data-item]')).toHaveLength(4);
    const clean = layout(el, 3);
    expect(clean.querySelector('svg')).toBeNull();
    expect(text(clean.querySelector('[data-part="items-none"]'))).toBe(en.layout_stress.items.none);
  });

  it('asks the backend for the findings of the module on the button', async () => {
    const { el, fixture } = await open();
    let asked = 0;
    fixture.componentInstance.showFindings.subscribe(() => (asked += 1));
    (withText(el, 'button', en.layout_stress.show_findings) as HTMLButtonElement).click();
    expect(asked).toBe(1);
  });

  it('writes the limits of a run from the constants of the document, in the note', async () => {
    const { el } = await open();
    expect(el.textContent).toContain('at most 4 exports');
    expect(el.textContent).toContain('at most 8 layouts of each');
    expect(el.textContent).toContain('at most 4 elements with a problem of each layout');
  });

  it('writes the numbers and the words in the language of the page, which changes at run time', async () => {
    const { el, fixture } = await open();
    await TestBed.inject(I18nService).activate('pt-BR', false);
    await settle(fixture);
    expect(text(el.querySelector('h2'))).toBe(ptBR.layout_stress.heading);
    expect(part(layout(el, 0), 'layout-viewport')).toBe('3.440 por 1.440 pixels');
    expect(part(row(layout(el, 0), 2), 'item-kind')).toContain(ptBR.layout_stress.kind.button);
    expect(text(el.querySelector('[data-issue="clipped"]'))).toBe(ptBR.layout_stress.issue.clipped);
  });
});

describe('LayoutStressPanel with the result before the rules (every statistic null)', () => {
  it('says "not judged" for each number and never 0, and describes no layout', async () => {
    const { el } = await open(structureOnly());
    expect(el.querySelector('#layout-stress-thresholds')).toBeNull();
    expect(text(el.querySelector('#layout-stress-thresholds-not-judged'))).toBe(
      en.layout_stress.thresholds.not_judged,
    );
    const entry = el.querySelector('li[data-export="0"]') as HTMLElement;
    expect(part(entry, 'failing-elements')).toBe(en.layout_stress.not_judged);
    for (const rule of ['offscreen', 'outside_viewport', 'covered', 'text_overflow'])
      expect(part(entry, `rule-${rule}`), rule).toBe(en.layout_stress.not_judged);
    expect(part(entry, 'layouts-total')).toBe('4');
    expect(text(entry.querySelector('[data-part="export-not-judged"]'))).toBe(
      en.layout_stress.export.not_judged,
    );
    expect(entry.querySelector('li[data-layout]')).toBeNull();
    expect(entry.querySelector('svg')).toBeNull();
  });
});

describe('LayoutStressPanel with a run that has every state', () => {
  it('shows the exports left out of the run, an empty and an invalid export, and the layouts that the lists leave out', async () => {
    const { el } = await open(mixedExports());
    expect(text(el.querySelector('#layout-stress-found'))).toBe('6');
    expect(text(el.querySelector('#layout-stress-analyzed'))).toBe('4');
    expect(text(el.querySelector('#layout-stress-not-analyzed'))).toContain('Only 4 of 6');
    const states = all(el, 'li[data-export] [data-state]').map((one) =>
      one.getAttribute('data-state'),
    );
    expect(states).toEqual(['ok', 'empty', 'invalid', 'ok']);
    const empty = el.querySelector('li[data-export="1"]') as HTMLElement;
    expect(text(empty.querySelector('[data-part="empty-note"]'))).toBe(
      en.layout_stress.export.empty_note,
    );
    expect(part(empty, 'failing-elements')).toBe('0');
    expect(part(empty, 'rule-covered')).toBe('0');
    const invalid = el.querySelector('li[data-export="2"]') as HTMLElement;
    expect(text(invalid.querySelector('[data-part="invalid-note"]'))).toBe(
      en.layout_stress.export.invalid_note,
    );
    expect(invalid.querySelector('dl')).toBeNull();
    const hostile = el.querySelector('li[data-export="0"]') as HTMLElement;
    expect(text(hostile.querySelector('[data-part="layouts-omitted"]'))).toBe(
      '3 more layouts are not listed here; the layouts with a problem come first.',
    );
  });

  it('shows text from the export as plain text in a bidi isolate, never as markup', async () => {
    const { el } = await open(mixedExports());
    const hostile = el.querySelector('li[data-export="0"]') as HTMLElement;
    expect(hostile.querySelector('b')).toBeNull();
    expect(text(hostile.querySelector('dl'))).toContain('<b>x</b>');
    expect(hostile.querySelectorAll('bdi').length).toBeGreaterThan(2);
    expect(hostile.querySelector('h4 bdi')).not.toBeNull();
    const title = text(hostile.querySelector('li[data-layout] h6'));
    expect(title).toContain('�');
    expect(title).not.toContain('⁦');
    expect(hostile.querySelector('td[data-part="item-id"] bdi')).not.toBeNull();
  });

  it('says when no export was found', async () => {
    const { el } = await open({
      exportsTotal: 1,
      exportsAnalyzed: 1,
      thresholds: null,
      exports: [],
    });
    expect(text(el.querySelector('#layout-stress-none'))).toBe(en.layout_stress.none);
  });

  it('shows the stricter level and what it requires, and an export with nothing wrong', async () => {
    const strict = await open(completeExports());
    expect(part(strict.el, 'level')).toBe('AAA');
    expect(part(strict.el, 'min-target')).toBe('44 px');
    expect(part(strict.el, 'failing-elements')).toBe('0');
    expect(part(strict.el, 'layout-safe-area')).toBe('x 96, y 54, 1,728 by 972 pixels');
    expect(strict.el.querySelector('svg')).toBeNull();
  });

  it('shows an export of a state it does not know with the generic label', async () => {
    const document = brokenExports();
    (document.exports[0] as { state: string }).state = 'half';
    const { el } = await open(document);
    expect(text(el.querySelector('[data-state="half"]'))).toContain(en.layout_stress.state.unknown);
  });
});

describe('LayoutStressPanel loading and failing', () => {
  it('leaves the section out when the module has no result, without asking for one', async () => {
    const { el, api } = await open(brokenExports(), { hasResult: false });
    expect(el.querySelector('section')).toBeNull();
    expect(api.requests.filter((request) => request.path.endsWith('/result'))).toHaveLength(0);
  });

  it('leaves the section out for a result of a schema this build does not know', async () => {
    const { el } = await open(brokenExports(), { schema: 'layout_stress.summary/2' });
    expect(el.querySelector('section')).toBeNull();
  });

  it('shows why the result could not be loaded and loads it again on Try again', async () => {
    const api = new MockApi({ empty: true });
    const project = api.addProject('Aurora');
    const run = api.addRun(project.id, {});
    api.setModuleResult(run.id, 'layout_stress', brokenExports(), 'layout_stress.summary/1');
    api.forceNext('getModuleResult', '404', 'moduleRunNotFound');
    const { el, fixture } = await renderComponent(LayoutStressPanel, {
      api,
      inputs: { runId: run.id, row: { moduleId: 'layout_stress', hasResult: true } },
    });
    await idle(fixture);
    expect(text(el.querySelector('[role="alert"]'))).toContain(en.layout_stress.failed);
    (withText(el, 'button', en.common.retry) as HTMLButtonElement).click();
    await idle(fixture);
    expect(el.querySelector('[role="alert"]')).toBeNull();
    expect(text(el.querySelector('#layout-stress-found'))).toBe('1');
  });

  it('shows an answer of the wrong shape as an unreadable answer, never as a broken template', async () => {
    const wrong = brokenExports() as unknown as { exports: { layouts: { width: unknown }[] }[] };
    wrong.exports[0]!.layouts[0]!.width = '3440';
    const { el } = await open(wrong);
    expect(el.querySelector('li[data-export]')).toBeNull();
    expect(text(el.querySelector('[role="alert"]'))).toContain(
      en.client_errors.unreadable_response,
    );
  });

  it('reads the result of another run when the run changes, and nothing is left of the first', async () => {
    const { el, fixture, api, project } = await open(brokenExports());
    const second = api.addRun(project.id, {});
    api.setModuleResult(second.id, 'layout_stress', mixedExports(), 'layout_stress.summary/1');
    fixture.componentRef.setInput('runId', second.id);
    await until(fixture, () => text(el.querySelector('#layout-stress-found')) === '6');
    expect(all(el, 'li[data-export]')).toHaveLength(4);
  });

  it('asks nothing before the shell says the backend is ready and forgets the result while it restarts', async () => {
    const desktop = createFakeDesktop();
    const { el, fixture, api } = await open(brokenExports(), { desktop });
    expect(api.requests).toHaveLength(0);
    expect(text(el.querySelector('[role="status"]'))).toContain(en.common.loading);
    desktop.emitStatus({ state: 'ready' } as never);
    await idle(fixture);
    expect(text(el.querySelector('#layout-stress-found'))).toBe('1');
    desktop.emitStatus({ state: 'restarting', attempt: 1 } as never);
    await idle(fixture);
    expect(el.querySelector('#layout-stress-found')).toBeNull();
    desktop.emitStatus({ state: 'ready' } as never);
    await idle(fixture);
    expect(text(el.querySelector('#layout-stress-found'))).toBe('1');
  });
});
