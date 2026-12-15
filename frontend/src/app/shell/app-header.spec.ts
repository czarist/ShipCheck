import { TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';
import { afterEach, describe, expect, it, vi } from 'vitest';
import en from '../../locales/en.json';
import ptBR from '../../locales/pt-BR.json';
import { createFakeDesktop, renderComponent, settle } from '../../testing/harness';
import { MockApi } from '../../testing/mock-api';
import { I18nService } from '../i18n/i18n.service';
import { AppHeader } from './app-header';

afterEach(() => {
  vi.restoreAllMocks();
  document.body.innerHTML = '';
});

const text = (el: Element | null): string => (el?.textContent ?? '').replace(/\s+/g, ' ').trim();
const health = (el: HTMLElement): string => text(el.querySelector('p[role="status"]'));
const healthCalls = (api: MockApi): number =>
  api.requests.filter((request) => request.path === '/health').length;
const routing = { providers: [provideRouter([{ path: '**', children: [] }])] };

describe('AppHeader', () => {
  it('has the brand, the main navigation with its two destinations, decorative icons and the language picker', async () => {
    const { el } = await renderComponent(AppHeader, routing);
    expect(text(el.querySelector('a[href="/projects"]'))).toBe('ShipCheck');
    const nav = el.querySelector('nav');
    expect(nav?.getAttribute('aria-label')).toBe(en.nav.main.aria_label);
    expect(Array.from(nav?.querySelectorAll('a') ?? []).map((a) => a.getAttribute('href'))).toEqual(
      ['/projects', '/settings'],
    );
    expect(Array.from(nav?.querySelectorAll('a') ?? []).map((a) => text(a))).toEqual([
      en.nav.projects,
      en.nav.settings,
    ]);
    expect(el.querySelector('app-language-picker select')).not.toBeNull();
    const icons = Array.from(el.querySelectorAll('i.fas'));
    expect(icons.length).toBeGreaterThan(3);
    expect(icons.every((icon) => icon.getAttribute('aria-hidden') === 'true')).toBe(true);
  });

  it('marks the current destination with aria-current and follows the navigation', async () => {
    const { fixture, el } = await renderComponent(AppHeader, routing);
    const router = TestBed.inject(Router);
    await router.navigateByUrl('/projects/abc');
    await settle(fixture);
    const links = Array.from(el.querySelectorAll('nav a'));
    expect(links.map((a) => a.getAttribute('aria-current'))).toEqual(['page', null]);
    await router.navigateByUrl('/settings');
    await settle(fixture);
    expect(links.map((a) => a.getAttribute('aria-current'))).toEqual([null, 'page']);
  });

  it('shows the language picker everywhere except on the settings page, which has its own', async () => {
    const { fixture, el } = await renderComponent(AppHeader, routing);
    const router = TestBed.inject(Router);
    await router.navigateByUrl('/settings?x=1');
    await settle(fixture);
    expect(el.querySelector('app-language-picker')).toBeNull();
    await router.navigateByUrl('/projects');
    await settle(fixture);
    expect(el.querySelector('app-language-picker select')).not.toBeNull();
  });

  it('shows the engine as ready after one health call', async () => {
    const api = new MockApi();
    const { fixture, el } = await renderComponent(AppHeader, { ...routing, api });
    await settle(fixture);
    expect(health(el)).toBe(en.app.health.up);
    expect(healthCalls(api)).toBe(1);
  });

  it('shows "not ready" when the health answer is 503 with status DOWN', async () => {
    const api = new MockApi();
    api.health = 'databaseDown';
    const { fixture, el } = await renderComponent(AppHeader, { ...routing, api });
    await settle(fixture);
    expect(health(el)).toBe(en.app.health.down);
  });

  it('shows "unknown" for a status of a later contract version, not an error', async () => {
    const { fixture, el } = await renderComponent(AppHeader, {
      ...routing,
      apiFetch: () =>
        Promise.resolve(
          new Response(JSON.stringify({ status: 'WARMING_UP' }), {
            status: 200,
            headers: { 'Content-Type': 'application/json' },
          }),
        ),
    });
    await settle(fixture);
    expect(health(el)).toBe(en.app.health.unknown);
  });

  it('shows the failure translated from its code, and re-translates it when the language changes', async () => {
    const api = new MockApi();
    api.forceNext('getHealth', '500', 'internal');
    const { fixture, el } = await renderComponent(AppHeader, { ...routing, api });
    await settle(fixture);
    expect(health(el)).toBe(en.errors.server.internal);

    await TestBed.inject(I18nService).activate('pt-BR', false);
    await settle(fixture);
    expect(health(el)).toBe(ptBR.errors.server.internal);
  });

  it('shows a failure of the client itself', async () => {
    const { fixture, el } = await renderComponent(AppHeader, {
      ...routing,
      apiFetch: () => Promise.reject(new TypeError('offline')),
    });
    await settle(fixture);
    expect(health(el)).toBe(en.client_errors.no_response);
  });

  it('in Electron waits for the ready status and checks again after every restart', async () => {
    const api = new MockApi();
    const desktop = createFakeDesktop();
    const { fixture, el } = await renderComponent(AppHeader, { ...routing, api, desktop });
    expect(health(el)).toBe(en.app.health.checking);
    expect(healthCalls(api)).toBe(0);

    desktop.emitStatus({ state: 'ready' });
    await settle(fixture);
    expect(health(el)).toBe(en.app.health.up);
    expect(healthCalls(api)).toBe(1);

    desktop.emitStatus({ state: 'restarting', attempt: 1 });
    await settle(fixture);
    expect(healthCalls(api)).toBe(1);
    desktop.emitStatus({ state: 'ready' });
    await settle(fixture);
    expect(healthCalls(api)).toBe(2);
  });

  it('regression: the engine ready text does not stay while the engine restarts or has failed', async () => {
    const api = new MockApi();
    const desktop = createFakeDesktop();
    const { fixture, el } = await renderComponent(AppHeader, { ...routing, api, desktop });
    desktop.emitStatus({ state: 'ready' });
    await settle(fixture);
    expect(health(el)).toBe(en.app.health.up);

    desktop.emitStatus({ state: 'restarting', attempt: 1 });
    await settle(fixture);
    expect(health(el)).toBe(en.app.health.checking);

    desktop.emitStatus({ state: 'ready' });
    await settle(fixture);
    expect(health(el)).toBe(en.app.health.up);

    desktop.emitStatus({ state: 'failed', code: 'backend.start_failed', params: {} });
    await settle(fixture);
    expect(health(el)).toBe(en.app.health.checking);
  });

  it('drops a health answer that arrives after the engine left ready', async () => {
    let answer: (response: Response) => void = () => undefined;
    const pending = new Promise<Response>((resolve) => (answer = resolve));
    const desktop = createFakeDesktop();
    const { fixture, el } = await renderComponent(AppHeader, {
      ...routing,
      desktop,
      apiFetch: () => pending,
    });
    desktop.emitStatus({ state: 'ready' });
    await settle(fixture);
    desktop.emitStatus({ state: 'restarting', attempt: 1 });
    await settle(fixture);

    answer(
      new Response(JSON.stringify({ status: 'UP' }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      }),
    );
    await settle(fixture);
    expect(health(el)).toBe(en.app.health.checking);
  });
});
