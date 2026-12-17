// F13 acceptance (docs/testing.md layer 6, "Acceptance traceability"): the Audio Cues results screen and the module
// choice in the whole app (router, shell, mocked API), in English and Portuguese, and the texts of every new code in
// every shipped language. What needs a real browser (strict CSP, axe in every language, keyboard, overflow) is in
// tests/browser/f13.acceptance.pw.ts.
import { ApplicationRef } from '@angular/core';
import { type ComponentFixture, TestBed } from '@angular/core/testing';
import { Router, provideRouter, withComponentInputBinding } from '@angular/router';
import { afterEach, describe, expect, it, vi } from 'vitest';
import en from '../locales/en.json';
import es from '../locales/es.json';
import index from '../locales/index.json';
import ja from '../locales/ja.json';
import ko from '../locales/ko.json';
import ptBR from '../locales/pt-BR.json';
import zhCN from '../locales/zh-CN.json';
import zhTW from '../locales/zh-TW.json';
import { brokenSession } from '../testing/audio-cues-fixtures';
import { settle, startI18n } from '../testing/harness';
import { MockApi, type PlannedFinding } from '../testing/mock-api';
import { all, check, idle, submit, text, type as typeInto, until } from '../testing/page-helpers';
import { App } from './app';
import { routes } from './app.routes';
import { POLL_INTERVAL_MS } from './core/tokens';
import { CodeMessages } from './i18n/code-messages';
import { I18nService } from './i18n/i18n.service';

afterEach(() => {
  vi.restoreAllMocks();
  document.body.innerHTML = '';
});

const finding = (
  code: string,
  params: Record<string, unknown>,
  severity: PlannedFinding['severity'] = 'medium',
): PlannedFinding =>
  ({
    moduleId: 'audio_cues',
    code,
    severity,
    params,
    location: { path: 'session.audio-cues.json', line: null },
    evidence: { excerpt: null },
  }) as PlannedFinding;

/** The findings of the broken sample (docs/audio-cues.md 8.4), in the order of the core. */
const BROKEN_FINDINGS: PlannedFinding[] = [
  finding(
    'audio_cues.cue_without_alternative',
    { cueId: 'low_health_beep', occurrences: 4 },
    'high',
  ),
  finding(
    'audio_cues.cue_direction_lost',
    {
      cueId: 'enemy_footstep_near',
      windowMs: 200,
      occurrences: 6,
      directionLost: 2,
      maxUncoveredPermille: 0,
      firstOccurrenceIndex: 8,
      firstOccurrenceMs: 20000,
    },
    'medium',
  ),
  finding('audio_cues.cue_not_exercised', { cueId: 'boss_roar' }, 'low'),
];

function backend(): MockApi {
  const api = new MockApi({ empty: true });
  api.runPlan = () => ({
    artifacts: 1,
    outcome: 'completed',
    findings: BROKEN_FINDINGS,
    results: [
      {
        moduleId: 'audio_cues',
        schema: 'audio_cues.summary/1',
        document: brokenSession(),
      },
    ],
  });
  return api;
}

async function boot(api: MockApi, hint?: string) {
  if (hint !== undefined) api.settings.language = hint;
  await startI18n({
    api,
    ...(hint === undefined ? {} : { hint }),
    providers: [
      provideRouter(routes, withComponentInputBinding()),
      { provide: POLL_INTERVAL_MS, useValue: 5 },
    ],
  });
  const fixture = TestBed.createComponent(App);
  document.body.appendChild(fixture.nativeElement as HTMLElement);
  fixture.detectChanges();
  const router = TestBed.inject(Router);
  return { api, fixture, router, el: fixture.nativeElement as HTMLElement };
}

async function go(fixture: ComponentFixture<App>, router: Router, url: string) {
  await router.navigateByUrl(url);
  await TestBed.inject(ApplicationRef).whenStable();
  await idle(fixture);
}

async function runWith(
  fixture: ComponentFixture<App>,
  router: Router,
  el: HTMLElement,
  modules: readonly string[],
) {
  await go(fixture, router, '/projects');
  typeInto(el.querySelector('#project-name') as HTMLInputElement, 'Dungeon');
  await settle(fixture);
  submit(el.querySelector('main form') as HTMLFormElement);
  await idle(fixture);
  for (const id of modules) check(el.querySelector(`#run-module-${id}`) as HTMLInputElement, true);
  typeInto(el.querySelector('#run-path') as HTMLInputElement, '/home/dev/logs/dungeon');
  await settle(fixture);
  submit(el.querySelector('main form') as HTMLFormElement);
  await idle(fixture);
  await until(fixture, () =>
    [en.runs.status.completed, ptBR.runs.status.completed].some((done) =>
      text(el.querySelector('main ul li app-run-status-badge')).includes(done),
    ),
  );
  (el.querySelector('main ul li a') as HTMLAnchorElement).click();
  await TestBed.inject(ApplicationRef).whenStable();
  await idle(fixture);
  await until(fixture, () => el.querySelector('#modules-title') !== null);
  await idle(fixture);
}

describe('f13.acceptance: the Audio Cues module in the app', () => {
  it('offers the module in the new-run form from GET /modules and starts a run with only that module', async () => {
    const { api, fixture, router, el } = await boot(backend());
    await go(fixture, router, '/projects');
    typeInto(el.querySelector('#project-name') as HTMLInputElement, 'Dungeon');
    await settle(fixture);
    submit(el.querySelector('main form') as HTMLFormElement);
    await idle(fixture);
    const box = el.querySelector('#run-module-audio_cues') as HTMLInputElement;
    expect(box).not.toBeNull();
    expect(text(el.querySelector('label[for="run-module-audio_cues"]'))).toBe(
      en.modules.name.audio_cues,
    );
    expect(text(el.querySelector('#run-module-description-audio_cues'))).toBe(
      en.modules.description.audio_cues,
    );
    check(box, true);
    typeInto(el.querySelector('#run-path') as HTMLInputElement, '/home/dev/logs/dungeon');
    await settle(fixture);
    submit(el.querySelector('main form') as HTMLFormElement);
    await idle(fixture);
    const started = api.requests.filter(
      (request) => request.method === 'POST' && request.path.endsWith('/runs'),
    );
    expect(started.map((request) => JSON.parse(request.body))).toEqual([
      {
        input: { kind: 'folder', path: '/home/dev/logs/dungeon' },
        moduleIds: ['audio_cues'],
      },
    ]);
  });

  it('shows the cue cards, the timeline with its uncovered times, the AI summary panel and the findings with the first occurrence and the time', async () => {
    const { fixture, router, el } = await boot(backend());
    await runWith(fixture, router, el, ['audio_cues']);
    expect(text(el.querySelector('#audio-cues-title'))).toBe(en.audio_cues.heading);
    expect(all(el, 'li[data-cue]')).toHaveLength(6);
    expect(all(el, 'svg[data-chart="audio-timeline"]')).toHaveLength(1);
    expect(all(el, '[data-chart-part="gap-mark"]').length).toBeGreaterThan(0);
    expect(all(el, 'app-ai-report-panel')).toHaveLength(1);
    expect(text(el.querySelector('app-ai-report-panel h2'))).toContain(en.modules.name.audio_cues);
    const list = text(el.querySelector('#findings-title ~ ul'));
    expect(list).toContain(en.findings.audio_cues.cue_direction_lost.title);
    expect(list).toContain(
      'The first one is audio event 8 of the log (counting from 0), at 20,000 ms.',
    );
    expect(list).toContain(en.findings.audio_cues.cue_without_alternative.title);
  });

  it('"Show the findings of this module" filters the list to the module', async () => {
    const { fixture, router, el } = await boot(backend());
    await runWith(fixture, router, el, []);
    (el.querySelector('#audio-cues-show-findings') as HTMLButtonElement).click();
    await idle(fixture);
    expect((el.querySelector('#filter-module') as HTMLSelectElement).value).toBe('audio_cues');
    expect(all(el, '#findings-title ~ ul > li')).toHaveLength(3);
  });

  it('writes the panel and the findings in Portuguese and back, without asking the backend again', async () => {
    const { api, fixture, router, el } = await boot(backend(), 'pt-BR');
    await runWith(fixture, router, el, ['audio_cues']);
    expect(text(el.querySelector('#audio-cues-title'))).toBe(ptBR.audio_cues.heading);
    expect(text(el.querySelector('#findings-title ~ ul'))).toContain(
      ptBR.findings.audio_cues.cue_without_alternative.title,
    );
    const asked = api.requests.length;
    await TestBed.inject(I18nService).activate('en', false);
    await settle(fixture);
    expect(text(el.querySelector('#audio-cues-title'))).toBe(en.audio_cues.heading);
    expect(api.requests).toHaveLength(asked);
  });
});

const LOCALES = { en, 'pt-BR': ptBR, es, ja, ko, 'zh-CN': zhCN, 'zh-TW': zhTW } as const;

describe.each(Object.entries(LOCALES))(
  'f13.acceptance: every code of the module has its own text in %s',
  (tag) => {
    it('writes each of the 8 codes, and every logProblem, from the locale file, never the fallback', async () => {
      await startI18n({ hint: tag, locales: { index, ...LOCALES } });
      const codes = TestBed.inject(CodeMessages);
      const i18n = TestBed.inject(I18nService);
      const problems = Object.keys(en.values.log_problem);
      expect(problems).toHaveLength(17);
      const sound = {
        cueId: 'boss_roar',
        windowMs: 200,
        occurrences: 6,
        firstOccurrenceIndex: 8,
        firstOccurrenceMs: 20000,
      };
      const cases: [string, Record<string, unknown>][] = [
        ...problems.map((logProblem): [string, Record<string, unknown>] => [
          'audio_cues.log_invalid',
          { logProblem, logPointer: '/audioEvents/3' },
        ]),
        ['audio_cues.log_invalid', { logProblem: 'syntax', logPointer: '' }],
        ['audio_cues.log_empty', {}],
        ['audio_cues.logs_not_analyzed', { maxLogs: 6, logsTotal: 9 }],
        ['audio_cues.cue_without_alternative', { cueId: 'boss_roar', occurrences: 0 }],
        ['audio_cues.cue_without_alternative', { cueId: 'boss_roar', occurrences: 1 }],
        ['audio_cues.cue_never_covered', sound],
        ['audio_cues.cue_sometimes_missed', { ...sound, missed: 2, maxUncoveredPermille: 0 }],
        ['audio_cues.cue_direction_lost', { ...sound, directionLost: 1, maxUncoveredPermille: 0 }],
        ['audio_cues.cue_not_exercised', { cueId: 'boss_roar' }],
      ];
      for (const [code, params] of cases) {
        const result = codes.findingText(code, params);
        const label = `${code} ${JSON.stringify(params)}`;
        expect(result.title, label).not.toBe(i18n.format('fallback.finding.title', { code }));
        expect(result.description, label).not.toContain('{');
        expect(result.remediation, label).toBeTruthy();
      }
      const whole = codes.findingText('audio_cues.log_invalid', {
        logProblem: 'syntax',
        logPointer: '',
      });
      expect(whole.description).toContain(i18n.format('audio_cues.pointer_root'));
      expect(whole.description).toContain(i18n.format('values.log_problem.syntax'));
    });

    it('names the module in the language of the page', async () => {
      await startI18n({ hint: tag, locales: { index, ...LOCALES } });
      const names = {
        en: 'Audio cues',
        es: 'Señales de audio',
        ja: '音の合図',
        ko: '오디오 신호',
        'pt-BR': 'Sinais sonoros',
        'zh-CN': '音频提示',
        'zh-TW': '音訊提示',
      } as const;
      expect(TestBed.inject(I18nService).t('modules.name.audio_cues')).toBe(
        names[tag as keyof typeof names],
      );
    });
  },
);
