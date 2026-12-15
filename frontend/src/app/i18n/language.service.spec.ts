import { TestBed } from '@angular/core/testing';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { type HarnessOptions, createFakeDesktop, flush, startI18n } from '../../testing/harness';
import { Announcer } from '../core/announcer';
import { I18nService } from './i18n.service';
import { LanguageService } from './language.service';

afterEach(() => {
  vi.restoreAllMocks();
  document.documentElement.lang = '';
});

async function setup(options: HarnessOptions = {}) {
  const harness = await startI18n(options);
  const language = TestBed.inject(LanguageService);
  options.desktop?.emitStatus({ state: 'ready' });
  return { ...harness, i18n: TestBed.inject(I18nService), language };
}

const patches = (h: Awaited<ReturnType<typeof setup>>) =>
  h.api.requests.filter((request) => request.method === 'PATCH');

describe('LanguageService.pick', () => {
  it('applies the language, announces it, tells the desktop and sends PATCH /settings as a merge patch', async () => {
    const desktop = createFakeDesktop();
    const h = await setup({ desktop });
    desktop.emitStatus({ state: 'ready' });

    await h.language.pick('pt-BR');

    expect(h.i18n.active()).toBe('pt-BR');
    expect(h.api.settings.language).toBe('pt-BR');
    expect(desktop.setLanguage.mock.calls).toEqual([['en'], ['pt-BR']]);
    const [patch] = patches(h);
    expect(patch?.path).toBe('/settings');
    expect(patch?.headers['content-type']).toBe('application/merge-patch+json');
    expect(JSON.parse(patch?.body ?? '')).toEqual({ language: 'pt-BR' });
    await flush();
    expect(TestBed.inject(Announcer).message()).toContain('Português (Brasil)');
    expect(h.language.failure()).toBeNull();
  });

  it('does nothing when the language is the active and confirmed one, also when the tag resolves to it', async () => {
    const h = await setup();
    await h.language.pick('en');
    await h.language.pick('fr');
    await h.language.pick('en-GB');
    expect(patches(h)).toHaveLength(0);
  });

  it('resolves the requested tag against the shipped ones', async () => {
    const h = await setup();
    await h.language.pick('pt-br');
    expect(h.i18n.active()).toBe('pt-BR');
    expect(JSON.parse(patches(h)[0]?.body ?? '')).toEqual({ language: 'pt-BR' });
  });

  it('reverts to the language the backend holds when the PATCH fails, and reports the failure translated', async () => {
    const desktop = createFakeDesktop();
    const h = await setup({ desktop });
    h.api.forceNext('updateSettings', '500', 'internal');

    await h.language.pick('pt-BR');

    expect(h.i18n.active()).toBe('en');
    expect(document.documentElement.lang).toBe('en');
    expect(desktop.setLanguage.mock.calls).toEqual([['en'], ['pt-BR'], ['en']]);
    const failure = h.language.failure();
    expect(failure).toMatchObject({
      kind: 'api',
      failure: { source: 'api', status: 500, code: 'server.internal' },
    });
    expect(h.api.settings.language).toBe('en');
  });

  it('reports a failure to reach the backend', async () => {
    const h = await setup({ timeoutMs: 50 });
    const original = h.fetch.getMockImplementation() as typeof fetch;
    h.fetch.mockImplementation(async (input, init) => {
      if (String(input instanceof Request ? input.url : input).includes('/api/v1')) {
        throw new TypeError('offline');
      }
      return original(input, init);
    });
    await h.language.pick('pt-BR');
    expect(h.language.failure()).toEqual({
      kind: 'api',
      failure: { source: 'client', code: 'no_response' },
    });
    expect(h.i18n.active()).toBe('en');
  });

  it('clears an earlier failure at the next pick', async () => {
    const h = await setup();
    h.api.forceNext('updateSettings', '500', 'internal');
    await h.language.pick('pt-BR');
    expect(h.language.failure()).not.toBeNull();
    await h.language.pick('pt-BR');
    expect(h.language.failure()).toBeNull();
    expect(h.i18n.active()).toBe('pt-BR');
  });

  /** Holds every PATCH until `release()` is called, so that picks overlap. */
  function holdPatches(h: Awaited<ReturnType<typeof setup>>): () => void {
    let release!: () => void;
    const gate = new Promise<void>((resolve) => (release = resolve));
    const original = h.fetch.getMockImplementation() as typeof fetch;
    h.fetch.mockImplementation(async (input, init) => {
      const method = input instanceof Request ? input.method : init?.method;
      if (method === 'PATCH') await gate;
      return original(input, init);
    });
    return release;
  }

  it('keeps the last pick when a second pick comes in before the first is answered', async () => {
    const h = await setup();
    const release = holdPatches(h);
    const first = h.language.pick('pt-BR');
    await flush();
    expect(h.i18n.active()).toBe('pt-BR');
    const second = h.language.pick('en');
    await flush();
    expect(h.i18n.active()).toBe('en');
    release();
    await Promise.all([first, second]);
    expect(h.i18n.active()).toBe('en');
    expect(h.api.settings.language).toBe('en');
    expect(patches(h).map((request) => JSON.parse(request.body))).toEqual([
      { language: 'pt-BR' },
      { language: 'en' },
    ]);
  });

  it('ignores the failure of an earlier pick when a later one succeeds', async () => {
    const h = await setup();
    const release = holdPatches(h);
    h.api.forceNext('updateSettings', '500', 'internal');
    const first = h.language.pick('pt-BR');
    await flush();
    const second = h.language.pick('en');
    await flush();
    release();
    await Promise.all([first, second]);
    expect(h.i18n.active()).toBe('en');
    expect(h.language.failure()).toBeNull();
  });

  it('drops a pick that a later pick supersedes while its locale is loading', async () => {
    const h = await setup();
    await Promise.all([h.language.pick('pt-BR'), h.language.pick('en')]);
    expect(h.i18n.active()).toBe('en');
    expect(patches(h).map((request) => JSON.parse(request.body))).toEqual([{ language: 'en' }]);
  });

  it('stays on the previous language and reports it when the locale cannot be loaded, without a PATCH', async () => {
    const h = await setup({ failLocales: ['pt-BR'] });
    await h.language.pick('pt-BR');
    expect(h.i18n.active()).toBe('en');
    expect(h.language.failure()).toEqual({ kind: 'locale', tag: 'pt-BR' });
    expect(patches(h)).toHaveLength(0);
  });

  it('applies the language the backend answers when it differs from the one requested', async () => {
    const h = await setup({ hint: 'pt-BR' });
    h.api.forceNext('updateSettings', '200', 'languageOnly'); // the contract example answers "pt-BR"
    await h.language.pick('en');
    expect(patches(h)).toHaveLength(1);
    expect(h.i18n.active()).toBe('pt-BR');
  });
});

describe('LanguageService.syncFromBackend', () => {
  it('applies the language of GET /settings without a PATCH, and the hint does not win over it', async () => {
    const desktop = createFakeDesktop();
    const h = await setup({ hint: 'en', desktop });
    h.api.settings.language = 'pt-BR';
    await h.language.syncFromBackend();
    expect(h.i18n.active()).toBe('pt-BR');
    expect(patches(h)).toHaveLength(0);
    expect(desktop.setLanguage.mock.calls).toEqual([['en'], ['pt-BR']]);
    // The language of the backend is the confirmed one: picking it again sends nothing.
    await h.language.pick('pt-BR');
    expect(patches(h)).toHaveLength(0);
  });

  it('leaves the hinted language alone when the backend agrees', async () => {
    const h = await setup({ hint: 'pt-BR' });
    h.api.settings.language = 'pt-BR';
    await h.language.syncFromBackend();
    expect(h.i18n.active()).toBe('pt-BR');
  });

  it('keeps the active language when GET /settings fails', async () => {
    const h = await setup({ hint: 'pt-BR' });
    h.api.forceNext('getSettings', '500', 'internal');
    await h.language.syncFromBackend();
    expect(h.i18n.active()).toBe('pt-BR');
    expect(h.language.failure()).toBeNull();
  });

  it('resolves a backend tag that is not shipped, and reports a locale that cannot be loaded', async () => {
    const h = await setup();
    h.api.settings.language = 'pt-PT';
    await h.language.syncFromBackend();
    expect(h.i18n.active()).toBe('pt-BR');

    const failing = await (async () => {
      TestBed.resetTestingModule();
      return setup({ failLocales: ['pt-BR'] });
    })();
    failing.api.settings.language = 'pt-BR';
    await failing.language.syncFromBackend();
    expect(failing.i18n.active()).toBe('en');
    expect(failing.language.failure()).toEqual({ kind: 'locale', tag: 'pt-BR' });
  });
});

describe('LanguageService and the Electron menu', () => {
  it('runs the same flow when the menu requests a language', async () => {
    const desktop = createFakeDesktop();
    const h = await setup({ desktop });
    desktop.requestLanguage('pt-BR');
    await flush(20);
    expect(h.i18n.active()).toBe('pt-BR');
    expect(h.api.settings.language).toBe('pt-BR');
    expect(desktop.setLanguage.mock.calls).toEqual([['en'], ['pt-BR']]);
  });

  it('reverts a menu request the same way as a pick when the PATCH fails', async () => {
    const desktop = createFakeDesktop();
    const h = await setup({ desktop });
    h.api.forceNext('updateSettings', '500', 'internal');
    desktop.requestLanguage('pt-BR');
    await flush(20);
    expect(h.i18n.active()).toBe('en');
    expect(desktop.setLanguage.mock.calls).toEqual([['en'], ['pt-BR'], ['en']]);
  });

  it('announces the language when the menu asks for it, as for a pick', async () => {
    const desktop = createFakeDesktop();
    await setup({ desktop });
    desktop.requestLanguage('pt-BR');
    await flush(20);
    expect(TestBed.inject(Announcer).message()).toBe('Idioma alterado para Português (Brasil).');
  });

  it('does not announce the language read from the backend at start', async () => {
    const h = await setup({ hint: 'en' });
    const announce = vi.spyOn(TestBed.inject(Announcer), 'announce');
    h.api.settings.language = 'pt-BR';
    await h.language.syncFromBackend();
    await flush();
    expect(h.i18n.active()).toBe('pt-BR');
    expect(announce).not.toHaveBeenCalled();
  });

  it('announces the pick but not the revert after a failed PATCH', async () => {
    const desktop = createFakeDesktop();
    const h = await setup({ desktop });
    const announce = vi.spyOn(TestBed.inject(Announcer), 'announce');
    h.api.forceNext('updateSettings', '500', 'internal');
    desktop.requestLanguage('pt-BR');
    await flush(20);
    expect(h.i18n.active()).toBe('en');
    expect(announce).toHaveBeenCalledTimes(1);
    expect(announce).toHaveBeenCalledWith('Idioma alterado para Português (Brasil).');
  });

  it('stops listening to the menu when it is destroyed', async () => {
    const desktop = createFakeDesktop();
    await setup({ desktop });
    expect(desktop.languageListeners.size).toBe(1);
    TestBed.resetTestingModule();
    expect(desktop.languageListeners.size).toBe(0);
  });
});
