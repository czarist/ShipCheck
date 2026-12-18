// F4 acceptance, stage 1 (docs/testing.md layer 6, "Acceptance traceability"): the module choice of the new-run form,
// the Input Sequence panel and the findings of its codes, in the whole app (router, shell, mocked API), in English and
// Portuguese. What needs a real browser (strict CSP, axe, keyboard, overflow) is in tests/browser/f4.acceptance.pw.ts.
import { ApplicationRef } from '@angular/core';
import { type ComponentFixture, TestBed } from '@angular/core/testing';
import { Router, provideRouter, withComponentInputBinding } from '@angular/router';
import { afterEach, describe, expect, it, vi } from 'vitest';
import en from '../locales/en.json';
import ptBR from '../locales/pt-BR.json';
import { API_EXAMPLES } from '../testing/generated/api-examples';
import { startI18n } from '../testing/harness';
import { goldenBroken, mixedSession } from '../testing/input-sequence-fixtures';
import { MockApi, type PlannedFinding } from '../testing/mock-api';
import { all, check, idle, submit, text, type as typeInto, until } from '../testing/page-helpers';
import { settle } from '../testing/harness';
import { App } from './app';
import { routes } from './app.routes';
import { POLL_INTERVAL_MS } from './core/tokens';
import { I18nService } from './i18n/i18n.service';

afterEach(() => {
  vi.restoreAllMocks();
  document.body.innerHTML = '';
});

const sequenceFinding = (
  code: string,
  params: Record<string, unknown>,
  path: string | null,
  severity: PlannedFinding['severity'] = 'high',
): PlannedFinding =>
  ({
    moduleId: 'input_sequence',
    code,
    severity,
    params,
    location: { path, line: null },
    evidence: { excerpt: null },
  }) as PlannedFinding;

/** A backend whose runs put both module results; the modules named in the request decide which of them stay. */
function backend(): MockApi {
  const api = new MockApi({ empty: true });
  api.runPlan = () => ({
    artifacts: 9,
    outcome: 'completed',
    findings: [
      sequenceFinding(
        'input_sequence.sequence_invalid',
        { sequenceProblem: 'time_order', sequencePointer: '' },
        'takes/broken.input-sequence.json',
      ),
      sequenceFinding(
        'input_sequence.sequences_not_analyzed',
        { maxSequences: 6, sequencesTotal: 8 },
        null,
        'medium',
      ),
      {
        moduleId: 'build_integrity',
        code: 'build_integrity.manifest_missing',
        severity: 'high',
        params: {},
        location: { path: null, line: null },
        evidence: { excerpt: null },
      } as PlannedFinding,
    ],
    results: [
      {
        moduleId: 'build_integrity',
        document: API_EXAMPLES.getModuleResult['200'].noManifest.document,
      },
      { moduleId: 'input_sequence', schema: 'input_sequence.summary/1', document: mixedSession() },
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

/** Creates a project, starts a run on a typed path with the chosen modules and opens the finished run. */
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
  typeInto(el.querySelector('#run-path') as HTMLInputElement, '/home/dev/recordings/racer');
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

const startBodies = (api: MockApi): unknown[] =>
  api.requests
    .filter((request) => request.method === 'POST' && request.path.endsWith('/runs'))
    .map((request) => JSON.parse(request.body));

describe('f4.acceptance: the module choice, the Input Sequence panel and its findings in the app', () => {
  it('starts a run limited to the chosen module: only its panel and findings, the other module skipped', async () => {
    const { api, fixture, router, el } = await boot(backend());
    await runWith(fixture, router, el, ['input_sequence']);
    expect(startBodies(api)).toEqual([
      {
        input: { kind: 'folder', path: '/home/dev/recordings/racer' },
        moduleIds: ['input_sequence'],
      },
    ]);
    expect(text(el.querySelector('#input-sequence-title'))).toBe(en.input_sequence.heading);
    expect(el.querySelector('#integrity-title')).toBeNull();
    const modules = all(el, '#modules-title ~ div tbody tr').map((row) => text(row));
    expect(modules).toHaveLength(8);
    expect(modules.find((row) => row.includes(en.modules.name.build_integrity))).toContain(
      en.modules.status.skipped,
    );
    const list = text(el.querySelector('#findings-title ~ ul'));
    expect(list).toContain(en.findings.input_sequence.sequence_invalid.title);
    expect(list).toContain(en.findings.input_sequence.sequences_not_analyzed.title);
    expect(list).not.toContain(en.findings.build_integrity.manifest_missing.title);
    // The position of an unreadable recording is "the whole recording", never an empty text.
    expect(list).toContain(en.input_sequence.pointer_root);
  });

  it('F4 stage 2: shows the charts of the B11 result (a timeline per recording, a curve per axis) and the AI report panel of the module, which does not draw anything from the report', async () => {
    const api = backend();
    const plan = api.runPlan.bind(api);
    api.runPlan = (...args) => ({
      ...plan(...args),
      results: [
        {
          moduleId: 'input_sequence',
          schema: 'input_sequence.summary/1',
          document: goldenBroken(),
        },
      ],
    });
    const { fixture, router, el } = await boot(api);
    await runWith(fixture, router, el, ['input_sequence']);
    expect(all(el, 'svg[data-chart="timeline"]')).toHaveLength(2);
    expect(all(el, 'svg[data-chart="curve"]')).toHaveLength(4);
    expect(all(el, 'app-ai-report-panel')).toHaveLength(1);
    expect(text(el.querySelector('app-ai-report-panel h2'))).toContain(
      en.modules.name.input_sequence,
    );
  });

  it('starts a run for every module when none is chosen, and shows both panels', async () => {
    const { api, fixture, router, el } = await boot(backend());
    await runWith(fixture, router, el, []);
    expect(startBodies(api)).toEqual([
      { input: { kind: 'folder', path: '/home/dev/recordings/racer' } },
    ]);
    expect(el.querySelector('#input-sequence-title')).not.toBeNull();
    expect(el.querySelector('#integrity-title')).not.toBeNull();
    expect(text(el.querySelector('#findings-title ~ ul'))).toContain(
      en.findings.build_integrity.manifest_missing.title,
    );
  });

  it('shows each recording with its state and measurements, and "Show the findings of this module" filters the list', async () => {
    const { fixture, router, el } = await boot(backend());
    await runWith(fixture, router, el, []);
    expect(all(el, 'li[data-recording]')).toHaveLength(3);
    expect(text(el.querySelector('#input-sequence-not-analyzed'))).toContain('3 of 8');
    const buttons = all(el, '#input-sequence button');
    (buttons.at(-1) as HTMLButtonElement).click();
    await idle(fixture);
    expect((el.querySelector('#filter-module') as HTMLSelectElement).value).toBe('input_sequence');
    expect(all(el, '#findings-title ~ ul > li')).toHaveLength(2);
  });

  it('writes the form, the panel and the findings in Portuguese and back, without asking the backend again', async () => {
    const { api, fixture, router, el } = await boot(backend(), 'pt-BR');
    await runWith(fixture, router, el, ['input_sequence']);
    expect(text(el.querySelector('#input-sequence-title'))).toBe(ptBR.input_sequence.heading);
    expect(text(el.querySelector('#findings-title ~ ul'))).toContain(
      ptBR.findings.input_sequence.sequence_invalid.title,
    );
    expect(text(el.querySelector('#input-sequence-not-analyzed'))).toContain('3 de 8');
    const asked = api.requests.length;
    await TestBed.inject(I18nService).activate('en', false);
    await settle(fixture);
    expect(text(el.querySelector('#input-sequence-title'))).toBe(en.input_sequence.heading);
    expect(text(el.querySelector('#findings-title ~ ul'))).toContain(
      en.findings.input_sequence.sequence_invalid.title,
    );
    expect(api.requests).toHaveLength(asked);
  });
});
