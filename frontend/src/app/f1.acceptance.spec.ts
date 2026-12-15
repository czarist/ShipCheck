// F1 acceptance (docs/testing.md layer 6) for the parts that need the Angular app and a faked preload API
// (docs/i18n.md "F1 acceptance for the desktop", items 3 and 4). Items 1 and 2 are in
// tools/acceptance/f1.acceptance.test.ts and scripts/check-build.ts; the build under the strict CSP is in
// tests/browser/f1.acceptance.pw.ts.
import { ApplicationRef } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { createFakeDesktop, flush, renderComponent, settle, startI18n } from '../testing/harness';
import { MockApi } from '../testing/mock-api';
import { App } from './app';
import { routes } from './app.routes';
import { BackendStatusPanel } from './desktop/backend-status';
import { I18nService } from './i18n/i18n.service';

afterEach(() => {
  vi.restoreAllMocks();
  document.body.innerHTML = '';
});

const text = (el: Element | null): string => (el?.textContent ?? '').replace(/\s+/g, ' ').trim();

describe('f1.acceptance: setLanguage', () => {
  it('is called with the resolved tag at the first render, with a language from GET /settings, on a pick, on a revert, and for a menu request', async () => {
    const api = new MockApi();
    api.settings.language = 'pt-BR';
    const desktop = createFakeDesktop();
    await startI18n({ api, desktop, hint: 'EN-gb', providers: [provideRouter(routes)] });
    // 1. First render: the hint "EN-gb" resolves to the shipped tag "en".
    expect(desktop.setLanguage.mock.calls).toEqual([['en']]);

    const fixture = TestBed.createComponent(App);
    document.body.appendChild(fixture.nativeElement as HTMLElement);
    fixture.detectChanges();
    await TestBed.inject(Router).navigateByUrl('/');
    await TestBed.inject(ApplicationRef).whenStable();

    // 2. The backend becomes ready: "pt-BR" from GET /settings is applied (and nothing is sent back).
    desktop.emitStatus({ state: 'ready' });
    await settle(fixture);
    await flush(20);
    expect(desktop.setLanguage.mock.calls).toEqual([['en'], ['pt-BR']]);
    expect(api.requests.some((request) => request.method === 'PATCH')).toBe(false);

    // 3. A user pick: applied at once, then PATCH /settings.
    const select = fixture.nativeElement.querySelector('select') as HTMLSelectElement;
    select.value = 'en';
    select.dispatchEvent(new Event('change'));
    await flush(20);
    expect(desktop.setLanguage.mock.calls.at(-1)).toEqual(['en']);
    expect(api.settings.language).toBe('en');

    // 4. A failed PATCH: the pick is applied, then reverted to the language the backend holds.
    const before = desktop.setLanguage.mock.calls.length;
    api.forceNext('updateSettings', '500', 'internal');
    select.value = 'pt-BR';
    select.dispatchEvent(new Event('change'));
    await flush(20);
    expect(desktop.setLanguage.mock.calls.slice(before)).toEqual([['pt-BR'], ['en']]);
    expect(TestBed.inject(I18nService).active()).toBe('en');

    // 5. A request from the Electron menu runs the same flow, including PATCH /settings.
    desktop.requestLanguage('pt-BR');
    await flush(20);
    expect(desktop.setLanguage.mock.calls.at(-1)).toEqual(['pt-BR']);
    expect(api.settings.language).toBe('pt-BR');
    const patches = api.requests.filter((request) => request.method === 'PATCH');
    expect(patches.map((request) => JSON.parse(request.body))).toEqual([
      { language: 'en' },
      { language: 'pt-BR' },
      { language: 'pt-BR' },
    ]);
  });
});

describe('f1.acceptance: backend status', () => {
  // Title and description per code, with params, from "Keys supplied to the desktop".
  const CASES: readonly {
    code: string;
    params: Record<string, number>;
    en: [string, string];
    pt: [string, string];
  }[] = [
    {
      code: 'backend.not_found',
      params: {},
      en: ['Local engine not found', 'The local engine is missing. Reinstall ShipCheck.'],
      pt: [
        'Mecanismo local não encontrado',
        'O mecanismo local não foi encontrado. Reinstale o ShipCheck.',
      ],
    },
    {
      code: 'backend.config_invalid',
      params: {},
      en: ['Invalid engine configuration', 'The local engine rejected its configuration.'],
      pt: ['Configuração do mecanismo inválida', 'O mecanismo local rejeitou a configuração.'],
    },
    {
      code: 'backend.start_failed',
      params: {},
      en: ['Engine could not start', 'The local engine could not be launched.'],
      pt: ['Não foi possível iniciar o mecanismo', 'Não foi possível iniciar o mecanismo local.'],
    },
    {
      code: 'backend.port_unavailable',
      params: {},
      en: ['No free port', 'No free local port was available.'],
      pt: ['Nenhuma porta livre', 'Nenhuma porta local livre estava disponível.'],
    },
    {
      code: 'backend.database_failed',
      params: {},
      en: ['Database could not start', 'The local database could not start.'],
      pt: ['O banco de dados não iniciou', 'O banco de dados local não pôde ser iniciado.'],
    },
    {
      code: 'backend.exited_early',
      params: { exitCode: 7, attempts: 2 },
      en: [
        'Engine stopped while starting',
        'The local engine stopped while starting (exit code 7, 2 attempts).',
      ],
      pt: [
        'O mecanismo parou ao iniciar',
        'O mecanismo local parou ao iniciar (código de saída 7, 2 tentativas).',
      ],
    },
    {
      code: 'backend.start_timeout',
      params: { seconds: 30 },
      en: ['Engine took too long to start', 'The local engine was not ready after 30 seconds.'],
      pt: [
        'O mecanismo demorou para iniciar',
        'O mecanismo local não ficou pronto após 30 segundos.',
      ],
    },
    {
      code: 'backend.contract_mismatch',
      params: { status: 502 },
      en: ['Unexpected engine answer', 'The local engine answered unexpectedly (HTTP 502).'],
      pt: [
        'Resposta inesperada do mecanismo',
        'O mecanismo local respondeu de forma inesperada (HTTP 502).',
      ],
    },
    {
      code: 'backend.crashed',
      params: { exitCode: 1, restarts: 1 },
      en: ['Engine stopped repeatedly', 'The local engine stopped repeatedly (1 restart).'],
      pt: [
        'O mecanismo parou repetidamente',
        'O mecanismo local parou repetidamente (1 reinício).',
      ],
    },
  ];

  it.each(['en', 'pt-BR'] as const)(
    'renders each of the nine codes with its params in %s',
    async (tag) => {
      expect(CASES).toHaveLength(9);
      for (const entry of CASES) {
        TestBed.resetTestingModule();
        const desktop = createFakeDesktop();
        const { fixture, el } = await renderComponent(BackendStatusPanel, { desktop, hint: tag });
        desktop.emitStatus({ state: 'failed', code: entry.code, params: entry.params });
        await settle(fixture);
        const [title, description] = tag === 'en' ? entry.en : entry.pt;
        expect(text(el.querySelector('h2')), entry.code).toBe(title);
        expect(text(el), entry.code).toContain(description);
      }
    },
  );

  it('uses the plural categories of the locale: "many" in pt-BR for a large count', async () => {
    const desktop = createFakeDesktop();
    const { fixture, el } = await renderComponent(BackendStatusPanel, { desktop, hint: 'pt-BR' });
    desktop.emitStatus({
      state: 'failed',
      code: 'backend.start_timeout',
      params: { seconds: 1_000_000 },
    });
    await settle(fixture);
    expect(text(el)).toContain('O mecanismo local não ficou pronto após 1.000.000 de segundos.');
  });

  it.each([
    ['en', 'Engine failure', 'The local engine failed (code: backend.something_new).'],
    ['pt-BR', 'Falha no mecanismo', 'O mecanismo local falhou (código: backend.something_new).'],
  ] as const)(
    'renders an unknown backend code with fallback.backend.* and the raw code in %s',
    async (tag, title, description) => {
      vi.spyOn(console, 'warn').mockImplementation(() => undefined);
      const desktop = createFakeDesktop();
      const { fixture, el } = await renderComponent(BackendStatusPanel, { desktop, hint: tag });
      desktop.emitStatus({ state: 'failed', code: 'backend.something_new', params: {} });
      await settle(fixture);
      expect(text(el.querySelector('h2'))).toBe(title);
      expect(text(el)).toContain(description);
    },
  );
});
