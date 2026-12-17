import { TestBed } from '@angular/core/testing';
import { afterEach, describe, expect, it } from 'vitest';
import en from '../../locales/en.json';
import { renderComponent, settle } from '../../testing/harness';
import { all, idle, text } from '../../testing/page-helpers';
import { bossScene, forestScene } from '../../testing/performance-budget-fixtures';
import { I18nService } from '../i18n/i18n.service';
import { FrameTimeline } from './frame-timeline';
import { LowFpsHeatmap } from './low-fps-heatmap';

afterEach(() => {
  document.body.innerHTML = '';
});

const timeline = async (scene: unknown) => {
  const rendered = await renderComponent(FrameTimeline, { inputs: { scene } });
  await idle(rendered.fixture);
  return rendered;
};
const heatmap = async (spans: number[][], runs: number, spanMs: number) => {
  const rendered = await renderComponent(LowFpsHeatmap, { inputs: { spans, runs, spanMs } });
  await idle(rendered.fixture);
  return rendered;
};

describe('FrameTimeline', () => {
  it('draws one bar per slice that has frames, the worst one tallest, with the budget line, as an image with a text alternative', async () => {
    const { el } = await timeline(bossScene());
    const svg = el.querySelector('svg') as SVGElement;
    expect(svg.getAttribute('role')).toBe('img');
    expect(svg.getAttribute('viewBox')).toBe('0 0 160 64');
    const bars = all<SVGRectElement>(el, 'rect');
    expect(bars).toHaveLength(16);
    const heights = bars.map((bar) => Number(bar.getAttribute('height')));
    expect(Math.max(...heights)).toBe(58);
    expect(heights[0]).toBe(29);
    expect(el.querySelector('[data-chart-part="budget-line"]')).not.toBeNull();
    expect(svg.getAttribute('aria-label')).toBe(
      'Worst frame time of each sixteenth of the scene. The worst is in part 7 of 16: 40 ms (25 FPS).',
    );
    expect(text(el.querySelector('[data-chart-part="budget-note"]'))).toBe(
      'Dashed line: 22.2 ms (45 FPS)',
    );
  });

  it('leaves an empty slice without a bar and says so in the table, never 0', async () => {
    const scene = bossScene();
    scene.strip = {
      avgUs: [20000, ...Array<number | null>(15).fill(null)],
      maxUs: [20000, ...Array<number | null>(15).fill(null)],
    };
    const { el } = await timeline(scene);
    expect(all(el, 'rect')).toHaveLength(1);
    const rows = all(el, 'tbody tr');
    expect(rows).toHaveLength(16);
    expect(text(rows[0])).toBe('1 of 16 20 20 50');
    expect(text(rows[1])).toBe('2 of 16 No frames');
  });

  it('gives the table to who cannot see the picture, reached by the keyboard', async () => {
    const { el } = await timeline(forestScene());
    expect(text(el.querySelector('summary'))).toBe(en.performance_budget.chart.show_table);
    const region = el.querySelector('[role="region"]') as HTMLElement;
    expect(region.getAttribute('tabindex')).toBe('0');
    expect(region.getAttribute('aria-label')).toBe(en.performance_budget.timeline.title);
    expect(text(el.querySelector('figcaption'))).toBe(
      'Start of the scene Dashed line: 33.3 ms (30 FPS) End of the scene',
    );
    expect(text(all(el, 'thead th')[1])).toBe(en.performance_budget.timeline.col_mean);
  });

  it('draws no budget line when the rule is off, and says no part has frames when the strip is empty', async () => {
    const scene = bossScene();
    scene.budget = { ...scene.budget!, minFps: null };
    const { el } = await timeline(scene);
    expect(el.querySelector('[data-chart-part="budget-line"]')).toBeNull();
    expect(el.querySelector('[data-chart-part="budget-note"]')).toBeNull();
  });

  it('says no part has frames, and draws nothing, when the strip is empty', async () => {
    const { el } = await timeline({ strip: null, budget: null });
    expect(el.querySelector('svg')?.getAttribute('aria-label')).toBe(
      en.performance_budget.timeline.alt_none,
    );
    expect(all(el, 'rect')).toHaveLength(0);
  });

  it('follows the language: the sentence and the table headings change at run time', async () => {
    const { el, fixture } = await timeline(bossScene());
    await TestBed.inject(I18nService).activate('pt-BR', false);
    await settle(fixture);
    expect(el.querySelector('svg')?.getAttribute('aria-label')).toContain('Pior tempo de quadro');
  });
});

describe('LowFpsHeatmap', () => {
  it('marks each stretch over a bar for the whole capture, with the start and length of each in a table', async () => {
    const { el } = await heatmap(
      [
        [53340, 6320],
        [1000, 500],
      ],
      2,
      69260,
    );
    const svg = el.querySelector('svg') as SVGElement;
    expect(svg.getAttribute('role')).toBe('img');
    expect(all(el, 'rect')).toHaveLength(3);
    expect(svg.getAttribute('aria-label')).toBe(
      'Stretches under the FPS budget in the session: 2 stretches, 2 drawn. The first starts at 53.3 s and lasts 6.3 s.',
    );
    expect(text(el.querySelector('figcaption'))).toBe('0 s69.3 s');
    const rows = all(el, 'tbody tr');
    expect(text(rows[0])).toBe('53,340 6,320');
    expect(el.querySelector('[data-chart-part="more"]')).toBeNull();
  });

  it('says how many stretches there are when the backend kept only the first ones', async () => {
    const { el } = await heatmap(
      [
        [1000, 9000],
        [20000, 3000],
        [40000, 100],
        [60000, 2500],
      ],
      7,
      100000,
    );
    expect(text(el.querySelector('[data-chart-part="more"]'))).toBe(
      '7 stretches were counted; the first 4 are shown.',
    );
  });

  it('draws only the bar, and says there is no stretch, when there is none to mark', async () => {
    const { el } = await heatmap([], 0, 69260);
    expect(all(el, 'rect')).toHaveLength(1);
    expect(el.querySelector('svg')?.getAttribute('aria-label')).toBe(
      en.performance_budget.heatmap.alt_none,
    );
    expect(all(el, 'tbody tr')).toHaveLength(0);
  });
});
