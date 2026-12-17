import { computed } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { afterEach, describe, expect, it, vi } from 'vitest';
import en from '../../locales/en.json';
import index from '../../locales/index.json';
import ptBR from '../../locales/pt-BR.json';
import { createFakeDesktop, flush, startI18n } from '../../testing/harness';
import { Announcer } from '../core/announcer';
import { I18nService, LANGUAGE_HINT_KEY, LocaleLoadError, MissingKeyError } from './i18n.service';
import { MissingArgumentError } from './message';
import { ManifestError } from './manifest';

afterEach(() => {
  vi.restoreAllMocks();
  document.documentElement.lang = '';
  document.documentElement.dir = '';
});

const warnings = () => vi.spyOn(console, 'warn').mockImplementation(() => undefined);

describe('I18nService.init', () => {
  it('starts in en without a hint: manifest, en file, lang, dir, title, hint and the desktop menus', async () => {
    const desktop = createFakeDesktop();
    const { storage, fetch } = await startI18n({ desktop });
    const i18n = TestBed.inject(I18nService);

    expect(i18n.active()).toBe('en');
    expect(i18n.locales().map((entry) => entry.tag)).toEqual([
      'en',
      'es',
      'ja',
      'ko',
      'pt-BR',
      'zh-CN',
      'zh-TW',
    ]);
    expect(i18n.activeEntry()).toMatchObject({ tag: 'en', name: 'English' });
    expect(document.documentElement.lang).toBe('en');
    expect(document.documentElement.dir).toBe('ltr');
    expect(document.title).toBe(en.app.title);
    expect(storage?.data.get(LANGUAGE_HINT_KEY)).toBe('en');
    expect(desktop.setLanguage.mock.calls).toEqual([['en']]);
    expect(fetch.mock.calls.map(([url]) => new URL(String(url)).pathname).sort()).toEqual([
      '/locales/en.json',
      '/locales/index.json',
    ]);
  });

  it.each([
    ['pt-BR', 'pt-BR'],
    ['pt-br', 'pt-BR'],
    ['pt', 'pt-BR'],
    ['pt-PT', 'pt-BR'],
    ['fr', 'en'],
    ['en-GB', 'en'],
  ])('resolves the hint %s to %s', async (hint, expected) => {
    await startI18n({ hint });
    const i18n = TestBed.inject(I18nService);
    expect(i18n.active()).toBe(expected);
    expect(document.documentElement.lang).toBe(expected);
  });

  it('writes the language of the hint into the page and the title', async () => {
    await startI18n({ hint: 'pt-BR' });
    expect(document.title).toBe(ptBR.app.title);
    expect(TestBed.inject(I18nService).t('app.language.label')).toBe(ptBR.app.language.label);
  });

  it('starts in en when only the hinted language cannot be loaded', async () => {
    const warn = warnings();
    await startI18n({ hint: 'pt-BR', failLocales: ['pt-BR'] });
    expect(TestBed.inject(I18nService).active()).toBe('en');
    expect(warn).toHaveBeenCalledWith(expect.stringContaining('"pt-BR" could not be loaded'));
  });

  it('rejects with LocaleLoadError when the manifest or en cannot be loaded', async () => {
    await expect(startI18n({ failLocales: ['index'] })).rejects.toMatchObject({
      name: 'LocaleLoadError',
      tag: 'en',
    });
    TestBed.resetTestingModule();
    await expect(startI18n({ failLocales: ['en'] })).rejects.toBeInstanceOf(LocaleLoadError);
  });

  it('rejects when the answer is not JSON, when the network fails, and when the manifest is invalid', async () => {
    await expect(
      startI18n({ fetch: () => Promise.resolve(new Response('<html>', { status: 200 })) }),
    ).rejects.toBeInstanceOf(LocaleLoadError);
    TestBed.resetTestingModule();
    await expect(
      startI18n({ fetch: () => Promise.reject(new TypeError('offline')) }),
    ).rejects.toThrow('Could not load locale "en"');
    TestBed.resetTestingModule();
    await expect(
      startI18n({ locales: { index: { version: 2, locales: [] } } }),
    ).rejects.toBeInstanceOf(ManifestError);
  });

  it('works without a usable hint storage', async () => {
    await startI18n({ storage: null });
    expect(TestBed.inject(I18nService).active()).toBe('en');
    TestBed.resetTestingModule();
    const throwing = {
      getItem: () => {
        throw new Error('denied');
      },
      setItem: () => {
        throw new Error('denied');
      },
    };
    await startI18n({ storage: throwing as never });
    expect(TestBed.inject(I18nService).active()).toBe('en');
  });

  it('takes the direction of the locale from the manifest', async () => {
    const manifest = {
      version: 1,
      locales: [...index.locales, { tag: 'ar', name: 'العربية', dir: 'rtl' }],
    };
    await startI18n({ hint: 'ar', locales: { index: manifest, ar: { app: { title: 'x' } } } });
    expect(document.documentElement.dir).toBe('rtl');
    expect(document.documentElement.lang).toBe('ar');
  });

  it('logs and goes on when the desktop shell does not accept the language', async () => {
    const warn = warnings();
    const desktop = createFakeDesktop();
    desktop.setLanguage.mockRejectedValue(new Error('refused'));
    await startI18n({ desktop });
    await flush();
    expect(warn).toHaveBeenCalledWith(
      'i18n: the desktop shell did not accept the language',
      expect.any(Error),
    );
  });
});

describe('I18nService.activate', () => {
  it('loads a locale once, applies it, announces it and tells the desktop', async () => {
    const desktop = createFakeDesktop();
    const { fetch, storage } = await startI18n({ desktop });
    const i18n = TestBed.inject(I18nService);

    await i18n.activate('pt-BR', true);
    expect(i18n.active()).toBe('pt-BR');
    expect(document.documentElement.lang).toBe('pt-BR');
    expect(document.title).toBe(ptBR.app.title);
    expect(storage?.data.get(LANGUAGE_HINT_KEY)).toBe('pt-BR');
    expect(desktop.setLanguage.mock.calls).toEqual([['en'], ['pt-BR']]);
    await flush();
    expect(TestBed.inject(Announcer).message()).toBe('Idioma alterado para Português (Brasil).');

    await i18n.activate('en', false);
    await i18n.activate('pt-BR', false);
    const loaded = fetch.mock.calls.filter(([url]) => String(url).endsWith('/locales/pt-BR.json'));
    expect(loaded).toHaveLength(1);
  });

  it('does not announce when asked not to', async () => {
    await startI18n();
    await TestBed.inject(I18nService).activate('pt-BR', false);
    await flush();
    expect(TestBed.inject(Announcer).message()).toBe('');
  });

  it('keeps the previous language when the locale cannot be loaded', async () => {
    const desktop = createFakeDesktop();
    await startI18n({ desktop, failLocales: ['pt-BR'] });
    const i18n = TestBed.inject(I18nService);
    await expect(i18n.activate('pt-BR', true)).rejects.toMatchObject({
      name: 'LocaleLoadError',
      tag: 'pt-BR',
    });
    expect(i18n.active()).toBe('en');
    expect(document.documentElement.lang).toBe('en');
    expect(desktop.setLanguage.mock.calls).toEqual([['en']]);
  });
});

describe('I18nService messages', () => {
  it('formats messages with arguments for the active locale', async () => {
    await startI18n();
    const i18n = TestBed.inject(I18nService);
    expect(i18n.format('startup.restarting', { attempt: 1234 })).toBe(
      'The local engine stopped and is restarting (attempt 1,234).',
    );
    await i18n.activate('pt-BR', false);
    expect(i18n.format('startup.restarting', { attempt: 1234 })).toBe(
      ptBR.startup.restarting.replace('{attempt, number}', '1.234'),
    );
  });

  it('falls back to en for a key the active locale lacks, and knows which keys exist', async () => {
    await startI18n({
      hint: 'pt-BR',
      locales: { 'pt-BR': { app: { title: 'só o título' } } },
    });
    const i18n = TestBed.inject(I18nService);
    expect(i18n.t('app.title')).toBe('só o título');
    expect(i18n.t('app.name')).toBe('ShipCheck');
    expect(i18n.has('app.title')).toBe(true);
    expect(i18n.has('app.name')).toBe(true);
    expect(i18n.has('app.nope')).toBe(false);
  });

  it('throws in strict mode for a missing key or argument', async () => {
    await startI18n();
    const i18n = TestBed.inject(I18nService);
    expect(() => i18n.t('app.nope')).toThrow(MissingKeyError);
    expect(() => i18n.t('app.nope')).toThrow('Missing translation key "app.nope"');
    expect(() => i18n.t('app.language.changed')).toThrow(MissingArgumentError);
    expect(() => i18n.format('app.nope')).toThrow(MissingKeyError);
  });

  it('shows the key and warns once per key outside strict mode', async () => {
    await startI18n({ strict: false });
    const warn = warnings();
    const i18n = TestBed.inject(I18nService);
    expect(i18n.t('app.nope')).toBe('app.nope');
    expect(i18n.t('app.nope')).toBe('app.nope');
    expect(i18n.t('app.language.changed')).toBe('app.language.changed');
    expect(warn).toHaveBeenCalledTimes(2);
    expect(warn).toHaveBeenCalledWith('i18n: Missing translation key "app.nope"');
  });

  it('does not hide other errors outside strict mode', async () => {
    await startI18n({ strict: false, locales: { en: { app: { title: 'ok', broken: '{open' } } } });
    expect(() => TestBed.inject(I18nService).t('app.broken')).toThrow();
  });

  it('tracks the active language: a computed over t() changes when the language does', async () => {
    await startI18n();
    const i18n = TestBed.inject(I18nService);
    const label = computed(() => i18n.t('app.language.label'));
    expect(label()).toBe('Language');
    await i18n.activate('pt-BR', false);
    expect(label()).toBe('Idioma');
  });
});
