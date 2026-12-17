import { TestBed } from '@angular/core/testing';
import { afterEach, describe, expect, it } from 'vitest';
import en from '../../locales/en.json';
import ptBR from '../../locales/pt-BR.json';
import {
  brokenSession,
  completeSession,
  mixedSession,
  structureOnly,
} from '../../testing/audio-cues-fixtures';
import { API_EXAMPLES } from '../../testing/generated/api-examples';
import { createFakeDesktop, renderComponent, settle } from '../../testing/harness';
import { MockApi } from '../../testing/mock-api';
import { all, idle, text, until, withText } from '../../testing/page-helpers';
import { I18nService } from '../i18n/i18n.service';
import { AudioCuesPanel } from './audio-cues-panel';

afterEach(() => {
  document.body.innerHTML = '';
});

interface Setup {
  readonly schema?: string;
  readonly hasResult?: boolean;
  readonly desktop?: ReturnType<typeof createFakeDesktop>;
}

async function open(document: unknown = brokenSession(), setup: Setup = {}) {
  const api = new MockApi({ empty: true });
  const project = api.addProject('Aurora');
  const run = api.addRun(project.id, {});
  api.setModuleResult(run.id, 'audio_cues', document, setup.schema ?? 'audio_cues.summary/1');
  const rendered = await renderComponent(AudioCuesPanel, {
    api,
    ...(setup.desktop ? { desktop: setup.desktop } : {}),
    inputs: {
      runId: run.id,
      row: { moduleId: 'audio_cues', hasResult: setup.hasResult ?? true },
    },
  });
  await idle(rendered.fixture);
  return { ...rendered, api, run, project };
}

const card = (el: ParentNode, index: number) =>
  el.querySelector(`li[data-cue="${index}"]`) as HTMLElement;
const part = (root: ParentNode, name: string) => text(root.querySelector(`[data-part="${name}"]`));

describe('AudioCuesPanel with what the rules write (audio-broken)', () => {
  it('shows the totals, the rules in force and, for the log, its state, labels and counts', async () => {
    const { el } = await open();
    expect(text(el.querySelector('h2'))).toBe(en.audio_cues.heading);
    expect(text(el.querySelector('#audio-cues-scope-note'))).toBe(en.audio_cues.scope_note);
    expect(text(el.querySelector('#audio-cues-found'))).toBe('1');
    expect(text(el.querySelector('#audio-cues-analyzed'))).toBe('1');
    expect(el.querySelector('#audio-cues-not-analyzed')).toBeNull();
    expect(text(el.querySelector('#audio-cues-thresholds'))).toBe(
      'Time window for a visual alternative200 msUncovered occurrences allowed (per thousand)0',
    );
    const log = el.querySelector('li[data-log="0"]') as HTMLElement;
    expect(text(log.querySelector('h4'))).toBe('session.audio-cues.json');
    expect(text(log.querySelector('[data-state]'))).toContain(en.audio_cues.state.ok);
    const details = text(log.querySelector('dl'));
    expect(details).toContain('Dungeon run');
    expect(details).toContain('Engine' + en.audio_cues.log.not_given);
    expect(details).toContain('58 s');
    expect(details).toContain('Events of cues that are not essential (counted, never judged)4');
  });

  it('writes a card for each cue with its counts, the window and the direction setting beside it', async () => {
    const { el } = await open();
    expect(all(el, 'li[data-cue]').map((one) => text(one.querySelector('h6')))).toEqual([
      'Cue ⁨enemy_footstep_near⁩',
      'Cue ⁨objective_complete⁩',
      'Cue ⁨timer_expired⁩',
      'Cue ⁨low_health_beep⁩',
      'Cue ⁨boss_roar⁩',
      'Cue ⁨door_open⁩',
    ]);
    const steps = card(el, 0);
    expect(part(steps, 'cue-window')).toBe('200 ms before or after the sound');
    expect(part(steps, 'cue-direction')).toBe(en.audio_cues.cue.directional);
    expect(part(steps, 'cue-alternatives')).toBe('1 alternative declared');
    expect(part(steps, 'cue-occurrences')).toBe('6');
    expect(part(steps, 'cue-covered')).toBe('3');
    expect(part(steps, 'cue-direction-lost')).toBe('2');
    expect(part(steps, 'cue-missed')).toBe('1');
    expect(part(steps, 'cue-times')).toBe('20,000 ms30,000 ms40,000 ms');
    expect(steps.querySelector('[data-part="cue-times-more"]')).toBeNull();
    const door = card(el, 5);
    expect(part(door, 'cue-window')).toBe('500 ms before or after the sound');
    expect(part(door, 'cue-direction')).toBe(en.audio_cues.cue.not_directional);
    expect(door.querySelector('[data-part="cue-direction-lost"]')).toBeNull();
    expect(part(door, 'cue-times')).toBe(en.audio_cues.cue.times_none);
  });

  it('shows a cue with no alternative with all its occurrences missed, and a cue that never played with 0, not "not judged"', async () => {
    const { el } = await open();
    const beep = card(el, 3);
    expect(part(beep, 'cue-alternatives')).toBe('0 alternatives declared');
    expect(part(beep, 'cue-missed')).toBe('4');
    expect(part(beep, 'cue-covered')).toBe('0');
    const roar = card(el, 4);
    expect(part(roar, 'cue-occurrences')).toBe('0');
    expect(roar.querySelector('[data-part="cue-not-judged"]')).toBeNull();
    expect(text(roar)).not.toContain(en.audio_cues.not_judged);
  });

  it('draws the timeline of the session with its uncovered times and a table of the same numbers', async () => {
    const { el } = await open();
    const section = el.querySelector('[data-section="timeline"]') as HTMLElement;
    expect(text(section.querySelector('h5'))).toBe(en.audio_cues.timeline.title);
    expect(section.querySelectorAll('svg[data-chart="audio-timeline"]')).toHaveLength(1);
    expect(all(section, '[data-chart-part="gap-mark"]')).toHaveLength(10);
  });

  it('asks the backend for the findings of the module on the button', async () => {
    const { el, fixture } = await open();
    let asked = 0;
    fixture.componentInstance.showFindings.subscribe(() => (asked += 1));
    (withText(el, 'button', en.audio_cues.show_findings) as HTMLButtonElement).click();
    expect(asked).toBe(1);
  });

  it('writes the limits of a run from the constants of the document, in the note', async () => {
    const { el } = await open();
    expect(el.textContent).toContain('at most 6 logs');
    expect(el.textContent).toContain('at most 12 essential cues of each');
    expect(el.textContent).toContain('first 8 uncovered times');
  });

  it('writes the numbers and the words in the language of the page, which changes at run time', async () => {
    const { el, fixture } = await open();
    await TestBed.inject(I18nService).activate('pt-BR', false);
    await settle(fixture);
    expect(text(el.querySelector('h2'))).toBe(ptBR.audio_cues.heading);
    expect(part(card(el, 0), 'cue-window')).toBe('200 ms antes ou depois do som');
    expect(part(card(el, 0), 'cue-times')).toBe('20.000 ms30.000 ms40.000 ms');
  });
});

describe('AudioCuesPanel with the example of the contract (what the backend writes)', () => {
  it('reads the complete sample without a problem: no gap anywhere', async () => {
    const example = API_EXAMPLES.getModuleResult['200'].recordedAudioSession.document;
    const { el } = await open(example);
    expect(el.querySelector('[role="alert"]')).toBeNull();
    expect(all(el, 'li[data-cue]')).toHaveLength(example.logs[0].cues.length);
    expect(el.querySelector('[data-chart-part="gap-mark"]')).toBeNull();
    expect(all(el, 'li[data-cue] [data-part="cue-missed"]').map((one) => text(one))).toEqual(
      example.logs[0].cues.map(() => '0'),
    );
  });

  it('shows the complete fixture the same way', async () => {
    const { el } = await open(completeSession());
    expect(text(el.querySelector('#audio-cues-found'))).toBe('1');
  });
});

describe('AudioCuesPanel with what the first task writes (every statistic null: not judged)', () => {
  it('says "not judged", with no number and no zero, for the rules and for every cue', async () => {
    const { el } = await open(structureOnly());
    expect(el.querySelector('#audio-cues-thresholds')).toBeNull();
    expect(text(el.querySelector('#audio-cues-thresholds-not-judged'))).toContain(
      en.audio_cues.thresholds.not_judged,
    );
    expect(el.querySelector('svg')).toBeNull();
    const first = card(el, 0);
    expect(text(first.querySelector('[data-part="cue-not-judged"]'))).toBe(
      en.audio_cues.cue.not_judged,
    );
    for (const name of [
      'cue-window',
      'cue-covered',
      'cue-direction-lost',
      'cue-missed',
      'cue-times',
    ])
      expect(part(first, name)).toBe(en.audio_cues.not_judged);
    expect(part(first, 'cue-occurrences')).toBe('6');
  });
});

describe('AudioCuesPanel with every state at once', () => {
  it('shows the logs that were not judged as such, hostile text as plain text, and what was left out', async () => {
    const { el } = await open(mixedSession());
    expect(text(el.querySelector('#audio-cues-not-analyzed'))).toBe(
      'Only 3 of 9 logs were analyzed; the others, in the order of their paths, were left out.',
    );
    const [ok, empty, invalid] = all(el, 'li[data-log]');
    expect(ok?.querySelector('b, img')).toBeNull();
    expect(text(ok?.querySelector('dl'))).toContain('<b>Boss fight</b>');
    expect(text(ok?.querySelector('dl'))).toContain('<img src=x onerror=alert(1)>');
    expect(text(ok?.querySelector('[data-part="cues-omitted"]'))).toBe(
      '3 more cues are not listed here.',
    );
    expect(text(empty?.querySelector('[role="note"]'))).toBe(en.audio_cues.log.empty_note);
    expect(text(empty?.querySelector('[data-state]'))).toContain(en.audio_cues.state.empty);
    expect(text(invalid?.querySelector('[role="note"]'))).toBe(en.audio_cues.log.invalid_note);
    expect(invalid?.querySelector('svg')).toBeNull();
    expect(text(invalid?.querySelector('[data-state]'))).toContain(en.audio_cues.state.invalid);
  });

  it('says that only the first uncovered times of a busy cue are listed, and the cue id is plain text', async () => {
    const { el } = await open(mixedSession());
    const busy = card(el, 0);
    expect(text(busy.querySelector('h6'))).toBe('Cue ⁨<b>boss_roar</b>⁩');
    expect(part(busy, 'cue-times-more')).toBe('Only the first 8 of 20 uncovered times are listed.');
  });

  it('says there is no cue when the log declares no essential cue', async () => {
    const document = brokenSession();
    document.logs[0]!.cues = [];
    const { el } = await open(document);
    expect(text(el.querySelector('[data-part="cues-none"]'))).toBe(en.audio_cues.cues.none);
  });

  it('is a plain note when there is no log, and says so', async () => {
    const { el } = await open({ ...brokenSession(), logsTotal: 0, logsAnalyzed: 0, logs: [] });
    expect(text(el.querySelector('#audio-cues-none'))).toBe(en.audio_cues.none);
  });

  it('shows a state this build does not know with a generic label', async () => {
    const document = brokenSession();
    (document.logs[0] as { state: string }).state = 'half';
    const { el } = await open(document);
    expect(text(el.querySelector('li[data-log="0"] [data-state]'))).toContain(
      en.audio_cues.state.unknown,
    );
  });
});

describe('AudioCuesPanel loading and failing', () => {
  it('leaves the section out when the module has no result', async () => {
    const { el, api } = await open(brokenSession(), { hasResult: false });
    expect(el.querySelector('section')).toBeNull();
    expect(api.requests.filter((request) => request.path.endsWith('/result'))).toHaveLength(0);
  });

  it('leaves the section out for a result of a schema this build does not know', async () => {
    const { el } = await open(brokenSession(), { schema: 'audio_cues.summary/2' });
    expect(el.querySelector('section')).toBeNull();
  });

  it('shows why the result could not be loaded and loads it again on Try again', async () => {
    const api = new MockApi({ empty: true });
    const project = api.addProject('Aurora');
    const run = api.addRun(project.id, {});
    api.setModuleResult(run.id, 'audio_cues', brokenSession(), 'audio_cues.summary/1');
    api.forceNext('getModuleResult', '404', 'moduleRunNotFound');
    const { el, fixture } = await renderComponent(AudioCuesPanel, {
      api,
      inputs: { runId: run.id, row: { moduleId: 'audio_cues', hasResult: true } },
    });
    await idle(fixture);
    expect(text(el.querySelector('[role="alert"]'))).toContain(en.audio_cues.failed);
    (withText(el, 'button', en.common.retry) as HTMLButtonElement).click();
    await idle(fixture);
    expect(el.querySelector('[role="alert"]')).toBeNull();
    expect(text(el.querySelector('#audio-cues-found'))).toBe('1');
  });

  it('shows an answer of the wrong shape as an unreadable answer, never as a broken template', async () => {
    const wrong = brokenSession() as unknown as { logs: { timeline: unknown }[] };
    wrong.logs[0]!.timeline = { audio: [1], uncovered: [1] };
    const { el } = await open(wrong);
    expect(el.querySelector('li[data-log]')).toBeNull();
    expect(text(el.querySelector('[role="alert"]'))).toContain(
      en.client_errors.unreadable_response,
    );
  });

  it('reads the result of another run when the run changes, and nothing is left of the first', async () => {
    const { el, fixture, api, project } = await open(brokenSession());
    const second = api.addRun(project.id, {});
    api.setModuleResult(second.id, 'audio_cues', mixedSession(), 'audio_cues.summary/1');
    fixture.componentRef.setInput('runId', second.id);
    await until(fixture, () => text(el.querySelector('#audio-cues-found')) === '9');
    expect(all(el, 'li[data-log]')).toHaveLength(3);
  });

  it('asks nothing before the shell says the backend is ready and forgets the result while it restarts', async () => {
    const desktop = createFakeDesktop();
    const { el, fixture, api } = await open(brokenSession(), { desktop });
    expect(api.requests).toHaveLength(0);
    expect(text(el.querySelector('[role="status"]'))).toContain(en.common.loading);
    desktop.emitStatus({ state: 'ready' } as never);
    await idle(fixture);
    expect(text(el.querySelector('#audio-cues-found'))).toBe('1');
    desktop.emitStatus({ state: 'restarting', attempt: 1 } as never);
    await idle(fixture);
    expect(el.querySelector('#audio-cues-found')).toBeNull();
    desktop.emitStatus({ state: 'ready' } as never);
    await idle(fixture);
    expect(text(el.querySelector('#audio-cues-found'))).toBe('1');
  });
});
