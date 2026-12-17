import { Component } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { afterEach, describe, expect, it, vi } from 'vitest';
import en from '../../locales/en.json';
import ptBR from '../../locales/pt-BR.json';
import { renderComponent, settle } from '../../testing/harness';
import { I18nService } from './i18n.service';
import { LanguagePicker } from './language-picker';
import { TranslatePipe } from './translate.pipe';

afterEach(() => {
  vi.restoreAllMocks();
  document.body.innerHTML = '';
  document.documentElement.lang = '';
});

const select = (el: HTMLElement): HTMLSelectElement =>
  el.querySelector('select') as HTMLSelectElement;
const choose = (el: HTMLElement, tag: string): void => {
  select(el).value = tag;
  select(el).dispatchEvent(new Event('change'));
};
const text = (el: Element | null): string => (el?.textContent ?? '').replace(/\s+/g, ' ').trim();

describe('LanguagePicker', () => {
  it('lists the manifest languages by autonym, marks each with its lang, and selects the active one', async () => {
    const { el } = await renderComponent(LanguagePicker);
    const options = Array.from(select(el).options);
    expect(options.map((option) => text(option))).toEqual([
      'English',
      'Español',
      '日本語',
      '한국어',
      'Português (Brasil)',
      '简体中文',
      '繁體中文',
    ]);
    expect(options.map((option) => option.getAttribute('lang'))).toEqual([
      'en',
      'es',
      'ja',
      'ko',
      'pt-BR',
      'zh-CN',
      'zh-TW',
    ]);
    expect(select(el).value).toBe('en');
    expect(el.querySelector('label')?.getAttribute('for')).toBe(select(el).id);
    expect(text(el.querySelector('label'))).toBe(en.app.language.label);
  });

  it('starts on the hinted language', async () => {
    const { el } = await renderComponent(LanguagePicker, { hint: 'pt-BR' });
    expect(select(el).value).toBe('pt-BR');
    expect(text(el.querySelector('label'))).toBe(ptBR.app.language.label);
  });

  it('switches the language at runtime without a reload and sends it to the backend', async () => {
    const { fixture, el, harness } = await renderComponent(LanguagePicker);
    choose(el, 'pt-BR');
    await settle(fixture);
    expect(TestBed.inject(I18nService).active()).toBe('pt-BR');
    expect(text(el.querySelector('label'))).toBe(ptBR.app.language.label);
    expect(select(el).value).toBe('pt-BR');
    expect(harness.api.settings.language).toBe('pt-BR');
    expect(document.documentElement.lang).toBe('pt-BR');
  });

  it('shows a failed change translated, in the language it reverted to, and takes it away at the next pick', async () => {
    const { fixture, el, harness } = await renderComponent(LanguagePicker);
    harness.api.forceNext('updateSettings', '500', 'internal');
    choose(el, 'pt-BR');
    await settle(fixture);
    expect(select(el).value).toBe('en');
    expect(el.querySelector('[role="alert"]')).not.toBeNull();
    expect(text(el.querySelector('[role="alert"]'))).toBe(en.errors.server.internal);

    choose(el, 'pt-BR');
    await settle(fixture);
    expect(el.querySelector('[role="alert"]')).toBeNull();
  });

  it('shows a translated message for a failure of the client itself', async () => {
    const { fixture, el, harness } = await renderComponent(LanguagePicker);
    const original = harness.fetch.getMockImplementation() as typeof fetch;
    harness.fetch.mockImplementation((input, init) =>
      String(input instanceof Request ? input.url : input).includes('/api/v1')
        ? Promise.reject(new TypeError('offline'))
        : original(input, init),
    );
    choose(el, 'pt-BR');
    await settle(fixture);
    expect(text(el.querySelector('[role="alert"]'))).toBe(en.client_errors.no_response);
  });

  it('names the language in the message when its files cannot be loaded', async () => {
    const { fixture, el } = await renderComponent(LanguagePicker, { failLocales: ['pt-BR'] });
    choose(el, 'pt-BR');
    await settle(fixture);
    expect(select(el).value).toBe('en');
    expect(text(el.querySelector('[role="alert"]'))).toBe(
      'The language files for Português (Brasil) could not be loaded. The language was not changed.',
    );
  });
});

describe('TranslatePipe', () => {
  @Component({
    selector: 'app-pipe-host',
    imports: [TranslatePipe],
    template: `<p id="a">{{ 'app.name' | t }}</p>
      <p id="b">{{ 'app.language.changed' | t: { name: who } }}</p>`,
  })
  class Host {
    who = 'Ana';
  }

  it('renders a key with and without arguments, and follows the active language', async () => {
    const { fixture, el } = await renderComponent(Host);
    expect(text(el.querySelector('#a'))).toBe('ShipCheck');
    expect(text(el.querySelector('#b'))).toBe('Language changed to Ana.');
    await TestBed.inject(I18nService).activate('pt-BR', false);
    await settle(fixture);
    expect(text(el.querySelector('#b'))).toBe('Idioma alterado para Ana.');
  });
});
