import { TestBed } from '@angular/core/testing';
import { afterEach, describe, expect, it } from 'vitest';
import en from '../../locales/en.json';
import ptBR from '../../locales/pt-BR.json';
import { renderComponent, settle } from '../../testing/harness';
import { brokenSession, completeSession } from '../../testing/audio-cues-fixtures';
import { all, idle, text } from '../../testing/page-helpers';
import { I18nService } from '../i18n/i18n.service';
import { AudioTimeline } from './audio-timeline';
import { uncoveredMarks } from './series';

afterEach(() => {
  document.body.innerHTML = '';
});

const draw = async (entry = brokenSession().logs[0]!) => {
  const rendered = await renderComponent(AudioTimeline, {
    inputs: {
      timeline: entry.timeline,
      durationMs: entry.durationMs,
      marks: uncoveredMarks(entry.cues, entry.durationMs),
    },
  });
  await idle(rendered.fixture);
  return rendered;
};

describe('AudioTimeline', () => {
  it('draws a bar for every slot that has events, a band and a narrow bar where cues are uncovered and a tick for each time', async () => {
    const { el } = await draw();
    const svg = el.querySelector('svg') as SVGElement;
    expect(svg.getAttribute('role')).toBe('img');
    expect(svg.getAttribute('viewBox')).toBe('0 0 160 76');
    expect(svg.getAttribute('aria-label')).toBe(
      'Audio events of the session in 16 equal parts, 20 in all. 10 occurrences of essential cues were left without a usable visual alternative; the first is in part 4.',
    );
    expect(all(el, '[data-chart-part="gap-band"]')).toHaveLength(8);
    expect(all(el, '[data-chart-part="gap-bar"]')).toHaveLength(8);
    expect(all(el, '[data-chart-part="gap-mark"]')).toHaveLength(10);
    const bars = all<SVGRectElement>(el, 'rect').filter(
      (rect) => !rect.hasAttribute('data-chart-part'),
    );
    expect(bars).toHaveLength(13);
    expect(text(el.querySelector('[data-chart-part="legend"]'))).toBe(
      en.audio_cues.timeline.legend,
    );
  });

  it('has the same numbers in a table, one row per slot, and marks the rows with gaps', async () => {
    const { el } = await draw();
    const rows = all(el, 'tbody tr');
    expect(rows).toHaveLength(16);
    expect(all(el, 'tbody tr[data-uncovered="true"]')).toHaveLength(8);
    expect(all(rows[3]!, 'th, td').map((cell) => text(cell))).toEqual([
      '4 of 16',
      '10.9 to 14.5 s',
      '1',
      '1',
    ]);
  });

  it('says there is no gap when every essential cue has its alternative, and draws no highlight', async () => {
    const { el } = await draw(completeSession().logs[0]!);
    expect((el.querySelector('svg') as SVGElement).getAttribute('aria-label')).toBe(
      'Audio events of the session in equal parts, 13 in all. No occurrence of an essential cue was left without a usable visual alternative.',
    );
    expect(el.querySelector('[data-chart-part="gap-band"]')).toBeNull();
    expect(el.querySelector('[data-chart-part="gap-mark"]')).toBeNull();
  });

  it('writes the words and the alternative in Portuguese after a switch of the language', async () => {
    const { el, fixture } = await draw();
    await TestBed.inject(I18nService).activate('pt-BR', false);
    await settle(fixture);
    expect(text(el.querySelector('summary'))).toBe(ptBR.audio_cues.chart.show_table);
    expect((el.querySelector('svg') as SVGElement).getAttribute('aria-label')).toContain(
      'Eventos de áudio da sessão em 16 partes iguais, 20 no total.',
    );
  });

  it('draws nothing for a log with no timeline', async () => {
    const { el } = await draw({ ...brokenSession().logs[0]!, timeline: null, cues: [] });
    expect(all(el, 'rect')).toHaveLength(0);
    expect(all(el, 'tbody tr')).toHaveLength(0);
  });
});
