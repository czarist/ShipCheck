import { ApplicationInitStatus, ApplicationRef } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';
import AOS from 'aos';
import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  type HarnessOptions,
  configureHarness,
  createFakeDesktop,
  flush,
  startI18n,
} from '../testing/harness';
import { MockApi } from '../testing/mock-api';
import { App } from './app';
import { appConfig } from './app.config';
import { routes } from './app.routes';
import { I18nService } from './i18n/i18n.service';

afterEach(() => {
  vi.restoreAllMocks();
  document.body.innerHTML = '';
  document.documentElement.lang = '';
});

const text = (el: Element | null): string => (el?.textContent ?? '').replace(/\s+/g, ' ').trim();

async function renderApp(options: HarnessOptions = {}) {
  const harness = await startI18n({
    ...options,
    providers: [provideRouter(routes), ...(options.providers ?? [])],
  });
  const fixture = TestBed.createComponent(App);
  document.body.appendChild(fixture.nativeElement as HTMLElement);
  fixture.detectChanges();
  const router = TestBed.inject(Router);
  await router.navigateByUrl('/');
  await TestBed.inject(ApplicationRef).whenStable();
  await flush();
  fixture.detectChanges();
  await fixture.whenStable();
  return { fixture, el: fixture.nativeElement as HTMLElement, harness, router };
}

describe('App', () => {
  it('renders the skip link, the desktop status, the routed page and a polite live region', async () => {
    const { el } = await renderApp();
    expect(text(el.querySelector('a[href="#main"]'))).toBe('Skip to main content');
    expect(el.querySelector('app-backend-status')).not.toBeNull();
    expect(el.querySelector('app-header nav')).not.toBeNull();
    expect(text(el.querySelector('main#main h1'))).toBe('Projects');
    const live = el.querySelector('[aria-live="polite"]');
    expect(live?.getAttribute('role')).toBe('status');
  });

  it('moves focus to the main region with the skip link, without navigating', async () => {
    const { el, router } = await renderApp();
    const link = el.querySelector('a[href="#main"]') as HTMLAnchorElement;
    const event = new MouseEvent('click', { bubbles: true, cancelable: true });
    link.dispatchEvent(event);
    expect(event.defaultPrevented).toBe(true);
    expect(document.activeElement?.id).toBe('main');
    expect(router.url).toBe('/projects');
  });

  it('sends the root and unknown paths to the projects page', async () => {
    const { router, el } = await renderApp();
    expect(router.url).toBe('/projects');
    await router.navigateByUrl('/does/not/exist');
    expect(router.url).toBe('/projects');
    expect(text(el.querySelector('h1'))).toBe('Projects');
  });

  it('does not take the focus on the first page, and gives it to the main region after a navigation', async () => {
    const { fixture, router } = await renderApp();
    expect(document.activeElement?.id).not.toBe('main');
    await router.navigateByUrl('/settings');
    await TestBed.inject(ApplicationRef).whenStable();
    fixture.detectChanges();
    await flush(20);
    expect(document.activeElement?.id).toBe('main');
  });

  it('takes the language from the backend over the hint, with no PATCH', async () => {
    const api = new MockApi();
    api.settings.language = 'pt-BR';
    const { fixture, el, harness } = await renderApp({ hint: 'en', api });
    await flush(20);
    fixture.detectChanges();
    expect(TestBed.inject(I18nService).active()).toBe('pt-BR');
    expect(text(el.querySelector('h1'))).toBe('Projetos');
    expect(harness.api.requests.filter((request) => request.method === 'PATCH')).toHaveLength(0);
  });

  it('announces a language change in the live region', async () => {
    const { fixture, el } = await renderApp();
    const select = el.querySelector('select') as HTMLSelectElement;
    select.value = 'pt-BR';
    select.dispatchEvent(new Event('change'));
    await flush(20);
    fixture.detectChanges();
    await flush();
    fixture.detectChanges();
    expect(text(el.querySelector('[aria-live="polite"]'))).toBe(
      'Idioma alterado para Português (Brasil).',
    );
  });

  it('in Electron reads the settings only when the backend is ready, and again after a restart', async () => {
    const desktop = createFakeDesktop();
    const { fixture, harness } = await renderApp({ desktop });
    const gets = () =>
      harness.api.requests.filter((request) => request.path === '/settings').length;
    expect(gets()).toBe(0);
    desktop.emitStatus({ state: 'ready' });
    await flush(10);
    fixture.detectChanges();
    expect(gets()).toBe(1);
    desktop.emitStatus({ state: 'restarting', attempt: 1 });
    await flush(10);
    expect(gets()).toBe(1);
    desktop.emitStatus({ state: 'ready' });
    await flush(10);
    expect(gets()).toBe(2);
  });

  it('starts AOS after the first render and refreshes it after a navigation', async () => {
    const init = vi.spyOn(AOS, 'init').mockImplementation(() => []);
    const refresh = vi.spyOn(AOS, 'refreshHard').mockImplementation(() => undefined);
    const { router, fixture } = await renderApp();
    expect(init).toHaveBeenCalledTimes(1);
    await router.navigateByUrl('/elsewhere');
    await TestBed.inject(ApplicationRef).whenStable();
    fixture.detectChanges();
    await flush();
    expect(refresh).toHaveBeenCalled();
  });

  it('stops listening to the router when destroyed', async () => {
    const { fixture, router } = await renderApp();
    fixture.destroy();
    await router.navigateByUrl('/again');
  });
});

describe('appConfig', () => {
  it('waits for the locale files before the first render: the initializer runs I18nService.init', async () => {
    configureHarness({ hint: 'pt-BR' });
    TestBed.configureTestingModule({ providers: [...appConfig.providers] });
    await TestBed.inject(ApplicationInitStatus).donePromise;
    const i18n = TestBed.inject(I18nService);
    expect(i18n.locales().map((entry) => entry.tag)).toEqual([
      'en',
      'es',
      'ja',
      'ko',
      'pt-BR',
      'zh-CN',
      'zh-TW',
    ]);
    expect(i18n.active()).toBe('pt-BR');
  });
});
