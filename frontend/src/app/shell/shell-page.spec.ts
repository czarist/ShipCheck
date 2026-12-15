import { TestBed } from '@angular/core/testing';
import { afterEach, describe, expect, it, vi } from 'vitest';
import en from '../../locales/en.json';
import ptBR from '../../locales/pt-BR.json';
import { createFakeDesktop, renderComponent, settle } from '../../testing/harness';
import { MockApi } from '../../testing/mock-api';
import { I18nService } from '../i18n/i18n.service';
import { ShellPage } from './shell-page';

afterEach(() => {
  vi.restoreAllMocks();
  document.body.innerHTML = '';
});

const text = (el: Element | null): string => (el?.textContent ?? '').replace(/\s+/g, ' ').trim();
const health = (el: HTMLElement): string =>
  text(el.querySelector('section[aria-labelledby="health-title"] [role="status"]'));
const healthCalls = (api: MockApi): number =>
  api.requests.filter((request) => request.path === '/health').length;

describe('ShellPage', () => {
  it('has the app name, a skip target, three animated sections, decorative icons and the language picker', async () => {
    const { el } = await renderComponent(ShellPage);
    expect(text(el.querySelector('header p'))).toBe('ShipCheck');
    expect(el.querySelector('main#main')?.getAttribute('tabindex')).toBe('-1');
    expect(el.querySelectorAll('[data-aos="fade-up"]')).toHaveLength(3);
    expect(text(el.querySelector('h1'))).toBe(en.app.shell.title);
    expect(el.querySelector('app-language-picker select')).not.toBeNull();
    const icons = Array.from(el.querySelectorAll('i.fas'));
    expect(icons.length).toBeGreaterThan(4);
    expect(icons.every((icon) => icon.getAttribute('aria-hidden') === 'true')).toBe(true);
    expect(el.querySelector('div[aria-hidden="true"]')?.children).toHaveLength(5); // the theme swatches
  });

  it('shows the engine as ready after one health call', async () => {
    const api = new MockApi();
    const { fixture, el } = await renderComponent(ShellPage, { api });
    await settle(fixture);
    expect(health(el)).toBe(en.app.health.up);
    expect(healthCalls(api)).toBe(1);
  });

  it('shows "not ready" when the health answer is 503 with status DOWN', async () => {
    const api = new MockApi();
    api.health = 'databaseDown';
    const { fixture, el } = await renderComponent(ShellPage, { api });
    await settle(fixture);
    expect(health(el)).toBe(en.app.health.down);
  });

  it('shows "unknown" for a status of a later contract version, not an error', async () => {
    const { fixture, el } = await renderComponent(ShellPage, {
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
    const { fixture, el } = await renderComponent(ShellPage, { api });
    await settle(fixture);
    expect(health(el)).toBe(en.errors.server.internal);

    await TestBed.inject(I18nService).activate('pt-BR', false);
    await settle(fixture);
    expect(health(el)).toBe(ptBR.errors.server.internal);
  });

  it('shows a failure of the client itself', async () => {
    const { fixture, el } = await renderComponent(ShellPage, {
      apiFetch: () => Promise.reject(new TypeError('offline')),
    });
    await settle(fixture);
    expect(health(el)).toBe(en.client_errors.no_response);
  });

  it('in Electron waits for the ready status and checks again after every restart', async () => {
    const api = new MockApi();
    const desktop = createFakeDesktop();
    const { fixture, el } = await renderComponent(ShellPage, { api, desktop });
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
    const { fixture, el } = await renderComponent(ShellPage, { api, desktop });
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
    const { fixture, el } = await renderComponent(ShellPage, {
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
