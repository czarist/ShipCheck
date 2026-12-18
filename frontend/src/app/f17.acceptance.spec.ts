// F17 acceptance (docs/testing.md layer 6, "Acceptance traceability"): the Session Stability results screen and the
// module choice in the whole app (router, shell, mocked API), in English and Portuguese, and the texts of every new
// code in every shipped language. What needs a real browser (strict CSP, axe in every language, keyboard, overflow) is
// in tests/browser/f17.acceptance.pw.ts.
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
import { soakLogs } from '../testing/session-stability-fixtures';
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
    moduleId: 'session_stability',
    code,
    severity,
    params,
    location: { path: 'soak.session-stability.json', line: null },
    evidence: { excerpt: null },
  }) as PlannedFinding;

const RESOURCE = { resourceId: 'process_memory', resourceKind: 'memory' } as const;

/** Some findings of the broken sample (docs/session-stability.md 8.4), in the order of the core. */
const BROKEN_FINDINGS: PlannedFinding[] = [
  finding(
    'session_stability.bytes_leak_suspected',
    {
      ...RESOURCE,
      trendBytesPerMinute: 15733657,
      maxTrendBytesPerMinute: 5242880,
      startBytes: 838860800,
      endBytes: 1558183936,
      analyzedMs: 3300000,
    },
    'high',
  ),
  finding('session_stability.bytes_step_up', {
    resourceId: 'texture_cache',
    resourceKind: 'gpu_memory',
    stepBytes: 125829120,
    minStepBytes: 52428800,
    stepMs: 1800000,
  }),
  finding('session_stability.series_gap', {
    resourceId: 'scene_objects',
    sampleGaps: 2,
    longestSampleGapMs: 90000,
    firstGapMs: 1200000,
    maxGapMs: 60000,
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
        moduleId: 'session_stability',
        schema: 'session_stability.summary/1',
        document: soakLogs(),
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
  typeInto(el.querySelector('#project-name') as HTMLInputElement, 'Soak');
  await settle(fixture);
  submit(el.querySelector('main form') as HTMLFormElement);
  await idle(fixture);
  for (const id of modules) check(el.querySelector(`#run-module-${id}`) as HTMLInputElement, true);
  typeInto(el.querySelector('#run-path') as HTMLInputElement, '/home/dev/exports/soak');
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

describe('f17.acceptance: the Session Stability module in the app', () => {
  it('offers the module in the new-run form from GET /modules and starts a run with only that module', async () => {
    const { api, fixture, router, el } = await boot(backend());
    await go(fixture, router, '/projects');
    typeInto(el.querySelector('#project-name') as HTMLInputElement, 'Soak');
    await settle(fixture);
    submit(el.querySelector('main form') as HTMLFormElement);
    await idle(fixture);
    const box = el.querySelector('#run-module-session_stability') as HTMLInputElement;
    expect(box).not.toBeNull();
    expect(text(el.querySelector('label[for="run-module-session_stability"]'))).toBe(
      en.modules.name.session_stability,
    );
    expect(text(el.querySelector('#run-module-description-session_stability'))).toBe(
      en.modules.description.session_stability,
    );
    check(box, true);
    typeInto(el.querySelector('#run-path') as HTMLInputElement, '/home/dev/exports/soak');
    await settle(fixture);
    submit(el.querySelector('main form') as HTMLFormElement);
    await idle(fixture);
    const started = api.requests.filter(
      (request) => request.method === 'POST' && request.path.endsWith('/runs'),
    );
    expect(started.map((request) => JSON.parse(request.body))).toEqual([
      {
        input: { kind: 'folder', path: '/home/dev/exports/soak' },
        moduleIds: ['session_stability'],
      },
    ]);
  });

  it('shows the resource cards with their trend charts and tables, the AI summary panel and the findings with the times as minutes', async () => {
    const { fixture, router, el } = await boot(backend());
    await runWith(fixture, router, el, ['session_stability']);
    expect(text(el.querySelector('#session-stability-title'))).toBe(en.session_stability.heading);
    expect(all(el, 'li[data-resource]')).toHaveLength(6);
    expect(all(el, 'svg[data-chart="session-trend"]')).toHaveLength(5);
    expect(all(el, 'details[data-part="trend-table"]')).toHaveLength(5);
    expect(all(el, 'app-ai-report-panel')).toHaveLength(1);
    expect(text(el.querySelector('app-ai-report-panel h2'))).toContain(
      en.modules.name.session_stability,
    );
    const list = text(el.querySelector('#findings-title ~ ul'));
    expect(list).toContain(en.findings.session_stability.bytes_leak_suspected.title);
    expect(list).toContain('over 55 minutes after the warm-up');
    expect(list).not.toContain('3,300,000');
  });

  it('"Show the findings of this module" filters the list to the module', async () => {
    const { fixture, router, el } = await boot(backend());
    await runWith(fixture, router, el, []);
    (el.querySelector('#session-stability-show-findings') as HTMLButtonElement).click();
    await idle(fixture);
    expect((el.querySelector('#filter-module') as HTMLSelectElement).value).toBe(
      'session_stability',
    );
    expect(all(el, '#findings-title ~ ul > li')).toHaveLength(3);
  });

  it('writes the panel and the findings in Portuguese and back, without asking the backend again', async () => {
    const { api, fixture, router, el } = await boot(backend(), 'pt-BR');
    await runWith(fixture, router, el, ['session_stability']);
    expect(text(el.querySelector('#session-stability-title'))).toBe(ptBR.session_stability.heading);
    expect(text(el.querySelector('#findings-title ~ ul'))).toContain(
      ptBR.findings.session_stability.bytes_leak_suspected.title,
    );
    const asked = api.requests.length;
    await TestBed.inject(I18nService).activate('en', false);
    await settle(fixture);
    expect(text(el.querySelector('#session-stability-title'))).toBe(en.session_stability.heading);
    expect(api.requests).toHaveLength(asked);
  });
});

const LOCALES = { en, 'pt-BR': ptBR, es, ja, ko, 'zh-CN': zhCN, 'zh-TW': zhTW } as const;

describe.each(Object.entries(LOCALES))(
  'f17.acceptance: every code of the module has its own text in %s',
  (tag) => {
    it('writes each of the 9 codes, and every sessionProblem, kind and reason, from the locale file, never the fallback', async () => {
      await startI18n({ hint: tag, locales: { index, ...LOCALES } });
      const codes = TestBed.inject(CodeMessages);
      const i18n = TestBed.inject(I18nService);
      const problems = Object.keys(en.values.session_problem);
      expect(problems).toHaveLength(16);
      expect(Object.keys(en.values.resource_kind)).toHaveLength(6);
      expect(Object.keys(en.values.not_judged_reason)).toHaveLength(3);
      const cases: [string, Record<string, unknown>][] = [
        ...problems.map((sessionProblem): [string, Record<string, unknown>] => [
          'session_stability.log_invalid',
          { sessionProblem, sessionPointer: '/resources/1/unit' },
        ]),
        ['session_stability.log_invalid', { sessionProblem: 'syntax', sessionPointer: '' }],
        ['session_stability.log_empty', {}],
        ['session_stability.logs_not_analyzed', { maxSessionLogs: 3, sessionLogsTotal: 9 }],
        ['session_stability.logs_not_analyzed', { maxSessionLogs: 3, sessionLogsTotal: 4 }],
        ...Object.keys(en.values.not_judged_reason).map(
          (notJudgedReason): [string, Record<string, unknown>] => [
            'session_stability.resource_not_judged',
            {
              resourceId: 'open_handles',
              notJudgedReason,
              analyzedMs: 600000,
              minAnalyzedMs: 900000,
              windowSamples: 12,
              minSamples: 64,
              binsFilled: 5,
              minBins: 24,
            },
          ],
        ),
        [
          'session_stability.series_gap',
          {
            resourceId: 'open_handles',
            sampleGaps: 2,
            longestSampleGapMs: 90000,
            firstGapMs: 1200000,
            maxGapMs: 60000,
          },
        ],
        [
          'session_stability.bytes_step_up',
          { ...RESOURCE, stepBytes: 125829120, minStepBytes: 52428800, stepMs: 1800000 },
        ],
        [
          'session_stability.items_step_up',
          {
            ...RESOURCE,
            resourceKind: 'handles',
            stepItems: 400,
            minStepItems: 100,
            stepMs: 1800000,
          },
        ],
        [
          'session_stability.bytes_leak_suspected',
          {
            ...RESOURCE,
            trendBytesPerMinute: 15733657,
            maxTrendBytesPerMinute: 5242880,
            startBytes: 838860800,
            endBytes: 1558183936,
            analyzedMs: 3300000,
          },
        ],
        [
          'session_stability.items_leak_suspected',
          {
            ...RESOURCE,
            resourceKind: 'threads',
            trendItemsPerMinute: 40,
            maxTrendItemsPerMinute: 10,
            startItems: 8,
            endItems: 2200,
            analyzedMs: 3300000,
          },
        ],
      ];
      for (const [code, params] of cases) {
        const result = codes.findingText(code, params);
        const label = `${code} ${JSON.stringify(params)}`;
        expect(result.title, label).not.toBe(i18n.format('fallback.finding.title', { code }));
        expect(result.description, label).not.toContain('{');
        expect(result.remediation, label).toBeTruthy();
      }
      const whole = codes.findingText('session_stability.log_invalid', {
        sessionProblem: 'time_order',
        sessionPointer: '',
      });
      expect(whole.description).toContain(i18n.format('session_stability.pointer_root'));
      expect(whole.description).toContain(i18n.format('values.session_problem.time_order'));
      const leak = codes.findingText('session_stability.bytes_leak_suspected', {
        ...RESOURCE,
        trendBytesPerMinute: 15733657,
        maxTrendBytesPerMinute: 5242880,
        startBytes: 838860800,
        endBytes: 1558183936,
        analyzedMs: 3300000,
      });
      expect(leak.description).toContain(new Intl.NumberFormat(tag).format(55));
      expect(leak.description).toContain(i18n.format('values.resource_kind.memory'));
    });

    it('names the module in the language of the page', async () => {
      await startI18n({ hint: tag, locales: { index, ...LOCALES } });
      const names = {
        en: 'Session stability',
        es: 'Estabilidad de sesión',
        ja: 'セッションの安定性',
        ko: '세션 안정성',
        'pt-BR': 'Estabilidade de sessão',
        'zh-CN': '会话稳定性',
        'zh-TW': '工作階段穩定性',
      } as const;
      expect(TestBed.inject(I18nService).t('modules.name.session_stability')).toBe(
        names[tag as keyof typeof names],
      );
    });
  },
);
