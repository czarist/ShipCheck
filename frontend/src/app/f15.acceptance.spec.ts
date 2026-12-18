// F15 acceptance (docs/testing.md layer 6, "Acceptance traceability"): the UI Contrast results screen and the module
// choice in the whole app (router, shell, mocked API), in English and Portuguese, and the texts of every new code in
// every shipped language. What needs a real browser (strict CSP, axe in every language, keyboard, overflow) is in
// tests/browser/f15.acceptance.pw.ts.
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
import { brokenExports } from '../testing/ui-contrast-fixtures';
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
    moduleId: 'ui_contrast',
    code,
    severity,
    params,
    location: { path: 'screens.ui-contrast.json', line: null },
    evidence: { excerpt: null },
  }) as PlannedFinding;

/** The findings of the broken sample (docs/ui-contrast.md 8.4), in the order of the core. */
const BROKEN_FINDINGS: PlannedFinding[] = [
  finding(
    'ui_contrast.component_contrast_low',
    {
      screenId: 'main_menu',
      elementId: 'play_border',
      ratioHundredths: 157,
      requiredHundredths: 300,
    },
    'high',
  ),
  finding('ui_contrast.text_contrast_low', {
    screenId: 'main_menu',
    elementId: 'error_text',
    ratioHundredths: 407,
    requiredHundredths: 450,
    sizeClass: 'normal',
  }),
  finding('ui_contrast.cvd_collapse', {
    screenId: 'hud',
    elementId: 'danger_label',
    visionMode: 'protanopia',
    ratioHundredths: 525,
    simulatedRatioHundredths: 328,
    requiredHundredths: 450,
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
        moduleId: 'ui_contrast',
        schema: 'ui_contrast.summary/1',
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

describe('f15.acceptance: the UI Contrast module in the app', () => {
  it('offers the module in the new-run form from GET /modules and starts a run with only that module', async () => {
    const { api, fixture, router, el } = await boot(backend());
    await go(fixture, router, '/projects');
    typeInto(el.querySelector('#project-name') as HTMLInputElement, 'Dungeon');
    await settle(fixture);
    submit(el.querySelector('main form') as HTMLFormElement);
    await idle(fixture);
    const box = el.querySelector('#run-module-ui_contrast') as HTMLInputElement;
    expect(box).not.toBeNull();
    expect(text(el.querySelector('label[for="run-module-ui_contrast"]'))).toBe(
      en.modules.name.ui_contrast,
    );
    expect(text(el.querySelector('#run-module-description-ui_contrast'))).toBe(
      en.modules.description.ui_contrast,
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
        moduleIds: ['ui_contrast'],
      },
    ]);
  });

  it('shows the element cards with the four colour pairs, the AI summary panel and the findings with the ratios divided by 100', async () => {
    const { fixture, router, el } = await boot(backend());
    await runWith(fixture, router, el, ['ui_contrast']);
    expect(text(el.querySelector('#ui-contrast-title'))).toBe(en.ui_contrast.heading);
    const items = brokenExports().exports[0]?.items ?? [];
    expect(all(el, 'li[data-item]')).toHaveLength(items.length);
    expect(all(el, 'li[data-item]:first-child li[data-vision]')).toHaveLength(4);
    expect(all(el, 'app-ai-report-panel')).toHaveLength(1);
    expect(text(el.querySelector('app-ai-report-panel h2'))).toContain(en.modules.name.ui_contrast);
    const list = text(el.querySelector('#findings-title ~ ul'));
    expect(list).toContain(en.findings.ui_contrast.text_contrast_low.title);
    expect(list).toContain('contrast ratio of 4.07 to 1');
    expect(list).toContain('3.28 to 1');
    expect(list).not.toContain('407');
  });

  it('"Show the findings of this module" filters the list to the module', async () => {
    const { fixture, router, el } = await boot(backend());
    await runWith(fixture, router, el, []);
    (el.querySelector('#ui-contrast-show-findings') as HTMLButtonElement).click();
    await idle(fixture);
    expect((el.querySelector('#filter-module') as HTMLSelectElement).value).toBe('ui_contrast');
    expect(all(el, '#findings-title ~ ul > li')).toHaveLength(3);
  });

  it('writes the panel and the findings in Portuguese and back, without asking the backend again', async () => {
    const { api, fixture, router, el } = await boot(backend(), 'pt-BR');
    await runWith(fixture, router, el, ['ui_contrast']);
    expect(text(el.querySelector('#ui-contrast-title'))).toBe(ptBR.ui_contrast.heading);
    expect(text(el.querySelector('#findings-title ~ ul'))).toContain(
      ptBR.findings.ui_contrast.text_contrast_low.title,
    );
    expect(text(el.querySelector('#findings-title ~ ul'))).toContain('4,07 para 1');
    const asked = api.requests.length;
    await TestBed.inject(I18nService).activate('en', false);
    await settle(fixture);
    expect(text(el.querySelector('#ui-contrast-title'))).toBe(en.ui_contrast.heading);
    expect(api.requests).toHaveLength(asked);
  });
});

const LOCALES = { en, 'pt-BR': ptBR, es, ja, ko, 'zh-CN': zhCN, 'zh-TW': zhTW } as const;

describe.each(Object.entries(LOCALES))(
  'f15.acceptance: every code of the module has its own text in %s',
  (tag) => {
    it('writes each of the 7 codes, and every exportProblem, vision mode and size class, from the locale file, never the fallback', async () => {
      await startI18n({ hint: tag, locales: { index, ...LOCALES } });
      const codes = TestBed.inject(CodeMessages);
      const i18n = TestBed.inject(I18nService);
      const problems = Object.keys(en.values.export_problem);
      expect(problems).toHaveLength(15);
      expect(Object.keys(en.values.vision_mode)).toHaveLength(3);
      expect(Object.keys(en.values.size_class)).toHaveLength(2);
      const element = { screenId: 'hud', elementId: 'danger_label' };
      const cases: [string, Record<string, unknown>][] = [
        ...problems.map((exportProblem): [string, Record<string, unknown>] => [
          'ui_contrast.export_invalid',
          { exportProblem, exportPointer: '/screens/0/id' },
        ]),
        ['ui_contrast.export_invalid', { exportProblem: 'syntax', exportPointer: '' }],
        ['ui_contrast.export_empty', {}],
        ['ui_contrast.exports_not_analyzed', { maxExports: 4, exportsTotal: 9 }],
        ['ui_contrast.exports_not_analyzed', { maxExports: 4, exportsTotal: 5 }],
        ...Object.keys(en.values.size_class).map((sizeClass): [string, Record<string, unknown>] => [
          'ui_contrast.text_contrast_low',
          { ...element, ratioHundredths: 407, requiredHundredths: 450, sizeClass },
        ]),
        [
          'ui_contrast.component_contrast_low',
          { ...element, ratioHundredths: 157, requiredHundredths: 300 },
        ],
        ...Object.keys(en.values.vision_mode).map(
          (visionMode): [string, Record<string, unknown>] => [
            'ui_contrast.cvd_collapse',
            {
              ...element,
              visionMode,
              ratioHundredths: 525,
              simulatedRatioHundredths: 328,
              requiredHundredths: 450,
            },
          ],
        ),
        ['ui_contrast.findings_truncated', { maxFindings: 200, findingsTotal: 431 }],
        ['ui_contrast.findings_truncated', { maxFindings: 200, findingsTotal: 201 }],
      ];
      for (const [code, params] of cases) {
        const result = codes.findingText(code, params);
        const label = `${code} ${JSON.stringify(params)}`;
        expect(result.title, label).not.toBe(i18n.format('fallback.finding.title', { code }));
        expect(result.description, label).not.toContain('{');
        expect(result.remediation, label).toBeTruthy();
      }
      const whole = codes.findingText('ui_contrast.export_invalid', {
        exportProblem: 'syntax',
        exportPointer: '',
      });
      expect(whole.description).toContain(i18n.format('ui_contrast.pointer_root'));
      expect(whole.description).toContain(i18n.format('values.export_problem.syntax'));
      const low = codes.findingText('ui_contrast.text_contrast_low', {
        ...element,
        ratioHundredths: 407,
        requiredHundredths: 450,
        sizeClass: 'normal',
      });
      expect(low.description).toContain(new Intl.NumberFormat(tag).format(4.07));
    });

    it('names the module in the language of the page', async () => {
      await startI18n({ hint: tag, locales: { index, ...LOCALES } });
      const names = {
        en: 'UI contrast',
        es: 'Contraste de la interfaz',
        ja: 'UIのコントラスト',
        ko: 'UI 대비',
        'pt-BR': 'Contraste da interface',
        'zh-CN': '界面对比度',
        'zh-TW': '介面對比度',
      } as const;
      expect(TestBed.inject(I18nService).t('modules.name.ui_contrast')).toBe(
        names[tag as keyof typeof names],
      );
    });
  },
);
