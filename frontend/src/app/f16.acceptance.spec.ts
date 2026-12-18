// F16 acceptance (docs/testing.md layer 6, "Acceptance traceability"): the Layout Stress results screen and the module
// choice in the whole app (router, shell, mocked API), in English and Portuguese, and the texts of every new code in
// every shipped language. What needs a real browser (strict CSP, axe in every language, keyboard, overflow) is in
// tests/browser/f16.acceptance.pw.ts.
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
import { brokenExports } from '../testing/layout-stress-fixtures';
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
    moduleId: 'layout_stress',
    code,
    severity,
    params,
    location: { path: 'layouts.layout-stress.json', line: null },
    evidence: { excerpt: null },
  }) as PlannedFinding;

const VIEWPORT = { screenId: 'inventory', viewportWidthPx: 1280, viewportHeightPx: 720 } as const;

/** Some findings of the broken sample (docs/layout-stress.md 8.4), in the order of the core. */
const BROKEN_FINDINGS: PlannedFinding[] = [
  finding(
    'layout_stress.element_outside_viewport',
    { ...VIEWPORT, elementId: 'use_button', outsideViewportPermille: 125 },
    'high',
  ),
  finding('layout_stress.target_too_small', {
    ...VIEWPORT,
    elementId: 'shop_button',
    widthPx: 40,
    heightPx: 40,
    requiredPx: 44,
  }),
  finding('layout_stress.interactive_overlap', {
    ...VIEWPORT,
    elementId: 'heal_button',
    otherElementId: 'buff_button',
    overlapPermille: 400,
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
        moduleId: 'layout_stress',
        schema: 'layout_stress.summary/1',
        document: brokenExports(),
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
  typeInto(el.querySelector('#run-path') as HTMLInputElement, '/home/dev/exports/dungeon');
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

describe('f16.acceptance: the Layout Stress module in the app', () => {
  it('offers the module in the new-run form from GET /modules and starts a run with only that module', async () => {
    const { api, fixture, router, el } = await boot(backend());
    await go(fixture, router, '/projects');
    typeInto(el.querySelector('#project-name') as HTMLInputElement, 'Dungeon');
    await settle(fixture);
    submit(el.querySelector('main form') as HTMLFormElement);
    await idle(fixture);
    const box = el.querySelector('#run-module-layout_stress') as HTMLInputElement;
    expect(box).not.toBeNull();
    expect(text(el.querySelector('label[for="run-module-layout_stress"]'))).toBe(
      en.modules.name.layout_stress,
    );
    expect(text(el.querySelector('#run-module-description-layout_stress'))).toBe(
      en.modules.description.layout_stress,
    );
    check(box, true);
    typeInto(el.querySelector('#run-path') as HTMLInputElement, '/home/dev/exports/dungeon');
    await settle(fixture);
    submit(el.querySelector('main form') as HTMLFormElement);
    await idle(fixture);
    const started = api.requests.filter(
      (request) => request.method === 'POST' && request.path.endsWith('/runs'),
    );
    expect(started.map((request) => JSON.parse(request.body))).toEqual([
      {
        input: { kind: 'folder', path: '/home/dev/exports/dungeon' },
        moduleIds: ['layout_stress'],
      },
    ]);
  });

  it('shows the layout cards with the figure and its table, the AI summary panel and the findings with the parts as percentages', async () => {
    const { fixture, router, el } = await boot(backend());
    await runWith(fixture, router, el, ['layout_stress']);
    expect(text(el.querySelector('#layout-stress-title'))).toBe(en.layout_stress.heading);
    const layouts = brokenExports().exports[0]?.layouts ?? [];
    expect(all(el, 'li[data-layout]')).toHaveLength(layouts.length);
    expect(all(el, 'svg[data-chart="layout-figure"]')).toHaveLength(
      layouts.filter((layout) => layout.items.length > 0).length,
    );
    expect(all(el, 'app-ai-report-panel')).toHaveLength(1);
    expect(text(el.querySelector('app-ai-report-panel h2'))).toContain(
      en.modules.name.layout_stress,
    );
    const list = text(el.querySelector('#findings-title ~ ul'));
    expect(list).toContain(en.findings.layout_stress.target_too_small.title);
    expect(list).toContain('12.5% of the element');
    expect(list).toContain('share 40% of the smaller visible region');
    expect(list).not.toContain('125');
  });

  it('"Show the findings of this module" filters the list to the module', async () => {
    const { fixture, router, el } = await boot(backend());
    await runWith(fixture, router, el, []);
    (el.querySelector('#layout-stress-show-findings') as HTMLButtonElement).click();
    await idle(fixture);
    expect((el.querySelector('#filter-module') as HTMLSelectElement).value).toBe('layout_stress');
    expect(all(el, '#findings-title ~ ul > li')).toHaveLength(3);
  });

  it('writes the panel and the findings in Portuguese and back, without asking the backend again', async () => {
    const { api, fixture, router, el } = await boot(backend(), 'pt-BR');
    await runWith(fixture, router, el, ['layout_stress']);
    expect(text(el.querySelector('#layout-stress-title'))).toBe(ptBR.layout_stress.heading);
    expect(text(el.querySelector('#findings-title ~ ul'))).toContain(
      ptBR.findings.layout_stress.target_too_small.title,
    );
    expect(text(el.querySelector('#findings-title ~ ul'))).toContain('12,5% do elemento');
    const asked = api.requests.length;
    await TestBed.inject(I18nService).activate('en', false);
    await settle(fixture);
    expect(text(el.querySelector('#layout-stress-title'))).toBe(en.layout_stress.heading);
    expect(api.requests).toHaveLength(asked);
  });
});

const LOCALES = { en, 'pt-BR': ptBR, es, ja, ko, 'zh-CN': zhCN, 'zh-TW': zhTW } as const;

describe.each(Object.entries(LOCALES))(
  'f16.acceptance: every code of the module has its own text in %s',
  (tag) => {
    it('writes each of the 12 codes, and every layoutProblem, from the locale file, never the fallback', async () => {
      await startI18n({ hint: tag, locales: { index, ...LOCALES } });
      const codes = TestBed.inject(CodeMessages);
      const i18n = TestBed.inject(I18nService);
      const problems = Object.keys(en.values.layout_problem);
      expect(problems).toHaveLength(16);
      const element = { ...VIEWPORT, elementId: 'use_button' };
      const cases: [string, Record<string, unknown>][] = [
        ...problems.map((layoutProblem): [string, Record<string, unknown>] => [
          'layout_stress.export_invalid',
          { layoutProblem, layoutPointer: '/layouts/0/elements/1/parent' },
        ]),
        ['layout_stress.export_invalid', { layoutProblem: 'syntax', layoutPointer: '' }],
        ['layout_stress.export_empty', {}],
        ['layout_stress.exports_not_analyzed', { maxExports: 4, exportsTotal: 9 }],
        ['layout_stress.exports_not_analyzed', { maxExports: 4, exportsTotal: 5 }],
        ['layout_stress.element_offscreen', element],
        ['layout_stress.element_outside_viewport', { ...element, outsideViewportPermille: 125 }],
        ['layout_stress.element_outside_safe_area', { ...element, outsideSafeAreaPermille: 500 }],
        ['layout_stress.element_clipped', { ...element, clippedPermille: 333 }],
        [
          'layout_stress.interactive_overlap',
          { ...element, otherElementId: 'buff_button', overlapPermille: 400 },
        ],
        ['layout_stress.interactive_covered', { ...element, coveringElementId: 'dialog' }],
        [
          'layout_stress.target_too_small',
          { ...element, widthPx: 40, heightPx: 40, requiredPx: 44 },
        ],
        ['layout_stress.text_overflow', element],
        ['layout_stress.findings_truncated', { maxFindings: 200, findingsTotal: 431 }],
        ['layout_stress.findings_truncated', { maxFindings: 200, findingsTotal: 201 }],
      ];
      for (const [code, params] of cases) {
        const result = codes.findingText(code, params);
        const label = `${code} ${JSON.stringify(params)}`;
        expect(result.title, label).not.toBe(i18n.format('fallback.finding.title', { code }));
        expect(result.description, label).not.toContain('{');
        expect(result.remediation, label).toBeTruthy();
      }
      const whole = codes.findingText('layout_stress.export_invalid', {
        layoutProblem: 'invalid_reference',
        layoutPointer: '',
      });
      expect(whole.description).toContain(i18n.format('layout_stress.pointer_root'));
      expect(whole.description).toContain(i18n.format('values.layout_problem.invalid_reference'));
      const clipped = codes.findingText('layout_stress.element_clipped', {
        ...element,
        clippedPermille: 125,
      });
      expect(clipped.description).toContain(new Intl.NumberFormat(tag).format(12.5));
    });

    it('names the module in the language of the page', async () => {
      await startI18n({ hint: tag, locales: { index, ...LOCALES } });
      const names = {
        en: 'Layout stress',
        es: 'Estrés del diseño',
        ja: 'レイアウトストレス',
        ko: '레이아웃 스트레스',
        'pt-BR': 'Estresse de layout',
        'zh-CN': '布局压力测试',
        'zh-TW': '版面壓力測試',
      } as const;
      expect(TestBed.inject(I18nService).t('modules.name.layout_stress')).toBe(
        names[tag as keyof typeof names],
      );
    });
  },
);
