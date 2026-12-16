import { afterEach, describe, expect, it } from 'vitest';
import en from '../../locales/en.json';
import ptBR from '../../locales/pt-BR.json';
import { createFakeDesktop, renderComponent, settle } from '../../testing/harness';
import {
  mixedSession,
  recordedSession,
  structureOnly,
} from '../../testing/input-sequence-fixtures';
import { MockApi } from '../../testing/mock-api';
import { all, idle, text, until, withText } from '../../testing/page-helpers';
import { I18nService } from '../i18n/i18n.service';
import { TestBed } from '@angular/core/testing';
import type { InputSequenceSummary } from '../api/models';
import { InputSequencePanel } from './input-sequence-panel';

afterEach(() => {
  document.body.innerHTML = '';
});

interface Setup {
  readonly document?: unknown;
  readonly schema?: string;
  readonly hasResult?: boolean;
  readonly hint?: string;
  readonly desktop?: ReturnType<typeof createFakeDesktop>;
}

async function open(document: unknown = structureOnly(), setup: Setup = {}) {
  const api = new MockApi({ empty: true });
  const project = api.addProject('Aurora');
  const run = api.addRun(project.id, {});
  api.setModuleResult(
    run.id,
    'input_sequence',
    document,
    setup.schema ?? 'input_sequence.summary/1',
  );
  const rendered = await renderComponent(InputSequencePanel, {
    api,
    ...(setup.hint ? { hint: setup.hint } : {}),
    ...(setup.desktop ? { desktop: setup.desktop } : {}),
    inputs: {
      runId: run.id,
      row: { moduleId: 'input_sequence', hasResult: setup.hasResult ?? true },
    },
  });
  await idle(rendered.fixture);
  return { ...rendered, api, run, project };
}

const card = (el: HTMLElement, index: number) =>
  el.querySelector(`li[data-recording="${index}"]`) as HTMLElement;
const dd = (root: ParentNode, term: string): string => {
  const dt = withText(root, 'dt', term) as HTMLElement;
  return text(dt.nextElementSibling);
};

describe('InputSequencePanel what B10 writes (statistics and thresholds null)', () => {
  it('shows the totals, and for each recording its state, name, counts, duration, devices and controls', async () => {
    const { el } = await open();
    expect(text(el.querySelector('h2'))).toBe(en.input_sequence.heading);
    expect(text(el.querySelector('#input-sequence-scope-note'))).toBe(en.input_sequence.scope_note);
    expect(text(el.querySelector('#input-sequence-found'))).toBe('1');
    expect(text(el.querySelector('#input-sequence-analyzed'))).toBe('1');
    expect(el.querySelector('#input-sequence-not-analyzed')).toBeNull();
    expect(el.querySelector('#input-sequence-thresholds')).toBeNull();
    const first = card(el, 0);
    expect(text(first.querySelector('h4'))).toBe('session-a.input-sequence.json');
    expect(text(first.querySelector('[data-state]'))).toContain(en.input_sequence.state.ok);
    expect(dd(first, en.input_sequence.recording.name)).toBe('Racer calibration');
    expect(dd(first, en.input_sequence.recording.profile)).toBe('aggressive dead zone');
    expect(dd(first, en.input_sequence.recording.events)).toBe('91');
    expect(dd(first, en.input_sequence.recording.applied)).toBe('59');
    expect(dd(first, en.input_sequence.recording.duration)).toBe('58.1 s');
    expect(dd(first, en.input_sequence.recording.devices)).toBe(
      '\u2068pad\u2069 (Gamepad): 1 control',
    );
  });

  it('says "not measured" for every statistic and never writes 0 or a dash for it', async () => {
    const { el } = await open();
    const cells = all(card(el, 0), '.overflow-x-auto tbody td').map((cell) => text(cell));
    // control, type, raw rows, answer rows, then the five measurements
    expect(cells.slice(0, 4)).toEqual(['left_x', en.input_sequence.control_type.axis, '91', '59']);
    expect(cells.slice(4)).toEqual(Array(5).fill(en.input_sequence.controls.not_measured));
  });
});

describe('InputSequencePanel what B11 adds (statistics and thresholds)', () => {
  it('shows the eight thresholds of the run and the measurements of each control', async () => {
    const { el } = await open(recordedSession());
    const list = el.querySelector('#input-sequence-thresholds') as HTMLElement;
    const terms = all(list, 'dt').map((dt) => text(dt));
    expect(terms).toEqual([
      en.input_sequence.thresholds.max_dead_zone,
      en.input_sequence.thresholds.severe_dead_zone,
      en.input_sequence.thresholds.rest_noise,
      en.input_sequence.thresholds.max_asymmetry,
      en.input_sequence.thresholds.max_axis_gap,
      en.input_sequence.thresholds.max_dead_zone_gap,
      en.input_sequence.thresholds.max_response,
      en.input_sequence.thresholds.max_unanswered,
    ]);
    expect(all(list, 'dd').map((cell) => text(cell))).toEqual([
      '150',
      '250',
      '50',
      '100',
      '150',
      '50',
      '100',
      '200',
    ]);
    const cells = all(card(el, 0), '.overflow-x-auto tbody td').map((cell) => text(cell));
    // dead zone 200, reach 1000 and 800, no response measured
    expect(cells.slice(4, 7)).toEqual(['200', '1,000', '800']);
    expect(cells.slice(7)).toEqual(Array(2).fill(en.input_sequence.controls.not_measured));
  });

  it('writes a response with its 95th percentile and the unanswered presses, and a response too short for a percentile as not measured', async () => {
    const { el } = await open(mixedSession());
    const rows = all(card(el, 0), '.overflow-x-auto tbody tr');
    const cells = (row: HTMLElement) => all(row, 'th, td').map((cell) => text(cell));
    expect(cells(rows[0] as HTMLElement).slice(8)).toEqual(['140', '4 of 12']);
    // fewer than five answered onsets: the percentile is null, the count of presses is still shown
    expect(cells(rows[1] as HTMLElement).slice(8)).toEqual([
      en.input_sequence.controls.not_measured,
      '0 of 3',
    ]);
  });
});

describe('InputSequencePanel not applicable versus not measured (docs/input-sequence.md 5.2)', () => {
  const none = en.input_sequence.controls.not_measured;
  const na = en.input_sequence.controls.not_applicable;

  it('says "not applicable" for what a type of control has no statistic for, and "not measured" only where it could not be computed', async () => {
    const { el } = await open(mixedSession());
    const rows = all(card(el, 0), '.overflow-x-auto tbody tr').map((row) =>
      all(row, 'td')
        .map((cell) => text(cell))
        .slice(4),
    );
    // columns after the type, raw and applied rows: dead zone, reach +, reach -, response p95, unanswered
    // an axis: measured values (the fixture's axis has them), and 4 of 12 unanswered
    expect(rows[0]).toEqual(['200', '1,000', '800', '140', '4 of 12']);
    // a trigger: no negative reach; the dead zone could not be computed; no percentile under five answers
    expect(rows[1]).toEqual([none, '1,000', na, none, '0 of 3']);
    // a button: no dead zone and no reach at all, but its response could be measured (here it was not)
    expect(rows[2]).toEqual([na, na, na, none, none]);
    // an unknown type is not assumed to lack a statistic
    expect(rows[3]).toEqual([none, none, none, none, none]);
  });

  it('keeps an axis of a structure-only result as not measured, never as not applicable', async () => {
    const { el } = await open(structureOnly());
    const cells = all(card(el, 0), '.overflow-x-auto tbody td').map((cell) => text(cell));
    expect(cells.slice(4)).toEqual(Array(5).fill(none));
    expect(cells.includes(na)).toBe(false);
  });

  it('says it in Portuguese too', async () => {
    const { el, fixture } = await open(mixedSession());
    await TestBed.inject(I18nService).activate('pt-BR', false);
    await settle(fixture);
    const button = all(card(el, 0), '.overflow-x-auto tbody tr')[2] as HTMLElement;
    expect(all(button, 'td').map((cell) => text(cell))).toContain(
      ptBR.input_sequence.controls.not_applicable,
    );
    expect(ptBR.input_sequence.controls.not_applicable).not.toBe(
      ptBR.input_sequence.controls.not_measured,
    );
  });
});

describe('InputSequencePanel isolates untrusted text that becomes part of a sentence', () => {
  it('wraps the path of the table label and the device id in an isolate, so U+202E cannot reorder what is around it', async () => {
    const { el } = await open(mixedSession());
    const first = card(el, 0);
    const path = 'takes/\u202Egnp.input-sequence.json';
    const label =
      first.querySelector('div.overflow-x-auto[role="region"]')?.getAttribute('aria-label') ?? '';
    expect(label).toBe(`Measurements per control of \u2068${path}\u2069`);
    expect(text(first.querySelector('.overflow-x-auto caption'))).toBe(label);
    // the isolate ends after the U+202E: nothing after the label can be reordered by it
    expect(label.indexOf('\u202E')).toBeLessThan(label.lastIndexOf('\u2069'));
  });

  it('closes no isolate early: an isolate control inside the text of a device becomes U+FFFD', async () => {
    const doc = mixedSession();
    const device = doc.sequences[0]?.devices[0];
    if (device) device.id = 'p\u2069\u202Ead';
    const { el } = await open(doc);
    const item = all(card(el, 0), 'dd ul li')[0];
    expect(text(item)).toBe('\u2068p\uFFFD\u202Ead\u2069 (Gamepad): 3 controls');
  });
});

describe('InputSequencePanel states and limits', () => {
  it('says how many recordings were left out, shows an empty and an invalid recording with their notes, and lists the omitted controls', async () => {
    const { el } = await open(mixedSession());
    expect(text(el.querySelector('#input-sequence-found'))).toBe('8');
    expect(text(el.querySelector('#input-sequence-analyzed'))).toBe('3');
    expect(text(el.querySelector('#input-sequence-not-analyzed'))).toBe(
      'Only 3 of 8 recordings were analyzed; the others, in the order of their paths, were left out.',
    );
    expect(
      el.querySelector('#input-sequence-not-analyzed')?.closest('[role="note"]'),
    ).not.toBeNull();
    const [ok, empty, invalid] = [0, 1, 2].map((i) => card(el, i));
    expect(text(ok?.querySelector('[data-state]'))).toContain(en.input_sequence.state.ok);
    expect(text(ok?.querySelector('p.text-muted'))).toBe('3 more controls are not listed here.');
    expect(text(empty?.querySelector('[role="note"]'))).toBe(
      en.input_sequence.recording.empty_note,
    );
    expect(text(invalid?.querySelector('[role="note"]'))).toBe(
      en.input_sequence.recording.invalid_note,
    );
    expect(empty?.querySelector('table')).toBeNull();
    expect(invalid?.querySelector('table')).toBeNull();
    expect(text(invalid?.querySelector('[data-state]'))).toContain(en.input_sequence.state.invalid);
  });

  it('writes the duration in minutes from a minute on, the device kinds, and an unknown control type as unknown', async () => {
    const { el } = await open(mixedSession());
    const first = card(el, 0);
    expect(dd(first, en.input_sequence.recording.duration)).toBe('2 min 5 s');
    expect(all(first, 'dd ul li').map((li) => text(li))).toEqual([
      '\u2068pad\u2069 (Gamepad): 3 controls',
      '\u2068kb\u2069 (Keyboard): 1 control',
      '\u2068ms\u2069 (Mouse): 1 control',
    ]);
    const types = all(first, '.overflow-x-auto tbody tr').map((row) =>
      text(row.querySelectorAll('td')[1]),
    );
    expect(types).toEqual([
      en.input_sequence.control_type.axis,
      en.input_sequence.control_type.trigger,
      en.input_sequence.control_type.button,
      en.input_sequence.control_type.unknown,
    ]);
  });

  it('says so when no recording was found', async () => {
    const { el } = await open({
      sequencesTotal: 0,
      sequencesAnalyzed: 0,
      thresholds: null,
      sequences: [],
    });
    expect(text(el.querySelector('#input-sequence-none'))).toBe(en.input_sequence.none);
    expect(el.querySelector('ul[class*="gap-4"]')).toBeNull();
  });

  it('shows text from the recordings as plain text in a bidi isolate, never as markup', async () => {
    const { el } = await open(mixedSession());
    const first = card(el, 0);
    expect(first.querySelector('b')).toBeNull();
    expect(text(first.querySelector('dd bdi'))).toBe('<b>Boss fight</b>');
    const heading = first.querySelector('h4 bdi') as HTMLElement;
    // A direction override inside the path cannot reorder what is around it: the element isolates it.
    expect(heading.tagName).toBe('BDI');
    expect(heading.textContent).toContain('gnp.input-sequence.json');
    expect(dd(first, en.input_sequence.recording.profile)).toBe(
      en.input_sequence.recording.not_given,
    );
  });

  it('shows nothing for a result of a schema this version does not know', async () => {
    const { el } = await open({ anything: true }, { schema: 'input_sequence.summary/2' });
    expect(el.querySelector('section')).toBeNull();
  });

  it('shows nothing when the module has no result', async () => {
    const { el, api } = await open(structureOnly(), { hasResult: false });
    expect(el.querySelector('section')).toBeNull();
    expect(api.requests.filter((request) => request.path.endsWith('/result'))).toHaveLength(0);
  });

  it('shows an answer of the wrong shape as an unreadable answer, never as a broken template', async () => {
    const { el } = await open({ sequencesTotal: 1, sequences: 'x' });
    expect(text(el.querySelector('[role="alert"]'))).toContain(en.input_sequence.failed);
    expect(text(el.querySelector('[role="alert"]'))).toContain(
      en.client_errors.unreadable_response,
    );
  });

  it('shows why the result could not be loaded and loads it again on Try again', async () => {
    const api = new MockApi({ empty: true });
    const project = api.addProject('Aurora');
    const run = api.addRun(project.id, {});
    api.setModuleResult(run.id, 'input_sequence', structureOnly(), 'input_sequence.summary/1');
    api.forceNext('getModuleResult', '404', 'moduleRunNotFound');
    const { el, fixture } = await renderComponent(InputSequencePanel, {
      api,
      inputs: { runId: run.id, row: { moduleId: 'input_sequence', hasResult: true } },
    });
    await idle(fixture);
    expect(text(el.querySelector('[role="alert"]'))).toContain(en.input_sequence.failed);
    (withText(el, 'button', en.common.retry) as HTMLButtonElement).click();
    await idle(fixture);
    expect(el.querySelector('[role="alert"]')).toBeNull();
    expect(text(el.querySelector('#input-sequence-found'))).toBe('1');
  });

  it('asks the backend for the findings of the module on the button', async () => {
    const { el, fixture } = await open();
    let asked = 0;
    fixture.componentInstance.showFindings.subscribe(() => (asked += 1));
    (withText(el, 'button', en.input_sequence.show_findings) as HTMLButtonElement).click();
    expect(asked).toBe(1);
  });

  it('reads the result of another run when the run changes, and nothing is left of the first', async () => {
    const { el, fixture, api, project } = await open(structureOnly());
    const second = api.addRun(project.id, {});
    const other = mixedSession();
    api.setModuleResult(second.id, 'input_sequence', other, 'input_sequence.summary/1');
    fixture.componentRef.setInput('runId', second.id);
    await until(fixture, () => text(el.querySelector('#input-sequence-found')) === '8');
    expect(all(el, 'li[data-recording]')).toHaveLength(3);
  });

  it('asks nothing before the shell says the backend is ready and forgets the result while it restarts', async () => {
    const desktop = createFakeDesktop();
    const { el, fixture, api } = await open(structureOnly(), { desktop });
    expect(api.requests).toHaveLength(0);
    expect(text(el.querySelector('[role="status"]'))).toContain(en.common.loading);
    desktop.emitStatus({ state: 'ready' } as never);
    await idle(fixture);
    expect(text(el.querySelector('#input-sequence-found'))).toBe('1');
    desktop.emitStatus({ state: 'restarting', attempt: 1 } as never);
    await idle(fixture);
    expect(el.querySelector('#input-sequence-found')).toBeNull();
    desktop.emitStatus({ state: 'ready' } as never);
    await idle(fixture);
    expect(text(el.querySelector('#input-sequence-found'))).toBe('1');
  });

  it('follows the language: texts, units and number format change, the data does not', async () => {
    const { el, fixture } = await open(recordedSession());
    expect(dd(el, en.input_sequence.totals.found)).toBe('1');
    await TestBed.inject(I18nService).activate('pt-BR', false);
    await settle(fixture);
    expect(text(el.querySelector('h2'))).toBe(ptBR.input_sequence.heading);
    expect(dd(el, ptBR.input_sequence.totals.found)).toBe('1');
    expect(text(el.querySelector('#input-sequence-scope-note'))).toBe(
      ptBR.input_sequence.scope_note,
    );
    const cells = all(card(el, 0), '.overflow-x-auto tbody td').map((cell) => text(cell));
    expect(cells.slice(4, 7)).toEqual(['200', '1.000', '800']);
    expect(dd(card(el, 0), ptBR.input_sequence.recording.duration)).toBe('58,1 s');
    expect(text(card(el, 0).querySelector('[data-state]'))).toContain(ptBR.input_sequence.state.ok);
  });

  it('has a heading for the module, the totals, the recordings and each recording, and a labelled region for each table', async () => {
    const { el } = await open(mixedSession());
    expect(all(el, 'h2, h3, h4').map((h) => h.tagName)).toEqual([
      'H2',
      'H3',
      'H3',
      'H3',
      'H4',
      'H4',
      'H4',
    ]);
    for (const region of all(el, 'div.overflow-x-auto[role="region"]')) {
      expect(region.getAttribute('tabindex')).toBe('0');
      expect(region.getAttribute('aria-label')).toContain('gnp.input-sequence.json');
    }
    for (const header of all(el, '.overflow-x-auto thead th'))
      expect(header.getAttribute('scope')).toBe('col');
    for (const header of all(el, '.overflow-x-auto tbody th'))
      expect(header.getAttribute('scope')).toBe('row');
    const doc: InputSequenceSummary = mixedSession();
    expect(all(el, 'li[data-recording]')).toHaveLength(doc.sequences.length);
  });
});
