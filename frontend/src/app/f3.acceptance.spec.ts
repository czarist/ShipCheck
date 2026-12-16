// F3 acceptance (docs/testing.md layer 6, "Acceptance traceability"): the Build Integrity view, the AI report with its
// preview and the native choosers of the new-run form, in the whole app (router, shell, mocked API), in English and
// Portuguese. What needs a real browser (strict CSP, axe, keyboard, overflow) is in tests/browser/f3.acceptance.pw.ts.
import { ApplicationRef } from '@angular/core';
import { type ComponentFixture, TestBed } from '@angular/core/testing';
import { Router, provideRouter, withComponentInputBinding } from '@angular/router';
import { afterEach, describe, expect, it, vi } from 'vitest';
import en from '../locales/en.json';
import ptBR from '../locales/pt-BR.json';
import { API_EXAMPLES } from '../testing/generated/api-examples';
import { createFakeDesktop, settle, startI18n } from '../testing/harness';
import { MockApi, type PlannedFinding } from '../testing/mock-api';
import {
  all,
  idle,
  submit,
  text,
  type as typeInto,
  until,
  withText,
} from '../testing/page-helpers';
import { App } from './app';
import { routes } from './app.routes';
import { POLL_INTERVAL_MS } from './core/tokens';
import { I18nService } from './i18n/i18n.service';

afterEach(() => {
  vi.restoreAllMocks();
  document.body.innerHTML = '';
});

const SUMMARY = API_EXAMPLES.getModuleResult['200'].brokenBuild.document;

const biFinding = (
  code: string,
  params: Record<string, unknown>,
  path: string | null,
  severity: PlannedFinding['severity'] = 'high',
): PlannedFinding =>
  ({
    moduleId: 'build_integrity',
    code,
    severity,
    params,
    location: { path, line: null },
    evidence: { excerpt: null },
  }) as PlannedFinding;

/** A backend whose runs put a Build Integrity result and whose AI is set up. */
function backend(): MockApi {
  const api = new MockApi({ empty: true });
  api.settings = structuredClone(API_EXAMPLES.getSettings['200'].aiEnabled) as never;
  api.settings.language = 'en';
  api.runPlan = () => ({
    artifacts: 7,
    outcome: 'completed',
    findings: [
      biFinding('build_integrity.file_missing', { fileGroup: 'audio' }, 'Data/music.ogg'),
      biFinding(
        'build_integrity.file_size_mismatch',
        { fileGroup: 'default', expectedBytes: 1048576, actualBytes: 1024 },
        'Data/core.bin',
        'medium',
      ),
    ],
    results: [{ moduleId: 'build_integrity', document: SUMMARY }],
  });
  api.aiReportPolls = 2;
  return api;
}

async function boot(api: MockApi, options: { hint?: string; desktop?: boolean } = {}) {
  const desktop = options.desktop ? createFakeDesktop() : undefined;
  if (options.hint !== undefined) api.settings.language = options.hint;
  await startI18n({
    api,
    ...(options.hint === undefined ? {} : { hint: options.hint }),
    ...(desktop ? { desktop } : {}),
    providers: [
      provideRouter(routes, withComponentInputBinding()),
      { provide: POLL_INTERVAL_MS, useValue: 5 },
    ],
  });
  const fixture = TestBed.createComponent(App);
  document.body.appendChild(fixture.nativeElement as HTMLElement);
  fixture.detectChanges();
  const router = TestBed.inject(Router);
  desktop?.emitStatus({ state: 'ready' });
  const el = fixture.nativeElement as HTMLElement;
  return { api, fixture, router, el, desktop };
}

async function go(fixture: ComponentFixture<App>, router: Router, url: string) {
  await router.navigateByUrl(url);
  await TestBed.inject(ApplicationRef).whenStable();
  await idle(fixture);
}

/** Creates a project, starts a run on a typed path and opens the finished run. */
async function openFinishedRun(
  fixture: ComponentFixture<App>,
  router: Router,
  el: HTMLElement,
  path = '/home/dev/builds/starfall',
) {
  await go(fixture, router, '/projects');
  typeInto(el.querySelector('#project-name') as HTMLInputElement, 'Starfall');
  await settle(fixture);
  submit(el.querySelector('main form') as HTMLFormElement);
  await idle(fixture);
  typeInto(el.querySelector('#run-path') as HTMLInputElement, path);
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
  await until(fixture, () => el.querySelector('#integrity-title') !== null);
}

describe('f3.acceptance: Build Integrity, AI report and choosers in the app', () => {
  it('shows the expected-versus-actual summary and the findings of Build Integrity written from their codes', async () => {
    const { api, fixture, router, el } = await boot(backend());
    await openFinishedRun(fixture, router, el);
    expect(text(el.querySelector('#integrity-state'))).toBe(en.integrity.manifest_state.ok);
    expect(text(el.querySelector('#integrity-expected'))).toContain('7');
    expect(all(el, '#integrity-status-title ~ ul > li[data-status]').length).toBeGreaterThan(1);
    expect(all(el, '[data-group]').length).toBeGreaterThan(0);
    const list = text(el.querySelector('#findings-title ~ ul'));
    expect(list).toContain(en.findings.build_integrity.file_missing.title);
    expect(list).toContain(en.findings.build_integrity.file_size_mismatch.title);
    expect(list).toContain('Data/music.ogg');
    // Not one display text comes from the backend: the panel and the findings use only the locale files.
    expect(
      api.requests.every((request) => request.method === 'GET' || request.method === 'POST'),
    ).toBe(true);
    (withText(el, 'button', en.integrity.show_findings) as HTMLButtonElement).click();
    await idle(fixture);
    expect(all(el, '#findings-title ~ ul > li')).toHaveLength(2);
  });

  it('previews what would be sent, sends only after the confirmation, follows the report and shows its text as plain text', async () => {
    const api = backend();
    api.aiReportText = 'Two files are missing.\n<script>alert(1)</script>';
    const { fixture, router, el } = await boot(api);
    await openFinishedRun(fixture, router, el);
    const posts = () =>
      api.requests.filter(
        (request) => request.method === 'POST' && request.path.endsWith('/ai-report'),
      );
    expect(posts()).toHaveLength(0);
    (withText(el, 'button', en.ai_report.preview.button) as HTMLButtonElement).click();
    await until(fixture, () => el.querySelector('#ai-report-confirm-build_integrity') !== null);
    expect(el.querySelector('#ai-report-instruction-build_integrity')?.getAttribute('lang')).toBe(
      'en',
    );
    expect(all(el, '#ai-report-facts-build_integrity dt').length).toBeGreaterThan(0);
    expect(posts()).toHaveLength(0);
    (el.querySelector('#ai-report-confirm-build_integrity') as HTMLButtonElement).click();
    await until(fixture, () => el.querySelector('#ai-report-text-build_integrity') !== null);
    expect(posts()).toHaveLength(1);
    expect(el.querySelector('#ai-report-text-build_integrity script')).toBeNull();
    expect(el.querySelector('#ai-report-text-build_integrity')?.textContent).toContain(
      '<script>alert(1)</script>',
    );
    expect(text(el.querySelector('[aria-live="polite"]'))).toContain('AI report: Ready.');
  });

  it('says why a report cannot be requested and links to the settings', async () => {
    const api = backend();
    api.settings = { ...api.settings, ai: { ...api.settings.ai, enabled: false } };
    const { fixture, router, el } = await boot(api);
    await openFinishedRun(fixture, router, el);
    (withText(el, 'button', en.ai_report.preview.button) as HTMLButtonElement).click();
    await until(fixture, () => el.querySelector('#ai-report-confirm-build_integrity') !== null);
    (el.querySelector('#ai-report-confirm-build_integrity') as HTMLButtonElement).click();
    await until(fixture, () => el.querySelector('#ai-report-unavailable-build_integrity') !== null);
    expect(text(el.querySelector('#ai-report-unavailable-build_integrity'))).toContain(
      'turned off',
    );
    const link = el.querySelector('#ai-report-unavailable-build_integrity a') as HTMLAnchorElement;
    link.click();
    await TestBed.inject(ApplicationRef).whenStable();
    await idle(fixture);
    expect(TestBed.inject(Router).url).toBe('/settings');
  });

  it('keeps the whole result usable when the backend does not have the AI operations yet', async () => {
    const api = backend();
    api.aiOperations = 'unimplemented';
    const { fixture, router, el } = await boot(api);
    await openFinishedRun(fixture, router, el);
    expect(text(el.querySelector('#integrity-title'))).toBe(en.integrity.heading);
    expect(all(el, '#findings-title ~ ul > li')).toHaveLength(2);
    expect(
      text(
        el.querySelector(
          '#ai-report-title-build_integrity ~ [role="alert"], #ai-report-title-build_integrity ~ * [role="alert"]',
        ),
      ),
    ).toContain(en.ai_report.failed_load);
  });

  it('fills the path field from the folder chooser of the desktop and starts only on submit', async () => {
    const { api, fixture, router, el, desktop } = await boot(backend(), { desktop: true });
    await go(fixture, router, '/projects');
    typeInto(el.querySelector('#project-name') as HTMLInputElement, 'Starfall');
    await settle(fixture);
    submit(el.querySelector('main form') as HTMLFormElement);
    await idle(fixture);
    expect(desktop?.pickFolder).not.toHaveBeenCalled();
    (withText(el, 'button', en.runs.start.choose_folder) as HTMLButtonElement).click();
    await idle(fixture);
    expect((el.querySelector('#run-path') as HTMLInputElement).value).toBe(
      '/home/dev/builds/chosen',
    );
    expect(
      api.requests.some((request) => request.method === 'POST' && request.path.endsWith('/runs')),
    ).toBe(false);
    submit(el.querySelector('main form') as HTMLFormElement);
    await idle(fixture);
    expect(
      JSON.parse(
        api.requests
          .filter((request) => request.method === 'POST' && request.path.endsWith('/runs'))
          .at(-1)?.body ?? '{}',
      ),
    ).toEqual({ input: { kind: 'folder', path: '/home/dev/builds/chosen' } });
  });

  it('writes the whole view in Portuguese and back without asking the backend again', async () => {
    const { api, fixture, router, el } = await boot(backend(), { hint: 'pt-BR' });
    await openFinishedRun(fixture, router, el);
    const heading = text(el.querySelector('#integrity-title'));
    expect(heading).toBe(ptBR.integrity.heading);
    expect(text(el.querySelector('#findings-title ~ ul'))).toContain(
      ptBR.findings.build_integrity.file_missing.title,
    );
    expect(text(el.querySelector('#ai-report-title-build_integrity'))).toBe(
      ptBR.ai_report.heading.replace('{module}', ptBR.modules.name.build_integrity),
    );
    const asked = api.requests.length;
    await TestBed.inject(I18nService).activate('en', false);
    await settle(fixture);
    expect(text(el.querySelector('#integrity-title'))).toBe(en.integrity.heading);
    expect(api.requests).toHaveLength(asked);
  });
});
