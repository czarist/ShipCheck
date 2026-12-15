import { afterEach, describe, expect, it, vi } from 'vitest';
import en from '../../locales/en.json';
import ptBR from '../../locales/pt-BR.json';
import { createFakeDesktop, renderComponent, settle } from '../../testing/harness';
import { I18nService } from '../i18n/i18n.service';
import { TestBed } from '@angular/core/testing';
import { BackendStatusPanel } from './backend-status';

afterEach(() => {
  vi.restoreAllMocks();
  document.body.innerHTML = '';
});

const text = (el: HTMLElement): string => (el.textContent ?? '').replace(/\s+/g, ' ').trim();
const button = (el: HTMLElement): HTMLButtonElement | null => el.querySelector('button');

describe('BackendStatusPanel', () => {
  it('renders nothing outside Electron and while the backend is ready or stopping', async () => {
    const plain = await renderComponent(BackendStatusPanel);
    expect(text(plain.el)).toBe('');
    TestBed.resetTestingModule();

    const desktop = createFakeDesktop();
    const { fixture, el } = await renderComponent(BackendStatusPanel, { desktop });
    expect(text(el)).toBe('');
    desktop.emitStatus({ state: 'ready' });
    await settle(fixture);
    expect(text(el)).toBe('');
    desktop.emitStatus({ state: 'stopping' });
    await settle(fixture);
    expect(text(el)).toBe('');
  });

  it('shows "starting" and "restarting" as status messages with a decorative icon', async () => {
    const desktop = createFakeDesktop();
    const { fixture, el } = await renderComponent(BackendStatusPanel, { desktop });
    desktop.emitStatus({ state: 'starting' });
    await settle(fixture);
    expect(text(el)).toBe(en.startup.starting);
    expect(el.querySelector('[role="status"]')).not.toBeNull();
    expect(el.querySelector('i')?.getAttribute('aria-hidden')).toBe('true');

    desktop.emitStatus({ state: 'restarting', attempt: 2 });
    await settle(fixture);
    expect(text(el)).toBe('The local engine stopped and is restarting (attempt 2).');
  });

  it('shows a failure with the title and description of its code, the hint and a retry button', async () => {
    const desktop = createFakeDesktop();
    const { fixture, el } = await renderComponent(BackendStatusPanel, { desktop });
    desktop.emitStatus({ state: 'failed', code: 'backend.crashed', params: { restarts: 3 } });
    await settle(fixture);
    expect(el.querySelector('[role="alert"]')).not.toBeNull();
    expect(el.querySelector('h2')?.textContent?.trim()).toBe(en.backend.crashed.title);
    expect(text(el)).toContain('stopped repeatedly (3 restarts)');
    expect(text(el)).toContain(en.startup.hint);
    expect(button(el)?.textContent?.trim()).toBe(en.startup.retry);

    button(el)?.click();
    expect(desktop.restartBackend).toHaveBeenCalledTimes(1);
  });

  it.each(['backend.not_found', 'backend.config_invalid', 'backend.contract_mismatch'])(
    'offers no retry for %s',
    async (code) => {
      const desktop = createFakeDesktop();
      const { fixture, el } = await renderComponent(BackendStatusPanel, { desktop });
      desktop.emitStatus({ state: 'failed', code, params: { status: 500 } });
      await settle(fixture);
      expect(el.querySelector('h2')).not.toBeNull();
      expect(button(el)).toBeNull();
    },
  );

  it.each([
    'backend.database_failed',
    'backend.port_unavailable',
    'backend.start_failed',
    'backend.exited_early',
    'backend.start_timeout',
  ])('offers a retry for %s', async (code) => {
    const desktop = createFakeDesktop();
    const { fixture, el } = await renderComponent(BackendStatusPanel, { desktop });
    desktop.emitStatus({
      state: 'failed',
      code,
      params: { exitCode: 1, attempts: 2, seconds: 30 },
    });
    await settle(fixture);
    expect(button(el)).not.toBeNull();
  });

  it('shows the fallback text with the raw code for a backend code it does not know', async () => {
    vi.spyOn(console, 'warn').mockImplementation(() => undefined);
    const desktop = createFakeDesktop();
    const { fixture, el } = await renderComponent(BackendStatusPanel, { desktop });
    desktop.emitStatus({ state: 'failed', code: 'backend.new_thing', params: {} });
    await settle(fixture);
    expect(el.querySelector('h2')?.textContent?.trim()).toBe(en.fallback.backend.title);
    expect(text(el)).toContain('code: backend.new_thing');
  });

  it('logs a refused restart instead of failing', async () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => undefined);
    const desktop = createFakeDesktop();
    desktop.restartBackend.mockRejectedValue(new Error('not allowed'));
    const { fixture, el } = await renderComponent(BackendStatusPanel, { desktop });
    desktop.emitStatus({ state: 'failed', code: 'backend.start_failed', params: {} });
    await settle(fixture);
    button(el)?.click();
    await settle(fixture);
    expect(warn).toHaveBeenCalledWith('desktop: restart was refused', expect.any(Error));
  });

  it('refuses a preload API with an unknown version and says so, without a retry', async () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => undefined);
    const desktop = createFakeDesktop({ apiVersion: 2 });
    const { fixture, el } = await renderComponent(BackendStatusPanel, { desktop });
    expect(el.querySelector('[role="alert"]')).not.toBeNull();
    expect(el.querySelector('h2')?.textContent?.trim()).toBe(
      en.client_errors.desktop_incompatible.title,
    );
    expect(text(el)).toContain(en.client_errors.desktop_incompatible.description);
    expect(text(el)).not.toContain('desktop.unsupported');
    expect(button(el)).toBeNull();
    expect(warn).not.toHaveBeenCalledWith(expect.stringContaining('unknown backend code'));

    await TestBed.inject(I18nService).activate('pt-BR', false);
    await settle(fixture);
    expect(el.querySelector('h2')?.textContent?.trim()).toBe(
      ptBR.client_errors.desktop_incompatible.title,
    );
    expect(text(el)).toContain(ptBR.client_errors.desktop_incompatible.description);
  });

  it('switches language in place: the same status in Portuguese', async () => {
    const desktop = createFakeDesktop();
    const { fixture, el } = await renderComponent(BackendStatusPanel, { desktop });
    desktop.emitStatus({ state: 'starting' });
    await settle(fixture);
    expect(text(el)).toBe(en.startup.starting);
    await TestBed.inject(I18nService).activate('pt-BR', false);
    await settle(fixture);
    expect(text(el)).toBe(ptBR.startup.starting);
  });
});
