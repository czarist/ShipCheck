// F11 acceptance (docs/testing.md layer 6, "Acceptance traceability"): the Performance Budget results screen and the
// module choice in the whole app (router, shell, mocked API), in English and Portuguese, and the texts of every new
// code in every shipped language. What needs a real browser (strict CSP, axe in every language, keyboard, overflow)
// is in tests/browser/f11.acceptance.pw.ts.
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
import { settle, startI18n } from '../testing/harness';
import { MockApi, type PlannedFinding } from '../testing/mock-api';
import { all, check, idle, submit, text, type as typeInto, until } from '../testing/page-helpers';
import { brokenPlaytest } from '../testing/performance-budget-fixtures';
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
    moduleId: 'performance_budget',
    code,
    severity,
    params,
    location: { path: 'playtest.perf-capture.json', line: null },
    evidence: { excerpt: null },
  }) as PlannedFinding;

/** The findings of the broken sample (docs/performance-budget.md 8.4), in the order of the core. */
const BROKEN_FINDINGS: PlannedFinding[] = [
  finding('performance_budget.capture_gap', {
    firstFrameIndex: 3051,
    gaps: 1,
    longestGapMs: 1000,
    sceneId: 'boss_arena',
    startMs: 65280,
  }),
  finding('performance_budget.draw_calls_over', {
    drawCallsP95: 3400,
    firstFrameIndex: 2630,
    maxDrawCalls: 3000,
    peakDrawCalls: 3400,
    sceneId: 'boss_arena',
    startMs: 52860,
  }),
  finding('performance_budget.low_fps_sustained', {
    firstFrameIndex: 2652,
    longestLowFpsMs: 6320,
    lowFpsRuns: 1,
    lowestFps: 25,
    minFps: 45,
    sceneId: 'boss_arena',
    startMs: 53340,
    sustainMs: 2000,
  }),
];

function backend(): MockApi {
  const api = new MockApi({ empty: true });
  api.runPlan = () => ({
    artifacts: 1,
    outcome: 'completed',
    findings: BROKEN_FINDINGS,
    results: [
      {
        moduleId: 'performance_budget',
        schema: 'performance_budget.summary/1',
        document: brokenPlaytest(),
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
  typeInto(el.querySelector('#project-name') as HTMLInputElement, 'Racer');
  await settle(fixture);
  submit(el.querySelector('main form') as HTMLFormElement);
  await idle(fixture);
  for (const id of modules) check(el.querySelector(`#run-module-${id}`) as HTMLInputElement, true);
  typeInto(el.querySelector('#run-path') as HTMLInputElement, '/home/dev/captures/racer');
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

describe('f11.acceptance: the Performance Budget module in the app', () => {
  it('offers the module in the new-run form from GET /modules and starts a run with only that module', async () => {
    const { api, fixture, router, el } = await boot(backend());
    await go(fixture, router, '/projects');
    typeInto(el.querySelector('#project-name') as HTMLInputElement, 'Racer');
    await settle(fixture);
    submit(el.querySelector('main form') as HTMLFormElement);
    await idle(fixture);
    const box = el.querySelector('#run-module-performance_budget') as HTMLInputElement;
    expect(box).not.toBeNull();
    expect(text(el.querySelector('label[for="run-module-performance_budget"]'))).toBe(
      en.modules.name.performance_budget,
    );
    expect(text(el.querySelector('#run-module-description-performance_budget'))).toBe(
      en.modules.description.performance_budget,
    );
    check(box, true);
    typeInto(el.querySelector('#run-path') as HTMLInputElement, '/home/dev/captures/racer');
    await settle(fixture);
    submit(el.querySelector('main form') as HTMLFormElement);
    await idle(fixture);
    const started = api.requests.filter(
      (request) => request.method === 'POST' && request.path.endsWith('/runs'),
    );
    expect(started.map((request) => JSON.parse(request.body))).toEqual([
      {
        input: { kind: 'folder', path: '/home/dev/captures/racer' },
        moduleIds: ['performance_budget'],
      },
    ]);
  });

  it('shows the scene cards, the stretches, the timeline, the AI summary panel and the findings with the first frame and the time', async () => {
    const { fixture, router, el } = await boot(backend());
    await runWith(fixture, router, el, ['performance_budget']);
    expect(text(el.querySelector('#performance-budget-title'))).toBe(en.performance_budget.heading);
    expect(all(el, 'li[data-scene]')).toHaveLength(3);
    expect(all(el, 'svg[data-chart="low-fps-heatmap"]')).toHaveLength(1);
    expect(all(el, 'svg[data-chart="frame-timeline"]')).toHaveLength(3);
    expect(all(el, 'app-ai-report-panel')).toHaveLength(1);
    expect(text(el.querySelector('app-ai-report-panel h2'))).toContain(
      en.modules.name.performance_budget,
    );
    const list = text(el.querySelector('#findings-title ~ ul'));
    expect(list).toContain(en.findings.performance_budget.low_fps_sustained.title);
    expect(list).toContain('The first one starts at frame 2,652, at 53,340 ms.');
    expect(list).toContain('first frame over the limit is frame 2,630, at 52,860 ms');
  });

  it('"Show the findings of this module" filters the list to the module', async () => {
    const { fixture, router, el } = await boot(backend());
    await runWith(fixture, router, el, []);
    (el.querySelector('#performance-budget-show-findings') as HTMLButtonElement).click();
    await idle(fixture);
    expect((el.querySelector('#filter-module') as HTMLSelectElement).value).toBe(
      'performance_budget',
    );
    expect(all(el, '#findings-title ~ ul > li')).toHaveLength(3);
  });

  it('writes the panel and the findings in Portuguese and back, without asking the backend again', async () => {
    const { api, fixture, router, el } = await boot(backend(), 'pt-BR');
    await runWith(fixture, router, el, ['performance_budget']);
    expect(text(el.querySelector('#performance-budget-title'))).toBe(
      ptBR.performance_budget.heading,
    );
    expect(text(el.querySelector('#findings-title ~ ul'))).toContain(
      ptBR.findings.performance_budget.draw_calls_over.title,
    );
    const asked = api.requests.length;
    await TestBed.inject(I18nService).activate('en', false);
    await settle(fixture);
    expect(text(el.querySelector('#performance-budget-title'))).toBe(en.performance_budget.heading);
    expect(api.requests).toHaveLength(asked);
  });
});

const LOCALES = { en, 'pt-BR': ptBR, es, ja, ko, 'zh-CN': zhCN, 'zh-TW': zhTW } as const;

describe.each(Object.entries(LOCALES))(
  'f11.acceptance: every code of the module has its own text in %s',
  (tag) => {
    it('writes each of the 11 codes, and every captureProblem, from the locale file, never the fallback', async () => {
      await startI18n({ hint: tag, locales: { index, ...LOCALES } });
      const codes = TestBed.inject(CodeMessages);
      const i18n = TestBed.inject(I18nService);
      const problems = Object.keys(en.values.capture_problem);
      expect(problems).toHaveLength(17);
      const cases: [string, Record<string, unknown>][] = [
        ...problems.map((captureProblem): [string, Record<string, unknown>] => [
          'performance_budget.capture_invalid',
          { captureProblem, capturePointer: '/frames/3' },
        ]),
        ['performance_budget.capture_invalid', { captureProblem: 'syntax', capturePointer: '' }],
        ['performance_budget.capture_empty', {}],
        ['performance_budget.captures_not_analyzed', { maxCaptures: 6, capturesTotal: 8 }],
        ['performance_budget.frames_without_scene', { unscopedFrames: 14 }],
        [
          'performance_budget.low_fps_sustained',
          {
            sceneId: 'boss',
            minFps: 45,
            sustainMs: 2000,
            lowFpsRuns: 3,
            longestLowFpsMs: 6320,
            lowestFps: 25,
            firstFrameIndex: 2652,
            startMs: 53340,
          },
        ],
        [
          'performance_budget.frame_spikes',
          {
            sceneId: 'boss',
            spikeMs: 100,
            maxSpikes: 0,
            spikeFrames: 2,
            worstFrameMs: 150,
            firstFrameIndex: 300,
            startMs: 6000,
          },
        ],
        [
          'performance_budget.draw_calls_over',
          {
            sceneId: 'boss',
            maxDrawCalls: 3000,
            drawCallsP95: 3400,
            peakDrawCalls: 3400,
            firstFrameIndex: 2630,
            startMs: 52860,
          },
        ],
        [
          'performance_budget.memory_over',
          {
            sceneId: 'boss',
            maxMemoryBytes: 2147483648,
            peakMemoryBytes: 3000000000,
            firstFrameIndex: 9,
            startMs: 180,
          },
        ],
        [
          'performance_budget.memory_growth',
          {
            sceneId: 'boss',
            maxGrowthBytesPerMinute: 62914560,
            growthBytesPerMinute: 157286400,
            memoryStartBytes: 633339904,
            memoryEndBytes: 727711744,
            firstFrameIndex: 250,
            startMs: 5000,
          },
        ],
        [
          'performance_budget.capture_gap',
          { sceneId: 'boss', gaps: 2, longestGapMs: 1000, firstFrameIndex: 3051, startMs: 65280 },
        ],
        ['performance_budget.scene_not_captured', { sceneId: 'menu' }],
      ];
      for (const [code, params] of cases) {
        const result = codes.findingText(code, params);
        const label = `${code} ${JSON.stringify(params)}`;
        expect(result.title, label).not.toBe(i18n.format('fallback.finding.title', { code }));
        expect(result.description, label).not.toContain('{');
        expect(result.remediation, label).toBeTruthy();
      }
      const whole = codes.findingText('performance_budget.capture_invalid', {
        captureProblem: 'syntax',
        capturePointer: '',
      });
      expect(whole.description).toContain(i18n.format('performance_budget.pointer_root'));
      expect(whole.description).toContain(i18n.format('values.capture_problem.syntax'));
    });
  },
);
