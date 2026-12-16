import { TestBed } from '@angular/core/testing';
import { afterEach, describe, expect, it } from 'vitest';
import en from '../../locales/en.json';
import ptBR from '../../locales/pt-BR.json';
import { renderComponent, settle } from '../../testing/harness';
import { goldenBroken, mixedSession } from '../../testing/input-sequence-fixtures';
import { MockApi } from '../../testing/mock-api';
import { all, idle, text } from '../../testing/page-helpers';
import { I18nService } from '../i18n/i18n.service';
import { ActivityTimeline } from './activity-timeline';
import { CurveChart } from './curve-chart';
import { InputSequencePanel } from './input-sequence-panel';

afterEach(() => {
  document.body.innerHTML = '';
});

const timeline = async (entry: { activity: number[]; durationMs: number }) => {
  const rendered = await renderComponent(ActivityTimeline, { inputs: { entry } });
  await idle(rendered.fixture);
  return rendered;
};
const curve = async (value: (number | null)[]) => {
  const rendered = await renderComponent(CurveChart, { inputs: { curve: value } });
  await idle(rendered.fixture);
  return rendered;
};

describe('ActivityTimeline', () => {
  const entry = goldenBroken().sequences[0] as { activity: number[]; durationMs: number };

  it('draws one bar per slice, the busiest one tallest, as an image with a text alternative', async () => {
    const { el } = await timeline(entry);
    const svg = el.querySelector('svg') as SVGElement;
    expect(svg.getAttribute('role')).toBe('img');
    expect(svg.getAttribute('viewBox')).toBe('0 0 480 64');
    const bars = all<SVGRectElement>(el, 'rect');
    expect(bars).toHaveLength(48);
    const heights = bars.map((bar) => Number(bar.getAttribute('height')));
    expect(heights[0]).toBe(58);
    expect(heights.every((height) => height > 0)).toBe(true);
    expect(svg.getAttribute('aria-label')).toBe(
      'Rows of raw input over the recording. The busiest slice runs from 0 s to 1.211 s. Rows in it: 8.',
    );
  });

  it('gives every slice in a table that is reached by the keyboard', async () => {
    const { el } = await timeline(entry);
    expect(text(el.querySelector('summary'))).toBe(en.input_sequence.chart.show_table);
    const rows = all(el, 'tbody tr');
    expect(rows).toHaveLength(48);
    expect(text(rows[0]?.querySelector('th'))).toBe('0 s to 1.211 s');
    expect(text(rows[0]?.querySelector('td'))).toBe('8');
    const region = el.querySelector('[role="region"]') as HTMLElement;
    expect(region.getAttribute('tabindex')).toBe('0');
    expect(region.getAttribute('aria-label')).toBe(en.input_sequence.timeline.title);
    expect(text(el.querySelector('figcaption'))).toBe('0 s58.1 s');
  });

  it('says there are no rows, and draws no bar, for a recording that has none', async () => {
    const { el } = await timeline({ activity: Array(48).fill(0), durationMs: 10 });
    expect(el.querySelector('svg')?.getAttribute('aria-label')).toBe(
      en.input_sequence.timeline.alt_none,
    );
    expect(all(el, 'rect').every((bar) => bar.getAttribute('height') === '0')).toBe(true);
  });

  it('keeps a slice with a single row visible beside a very busy one', async () => {
    const { el } = await timeline({ activity: [1000, 1, ...Array(46).fill(0)], durationMs: 4800 });
    const heights = all(el, 'rect').map((bar) => Number(bar.getAttribute('height')));
    expect(heights.slice(0, 3)).toEqual([58, 2, 0]);
  });

  it('follows the language', async () => {
    const { el, fixture } = await timeline(entry);
    await TestBed.inject(I18nService).activate('pt-BR', false);
    await settle(fixture);
    expect(el.querySelector('svg')?.getAttribute('aria-label')).toContain(
      'A fatia mais movimentada',
    );
    expect(text(el.querySelector('summary'))).toBe(ptBR.input_sequence.chart.show_table);
  });
});

describe('CurveChart', () => {
  const full = (goldenBroken().sequences[0]?.controls[0]?.curve ?? []) as (number | null)[];
  const holes = (goldenBroken().sequences[0]?.controls[1]?.curve ?? []) as (number | null)[];

  it('draws one line and a dot for each of the 16 steps of a curve without holes', async () => {
    const { el } = await curve(full);
    expect(el.querySelector('svg')?.getAttribute('role')).toBe('img');
    expect(all(el, 'polyline')).toHaveLength(1);
    expect(all(el, 'circle')).toHaveLength(16);
    expect(el.querySelector('svg')?.getAttribute('aria-label')).toContain('16 steps');
    expect(el.querySelector('svg')?.getAttribute('aria-label')).toContain('16 steps have samples');
  });

  it('stops the line before a hole and never draws it as zero', async () => {
    const { el } = await curve(holes);
    expect(all(el, 'circle')).toHaveLength(12);
    const points = all(el, 'polyline').map((line) => line.getAttribute('points') ?? '');
    expect(points).toHaveLength(1);
    expect(points[0]?.split(' ')).toHaveLength(12);
    // the table says so for the four steps without a pair
    const rows = all(el, 'tbody tr');
    expect(rows).toHaveLength(16);
    expect(text(rows[11]?.querySelector('td'))).toBe('666');
    expect(text(rows[12]?.querySelector('td'))).toBe(en.input_sequence.curve.no_samples);
    expect(el.querySelector('svg')?.getAttribute('aria-label')).toContain('12 steps have samples');
  });

  it('splits the line in two runs around a hole in the middle, and keeps a run of one as a dot', async () => {
    const { el } = await curve([
      10,
      20,
      null,
      40,
      50,
      60,
      null,
      80,
      null,
      null,
      null,
      null,
      null,
      null,
      null,
      150,
    ]);
    const lines = all(el, 'polyline');
    expect(lines.map((line) => (line.getAttribute('points') ?? '').split(' ').length)).toEqual([
      2, 3,
    ]);
    // 2 + 3 + 1 (the 80) + 1 (the 150) dots
    expect(all(el, 'circle')).toHaveLength(7);
  });

  it('writes the tick labels with the number format of the language, and keeps the steps in the table in order', async () => {
    const { el, fixture } = await curve([...Array(15).fill(0), 1000]);
    const ticks = all(el, 'svg text').map((tick) => text(tick));
    expect(ticks).toEqual(['0', '0', '500', '500', '1,000', '1,000']);
    expect(all(el, 'tbody th').map((cell) => text(cell))[1]).toBe('62.5 to 125');
    expect(el.querySelector('[role="region"]')?.getAttribute('aria-label')).toBe(
      en.input_sequence.curve.title,
    );
    await TestBed.inject(I18nService).activate('pt-BR', false);
    await settle(fixture);
    expect(all(el, 'svg text').map((tick) => text(tick))[4]).toBe('1.000');
  });

  it('has the legend, the dashed reference and a table region the keyboard can reach, in both languages', async () => {
    const { el, fixture } = await curve(full);
    expect(text(el.querySelector('figcaption'))).toBe(en.input_sequence.curve.legend);
    expect(el.querySelector('line[stroke-dasharray]')).not.toBeNull();
    expect(el.querySelector('[role="region"]')?.getAttribute('tabindex')).toBe('0');
    await TestBed.inject(I18nService).activate('pt-BR', false);
    await settle(fixture);
    expect(text(el.querySelector('figcaption'))).toBe(ptBR.input_sequence.curve.legend);
    expect(text(el.querySelector('thead th'))).toBe(ptBR.input_sequence.curve.col_raw);
  });
});

describe('InputSequencePanel charts (B11 golden)', () => {
  const open = async (document: unknown) => {
    const api = new MockApi({ empty: true });
    const project = api.addProject('Aurora');
    const run = api.addRun(project.id, {});
    api.setModuleResult(run.id, 'input_sequence', document, 'input_sequence.summary/1');
    const rendered = await renderComponent(InputSequencePanel, {
      api,
      inputs: { runId: run.id, row: { moduleId: 'input_sequence', hasResult: true } },
    });
    await idle(rendered.fixture);
    return rendered;
  };

  it('shows a timeline per recording and a curve for each control that has one, none for the others', async () => {
    const { el } = await open(goldenBroken());
    expect(all(el, 'app-activity-timeline')).toHaveLength(2);
    // two axes in each of the two recordings: the trigger and the button have no curve
    expect(all(el, 'app-curve-chart')).toHaveLength(4);
    const first = el.querySelector('li[data-recording="0"]') as HTMLElement;
    expect(all(first, '[data-curve]').map((item) => text(item.querySelector('p')))).toEqual([
      'pad / left_x',
      'pad / left_y',
    ]);
    expect(text(first.querySelector('h5'))).toBe(en.input_sequence.timeline.title);
  });

  it('draws no chart for a result of B10 (nothing computed) nor for an empty recording', async () => {
    const mixed = mixedSession();
    const { el } = await open({
      ...mixed,
      sequences: mixed.sequences.map((entry) => ({
        ...entry,
        controls: entry.controls.map((control) => ({ ...control, curve: null })),
      })),
    });
    expect(all(el, 'app-curve-chart')).toHaveLength(0);
    // only the recording that has rows has a timeline
    expect(all(el, 'app-activity-timeline')).toHaveLength(1);
    expect(el.querySelector('[data-section="curves"]')).toBeNull();
  });
});
