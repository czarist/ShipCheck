// F2 acceptance (docs/testing.md layer 6, "Acceptance traceability"): the base UI of projects, runs, findings and
// settings in the whole app (router, shell, mocked API), in English and Portuguese. What needs a real browser
// (strict CSP, axe, keyboard, overflow at 960x600, reduced motion) is in tests/browser/f2.acceptance.pw.ts.
import { ApplicationRef, type Provider } from '@angular/core';
import { type ComponentFixture, TestBed } from '@angular/core/testing';
import { Router, provideRouter, withComponentInputBinding } from '@angular/router';
import { afterEach, describe, expect, it, vi } from 'vitest';
import en from '../locales/en.json';
import ptBR from '../locales/pt-BR.json';
import { settle, startI18n } from '../testing/harness';
import { MockApi } from '../testing/mock-api';
import {
  all,
  check,
  idle,
  pick,
  submit,
  text,
  type as typeInto,
  until,
  withText,
} from '../testing/page-helpers';
import { App } from './app';
import { routes } from './app.routes';
import { ERROR_CODES, FINDING_CODES, VIOLATION_CODES } from './api/generated/api-meta';
import { POLL_INTERVAL_MS } from './core/tokens';
import { CodeMessages } from './i18n/code-messages';
import { I18nService } from './i18n/i18n.service';

afterEach(() => {
  vi.restoreAllMocks();
  document.body.innerHTML = '';
});

const SECRET = 'sk-acceptance-0123456789abcdef';

/** Boots the whole app on `/` the way the shell does, with the polling every 5 ms. */
async function boot(options: { api?: MockApi; hint?: string; providers?: Provider[] } = {}) {
  const api = options.api ?? new MockApi({ empty: true });
  const harness = await startI18n({
    api,
    ...(options.hint === undefined ? {} : { hint: options.hint }),
    providers: [
      provideRouter(routes, withComponentInputBinding()),
      { provide: POLL_INTERVAL_MS, useValue: 5 },
      ...(options.providers ?? []),
    ],
  });
  const fixture = TestBed.createComponent(App);
  document.body.appendChild(fixture.nativeElement as HTMLElement);
  fixture.detectChanges();
  const router = TestBed.inject(Router);
  await router.navigateByUrl('/');
  await TestBed.inject(ApplicationRef).whenStable();
  await idle(fixture);
  return { api, fixture, router, harness, el: fixture.nativeElement as HTMLElement };
}

async function go(fixture: ComponentFixture<App>, router: Router, url: string) {
  await router.navigateByUrl(url);
  await TestBed.inject(ApplicationRef).whenStable();
  await idle(fixture);
}

const heading = (el: HTMLElement): string => text(el.querySelector('main h1'));
const field = (el: HTMLElement, id: string) => el.querySelector(`#${id}`) as HTMLInputElement;

describe('f2.acceptance: projects, runs, findings and settings in the app', () => {
  it('creates a project, starts a run on a pasted path, watches it finish and reads its findings', async () => {
    const api = new MockApi({ empty: true });
    api.runPlan = () => ({
      artifacts: 30,
      outcome: 'completed',
      findings: [
        {
          moduleId: 'core',
          code: 'core.entry_skipped',
          severity: 'high',
          params: { skipReason: 'invalid_name' },
          location: { path: '../escape.txt', line: null },
          evidence: { excerpt: null },
        },
        {
          moduleId: 'core',
          code: 'core.files_limit_exceeded',
          severity: 'high',
          params: { maxFiles: 200000 },
          location: { path: null, line: null },
          evidence: { excerpt: null },
        },
        {
          moduleId: 'core',
          code: 'core.entry_skipped',
          severity: 'low',
          params: { skipReason: 'duplicate_name' },
          location: { path: 'Docs/readme.txt', line: null },
          evidence: { excerpt: null },
        },
      ],
    });
    const { el, fixture, router } = await boot({ api });

    // The app opens on the projects, with the way forward when there are none.
    expect(router.url).toBe('/projects');
    expect(heading(el)).toBe(en.projects.title);
    expect(text(el.querySelector('main h3'))).toBe(en.projects.empty.title);

    // Create a project: it opens its page.
    typeInto(field(el, 'project-name'), 'Aurora');
    await settle(fixture);
    submit(el.querySelector('main form') as HTMLFormElement);
    await idle(fixture);
    expect(heading(el)).toBe('Aurora');
    expect(router.url).toMatch(/^\/projects\/[0-9a-f-]+$/);

    // Start a run with a path copied "as a path" (with quotes); the run is shown and moves to its end.
    typeInto(field(el, 'run-path'), '"/home/dev/builds/aurora 1.0"');
    await settle(fixture);
    submit(el.querySelector('main form') as HTMLFormElement);
    await idle(fixture);
    await until(fixture, () =>
      text(el.querySelector('main ul li app-run-status-badge')).includes(en.runs.status.completed),
    );
    expect(text(el.querySelector('main ul li'))).toContain('/home/dev/builds/aurora 1.0');
    expect(text(el.querySelector('main ul li'))).toContain('3 findings');

    // Open the result: summary, modules, findings written from their codes, and the incomplete-input hint.
    (el.querySelector('main ul li a') as HTMLAnchorElement).click();
    await TestBed.inject(ApplicationRef).whenStable();
    await idle(fixture);
    expect(router.url).toMatch(/^\/runs\/[0-9a-f-]+$/);
    expect(heading(el)).toBe(en.runs.page.title);
    expect(text(el.querySelector('[role="note"]'))).toContain(en.runs.incomplete.title);
    const rows = all(el, '#findings-title ~ ul > li');
    expect(rows).toHaveLength(3);
    expect(text(rows[0])).toContain(en.results.severity.high);
    expect(text(el.querySelector('#findings-title ~ ul'))).toContain(
      en.findings.core.files_limit_exceeded.title,
    );
    expect(text(el.querySelector('#findings-title ~ ul'))).toContain('200,000');

    // Filter by severity, then clear the filter.
    const boxes = all<HTMLInputElement>(el, 'fieldset input[type="checkbox"]');
    check(boxes[3], true); // low
    await idle(fixture);
    expect(all(el, '#findings-title ~ ul > li')).toHaveLength(1);
    expect(text(el.querySelector('#findings-title ~ ul'))).toContain('Docs/readme.txt');
    (withText(el, 'button', en.results.filters.clear) as HTMLButtonElement).click();
    await idle(fixture);
    expect(all(el, '#findings-title ~ ul > li')).toHaveLength(3);

    // Back on the project, the run is removed after a confirmation.
    (el.querySelector('main a') as HTMLAnchorElement).click();
    await TestBed.inject(ApplicationRef).whenStable();
    await idle(fixture);
    expect(heading(el)).toBe('Aurora');
    (withText(el, 'main ul li button', en.common.delete) as HTMLButtonElement).click();
    await settle(fixture);
    expect(text(el.querySelector('app-confirm-dialog'))).toContain(en.runs.delete.title);
    (
      withText(
        el.querySelector('app-confirm-dialog') as HTMLElement,
        'button',
        en.common.delete,
      ) as HTMLButtonElement
    ).click();
    await idle(fixture);
    expect(text(el.querySelector('main h3'))).toBe(en.runs.empty.title);
  });

  it('shows the 422 of a path that does not exist, in both languages, and starts nothing', async () => {
    const api = new MockApi({ empty: true });
    api.fileSystem = { '/home/dev/ok': 'folder' };
    const project = api.addProject('Aurora');
    const { el, fixture, router } = await boot({ api });
    await go(fixture, router, `/projects/${project.id}`);
    typeInto(field(el, 'run-path'), '/nowhere');
    await settle(fixture);
    submit(el.querySelector('main form') as HTMLFormElement);
    await idle(fixture);
    expect(text(el.querySelector('main form [role="alert"]'))).toContain(en.errors.input.not_found);
    await TestBed.inject(I18nService).activate('pt-BR', false);
    await settle(fixture);
    expect(text(el.querySelector('main form [role="alert"]'))).toContain(
      ptBR.errors.input.not_found,
    );
    expect(api.requests.filter((request) => request.method === 'POST')).toHaveLength(1);
    expect(text(el.querySelector('main h3'))).toBe(ptBR.runs.empty.title);
  });

  it('keeps the whole flow in Portuguese: shell, lists, results and settings', async () => {
    const api = new MockApi();
    api.settings.language = 'pt-BR';
    const { el, fixture, router } = await boot({ api, hint: 'pt-BR' });
    expect(heading(el)).toBe(ptBR.projects.title);
    expect(text(el.querySelector('header nav'))).toContain(ptBR.nav.projects);
    expect(text(el.querySelector('header nav'))).toContain(ptBR.nav.settings);
    expect(text(el.querySelector('main ul li'))).toContain('Starfall');

    await go(fixture, router, '/runs/0198f3c9-4d02-7a10-8e55-2c9b7d6a1f30');
    expect(heading(el)).toBe(ptBR.runs.page.title);
    expect(text(el.querySelector('#findings-title ~ ul'))).toContain(
      ptBR.findings.core.entry_skipped.title,
    );
    expect(text(el.querySelector('#findings-title ~ ul'))).toContain(
      ptBR.values.skip_reason.invalid_name,
    );

    await go(fixture, router, '/settings');
    expect(heading(el)).toBe(ptBR.settings.title);
    expect(text(el.querySelector('#settings-modules-title ~ ul'))).toContain(
      ptBR.modules.state.ready,
    );
  });

  it('configures the AI: the key is write-only, never shown, never kept by the page', async () => {
    const api = new MockApi();
    const { el, fixture, router, harness } = await boot({ api });
    await go(fixture, router, '/settings');
    expect(heading(el)).toBe(en.settings.title);

    // Turning it on with nothing set is refused with the missing parts, next to the switch.
    check(field(el, 'ai-enabled'), true);
    await settle(fixture);
    submit(el.querySelector('main form') as HTMLFormElement);
    await idle(fixture);
    expect(text(el.querySelector('#ai-enabled-error'))).toContain('AI cannot be turned on without');

    typeInto(field(el, 'ai-base-url'), 'https://api.example.com/v1');
    typeInto(field(el, 'ai-model'), 'glm-4.6');
    typeInto(field(el, 'ai-api-key'), SECRET);
    await settle(fixture);
    submit(el.querySelector('main form') as HTMLFormElement);
    await idle(fixture);
    expect(text(el.querySelector('main'))).toContain(en.settings.saved);
    expect(field(el, 'ai-api-key').value).toBe('');
    expect(text(el.querySelector('#ai-api-key-hint'))).toBe(en.settings.ai.api_key_saved);
    expect(api.settings.ai).toMatchObject({ enabled: true, apiKeyConfigured: true });

    // Nothing of the key is left in the page or in what the page stores.
    expect(document.documentElement.outerHTML).not.toContain(SECRET);
    expect(JSON.stringify([...(harness.storage?.data.entries() ?? [])])).not.toContain(SECRET);

    // A new address says before the save that it removes the key.
    typeInto(field(el, 'ai-base-url'), 'https://other.example.com/v1');
    await settle(fixture);
    expect(text(el.querySelector('#ai-base-url ~ p[role="status"]'))).toBe(
      en.settings.ai.base_url_clears_key,
    );
  });

  it('switches the language of the whole app at once from the settings, without a reload', async () => {
    const { el, fixture, router } = await boot();
    await go(fixture, router, '/settings');
    pick(el.querySelector('main #app-language') as HTMLSelectElement, 'pt-BR');
    await idle(fixture);
    expect(heading(el)).toBe(ptBR.settings.title);
    expect(text(el.querySelector('header nav'))).toContain(ptBR.nav.projects);
    expect(document.documentElement.lang).toBe('pt-BR');
  });

  it('shows the text of the analyzed input (paths, excerpts, names) as plain text only', async () => {
    const api = new MockApi({ empty: true });
    const project = api.addProject('<img src=x onerror=alert(1)>');
    const run = api.addRun(project.id, {
      input: { kind: 'folder', path: '/tmp/<script>alert(1)</script>' },
      findings: [
        {
          moduleId: 'core',
          code: 'core.entry_skipped',
          severity: 'medium',
          params: { skipReason: 'invalid_name' },
          location: { path: '<b>bold</b>.txt', line: 3 },
          evidence: { excerpt: '<iframe src="javascript:alert(1)"></iframe>' },
        },
      ],
      artifacts: [
        { id: '0198f3c9-5a01-7001-8c10-6d2e4f9a1b01', path: '<svg onload=alert(1)>', sizeBytes: 1 },
      ],
    });
    const { el, fixture, router } = await boot({ api });
    expect(el.querySelector('main img')).toBeNull();
    await go(fixture, router, `/projects/${project.id}`);
    await go(fixture, router, `/runs/${run.id}`);
    (el.querySelector('#artifacts-title button') as HTMLButtonElement).click();
    await idle(fixture);
    expect(el.querySelector('main script, main iframe, main img, main b, main svg')).toBeNull();
    expect(text(el.querySelector('main'))).toContain('<iframe src="javascript:alert(1)"></iframe>');
    expect(text(el.querySelector('main'))).toContain('<svg onload=alert(1)>');
  });
});

describe('f2.acceptance: every code of the contract has a text', () => {
  const lookup = (catalogue: unknown, key: string): unknown =>
    key
      .split('.')
      .reduce<unknown>(
        (node, part) => (node as Record<string, unknown> | undefined)?.[part],
        catalogue,
      );

  it.each([
    ['en', en],
    ['pt-BR', ptBR],
  ])(
    'has an error, violation and finding text in %s for each code (no fallback)',
    (_tag, catalogue) => {
      // The 400 `validation.failed` has its own error text; the codes of violations and findings are not errors.
      const missing = [
        ...ERROR_CODES.filter(
          (code) => typeof lookup(catalogue, `errors.${code}`) !== 'string',
        ).map((code) => `errors.${code}`),
        ...VIOLATION_CODES.filter(
          (code) => typeof lookup(catalogue, `violations.${code}`) !== 'string',
        ).map((code) => `violations.${code}`),
        ...FINDING_CODES.flatMap((code) =>
          ['title', 'description']
            .filter((part) => typeof lookup(catalogue, `findings.${code}.${part}`) !== 'string')
            .map((part) => `findings.${code}.${part}`),
        ),
      ];
      expect(missing).toEqual([]);
      expect(ERROR_CODES.length).toBeGreaterThan(10);
      expect(VIOLATION_CODES.length).toBeGreaterThan(10);
      expect(FINDING_CODES).toHaveLength(41);
    },
  );

  it('shows a code that this version does not know with the generic text, without throwing', async () => {
    vi.spyOn(console, 'warn').mockImplementation(() => undefined);
    await startI18n();
    const codes = TestBed.inject(CodeMessages);
    expect(codes.errorText('future.error')).toBe(
      en.fallback.error.replace('{code}', 'future.error'),
    );
    expect(codes.violationText('future.violation')).toBe(
      en.fallback.violation.replace('{code}', 'future.violation'),
    );
    expect(codes.findingText('future.finding', { anything: 1 }).title).toBe(
      en.fallback.finding.title,
    );
    expect(codes.findingText('future.finding').description).toContain('future.finding');
  });
});
