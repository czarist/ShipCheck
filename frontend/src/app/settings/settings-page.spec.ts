import { TestBed } from '@angular/core/testing';
import { afterEach, describe, expect, it, vi } from 'vitest';
import en from '../../locales/en.json';
import ptBR from '../../locales/pt-BR.json';
import {
  type RenderOptions,
  createFakeDesktop,
  renderComponent,
  settle,
} from '../../testing/harness';
import { MockApi, createMockFetch } from '../../testing/mock-api';
import {
  all,
  check,
  idle,
  pick,
  submit,
  text,
  type as typeInto,
  withText,
} from '../../testing/page-helpers';
import { Announcer } from '../core/announcer';
import { I18nService } from '../i18n/i18n.service';
import { SettingsPage } from './settings-page';

afterEach(() => {
  vi.restoreAllMocks();
  document.body.innerHTML = '';
});

const SECRET = 'sk-test-0123456789abcdef';

async function open(options: RenderOptions = {}) {
  const rendered = await renderComponent(SettingsPage, options);
  await idle(rendered.fixture);
  return rendered;
}

/** An API whose settings already have an address, a model and a stored key (the key itself is never kept). */
function configured(enabled = true): MockApi {
  const api = new MockApi();
  api.settings = {
    language: 'en',
    ai: {
      enabled,
      baseUrl: 'https://api.example.com/v1',
      model: 'glm-4.6',
      apiKeyConfigured: true,
    },
  };
  return api;
}

/**
 * A backend that, against the contract, puts the stored key into the answer of `GET /settings`: what the page
 * does with a key it was handed is then visible. `leaked` says that the key went out in an answer.
 */
let leaked = false;
function leakingSettings(api: MockApi): (request: Request) => Promise<Response> {
  leaked = false;
  return async (request) => {
    const url = new URL(request.url);
    const response = await createMockFetch(api, `${url.origin}/api/v1`)(request);
    if (request.method !== 'GET' || !url.pathname.endsWith('/settings')) return response;
    const body = (await response.json()) as { ai: Record<string, unknown> };
    body.ai['apiKey'] = SECRET;
    leaked = true;
    return new Response(JSON.stringify(body), {
      status: response.status,
      headers: response.headers,
    });
  };
}

const input = (el: HTMLElement, id: string) => el.querySelector(`#${id}`) as HTMLInputElement;
const form = (el: HTMLElement) => el.querySelector('form') as HTMLFormElement;
const saveButton = (el: HTMLElement) =>
  withText(el, 'form button[type="submit"]', en.settings.save) as HTMLButtonElement;
const patches = (api: MockApi) => api.requests.filter((request) => request.method === 'PATCH');
const lastPatch = (api: MockApi): Record<string, unknown> =>
  JSON.parse(patches(api).at(-1)?.body ?? 'null') as Record<string, unknown>;

/** Edits a field the way a user does and renders, so that the form sees the change before the next step. */
async function edit(fixture: Parameters<typeof settle>[0], field: HTMLInputElement, value: string) {
  typeInto(field, value);
  await settle(fixture);
}

describe('SettingsPage loading', () => {
  it('shows the stored settings, the key only as a note, and the analyzer modules read only', async () => {
    const { el } = await open();
    expect(text(el.querySelector('h1'))).toBe(en.settings.title);
    expect(input(el, 'ai-enabled').checked).toBe(false);
    expect(input(el, 'ai-base-url').value).toBe('');
    expect(input(el, 'ai-model').value).toBe('');
    expect(input(el, 'ai-api-key').type).toBe('password');
    expect(text(el.querySelector('#ai-api-key-hint'))).toBe(en.settings.ai.api_key_missing);
    expect(withText(el, 'label', en.settings.ai.remove_key)).toBeUndefined();
    expect(saveButton(el).disabled).toBe(true);
    const modules = all(el, '#settings-modules-title ~ ul > li').map((li) => text(li));
    expect(modules).toHaveLength(8);
    expect(modules[0]).toContain(en.modules.name.audio_cues);
    expect(modules[1]).toContain(en.modules.name.build_integrity);
    expect(modules[2]).toContain(en.modules.name.core);
    expect(modules[2]).toContain('0.1.0');
    expect(modules[2]).toContain(en.modules.state.ready);
    expect(modules[3]).toContain(en.modules.name.input_sequence);
    expect(modules[4]).toContain(en.modules.name.layout_stress);
    expect(modules[5]).toContain(en.modules.name.performance_budget);
    expect(modules[6]).toContain(en.modules.name.session_stability);
    expect(modules[7]).toContain(en.modules.name.ui_contrast);
  });

  it('never puts a stored key on the page, even when a backend sends it by mistake: the field stays empty', async () => {
    const api = configured();
    const { el, harness } = await open({ api, apiFetch: leakingSettings(api) });
    // The answer really carried the key (otherwise this test would prove nothing).
    expect(harness.seen.some((request) => request.url.endsWith('/settings'))).toBe(true);
    expect(leaked).toBe(true);
    expect(input(el, 'ai-api-key').value).toBe('');
    expect(text(el.querySelector('#ai-api-key-hint'))).toBe(en.settings.ai.api_key_saved);
    expect(el.innerHTML).not.toContain(SECRET);
    expect(document.body.innerHTML).not.toContain(SECRET);
    expect(input(el, 'ai-enabled').checked).toBe(true);
    expect(input(el, 'ai-base-url').value).toBe('https://api.example.com/v1');
    expect(input(el, 'ai-model').value).toBe('glm-4.6');
    expect(withText(el, 'label', en.settings.ai.remove_key)).toBeDefined();
  });

  it('shows why the settings could not load and loads them again on Try again', async () => {
    const api = new MockApi();
    api.forceNext('getSettings', '500', 'internal');
    const { el, fixture } = await open({ api });
    expect(text(el.querySelector('[role="alert"]'))).toContain(en.settings.failed);
    expect(el.querySelector('form')).toBeNull();
    (withText(el, 'button', en.common.retry) as HTMLButtonElement).click();
    await idle(fixture);
    expect(form(el)).not.toBeNull();
  });

  it('shows why the modules could not load and loads them again on Try again', async () => {
    const api = new MockApi();
    api.forceNext('listModules', '500', 'internal');
    const { el, fixture } = await open({ api });
    expect(text(el.querySelector('#settings-modules-title ~ app-failure-alert'))).toContain(
      en.settings.modules.failed,
    );
    (
      withText(
        el,
        '#settings-modules-title ~ app-failure-alert button',
        en.common.retry,
      ) as HTMLButtonElement
    ).click();
    await idle(fixture);
    expect(all(el, '#settings-modules-title ~ ul > li')).toHaveLength(8);
  });

  it('writes a module that is unavailable with its state', async () => {
    const api = new MockApi();
    api.modules = [{ ...api.modules[0], state: 'unavailable' }];
    const { el } = await open({ api });
    expect(text(el.querySelector('#settings-modules-title ~ ul > li'))).toContain(
      en.modules.state.unavailable,
    );
  });

  it('follows the language', async () => {
    const { el, fixture } = await open();
    await TestBed.inject(I18nService).activate('pt-BR', false);
    await settle(fixture);
    expect(text(el.querySelector('h1'))).toBe(ptBR.settings.title);
    expect(text(el.querySelector('#ai-api-key-hint'))).toBe(ptBR.settings.ai.api_key_missing);
    expect(text(el.querySelector('#settings-modules-title ~ ul > li'))).toContain(
      ptBR.modules.state.ready,
    );
  });
});

describe('SettingsPage save', () => {
  it('sends only what changed, and the key only because it was typed', async () => {
    const api = new MockApi();
    const { el, fixture } = await open({ api });
    await edit(fixture, input(el, 'ai-base-url'), ' https://api.example.com/v1 ');
    await edit(fixture, input(el, 'ai-model'), 'glm-4.6');
    await edit(fixture, input(el, 'ai-api-key'), ` ${SECRET} `);
    check(input(el, 'ai-enabled'), true);
    await settle(fixture);
    expect(saveButton(el).disabled).toBe(false);
    submit(form(el));
    await idle(fixture);
    expect(lastPatch(api)).toEqual({
      ai: {
        enabled: true,
        baseUrl: 'https://api.example.com/v1',
        model: 'glm-4.6',
        apiKey: SECRET,
      },
    });
    expect(Object.keys(lastPatch(api))).not.toContain('language');
    // Saved: the form shows the stored state, the key is gone from the field and from the page.
    expect(text(el)).toContain(en.settings.saved);
    expect(TestBed.inject(Announcer).message()).toBe(en.settings.saved);
    expect(input(el, 'ai-api-key').value).toBe('');
    expect(text(el.querySelector('#ai-api-key-hint'))).toBe(en.settings.ai.api_key_saved);
    expect(el.innerHTML).not.toContain(SECRET);
    expect(saveButton(el).disabled).toBe(true);
    expect(api.settings.ai).toMatchObject({ enabled: true, apiKeyConfigured: true });
    expect(JSON.stringify(api.settings)).not.toContain(SECRET);
  });

  it('hides the saved note at the next edit', async () => {
    const api = configured(false);
    const { el, fixture } = await open({ api });
    await edit(fixture, input(el, 'ai-model'), 'other-model');
    submit(form(el));
    await idle(fixture);
    expect(text(el)).toContain(en.settings.saved);
    await edit(fixture, input(el, 'ai-model'), 'third-model');
    expect(text(el)).not.toContain(en.settings.saved);
  });

  it('is disabled again when the fields go back to what is stored', async () => {
    const api = configured();
    const { el, fixture } = await open({ api });
    await edit(fixture, input(el, 'ai-model'), 'changed');
    expect(saveButton(el).disabled).toBe(false);
    await edit(fixture, input(el, 'ai-model'), 'glm-4.6');
    expect(saveButton(el).disabled).toBe(true);
    const before = patches(api).length;
    submit(form(el));
    await idle(fixture);
    expect(patches(api)).toHaveLength(before);
  });

  it('sends null, never an empty string, for a field that was cleared', async () => {
    const api = configured(false);
    const { el, fixture } = await open({ api });
    await edit(fixture, input(el, 'ai-model'), '   ');
    submit(form(el));
    await idle(fixture);
    expect(lastPatch(api)).toEqual({ ai: { model: null } });
    expect(api.settings.ai['model']).toBeNull();
  });

  it('does not send twice while the first request is out', async () => {
    const api = configured(false);
    const { el, fixture } = await open({ api });
    await edit(fixture, input(el, 'ai-model'), 'other');
    submit(form(el));
    submit(form(el));
    await idle(fixture);
    expect(patches(api)).toHaveLength(1);
  });

  it('shows the failure of the save and keeps what the user typed', async () => {
    const api = configured(false);
    api.forceNext('updateSettings', '500', 'internal');
    const { el, fixture } = await open({ api });
    await edit(fixture, input(el, 'ai-model'), 'other');
    submit(form(el));
    await idle(fixture);
    expect(text(el.querySelector('form [role="alert"]'))).toContain(en.settings.save_failed);
    expect(text(el.querySelector('form [role="alert"]'))).toContain(en.errors.server.internal);
    expect(input(el, 'ai-model').value).toBe('other');
    expect(text(el)).not.toContain(en.settings.saved);
  });
});

describe('SettingsPage the stored key', () => {
  it('warns before the save that a new address removes the key, and says no more when a key is typed', async () => {
    const api = configured();
    const { el, fixture } = await open({ api });
    expect(el.querySelector('#ai-base-url ~ p[role="status"]')).toBeNull();
    await edit(fixture, input(el, 'ai-base-url'), 'https://other.example.com/v1');
    expect(text(el.querySelector('#ai-base-url ~ p[role="status"]'))).toBe(
      en.settings.ai.base_url_clears_key,
    );
    await edit(fixture, input(el, 'ai-api-key'), SECRET);
    expect(el.querySelector('#ai-base-url ~ p[role="status"]')).toBeNull();
    await edit(fixture, input(el, 'ai-api-key'), '');
    expect(el.querySelector('#ai-base-url ~ p[role="status"]')).not.toBeNull();
    await edit(fixture, input(el, 'ai-base-url'), 'https://api.example.com/v1');
    expect(el.querySelector('#ai-base-url ~ p[role="status"]')).toBeNull();
  });

  it('does not warn when no key is stored', async () => {
    const { el, fixture } = await open();
    await edit(fixture, input(el, 'ai-base-url'), 'https://other.example.com/v1');
    expect(el.querySelector('#ai-base-url ~ p[role="status"]')).toBeNull();
  });

  it('saves the new address without the key and shows that the key is gone', async () => {
    const api = configured(false);
    const { el, fixture } = await open({ api });
    await edit(fixture, input(el, 'ai-base-url'), 'https://other.example.com/v1');
    submit(form(el));
    await idle(fixture);
    expect(lastPatch(api)).toEqual({ ai: { baseUrl: 'https://other.example.com/v1' } });
    expect(text(el.querySelector('#ai-api-key-hint'))).toBe(en.settings.ai.api_key_missing);
  });

  it('removes the key only when asked, with null', async () => {
    const api = configured(false);
    const { el, fixture } = await open({ api });
    const box = withText(el, 'label', en.settings.ai.remove_key)?.querySelector(
      'input',
    ) as HTMLInputElement;
    check(box, true);
    await settle(fixture);
    expect(saveButton(el).disabled).toBe(false);
    submit(form(el));
    await idle(fixture);
    expect(lastPatch(api)).toEqual({ ai: { apiKey: null } });
    expect(text(el.querySelector('#ai-api-key-hint'))).toBe(en.settings.ai.api_key_missing);
    expect(withText(el, 'label', en.settings.ai.remove_key)).toBeUndefined();
  });

  it('offers no removal while a new key is being typed', async () => {
    const api = configured(false);
    const { el, fixture } = await open({ api });
    await edit(fixture, input(el, 'ai-api-key'), SECRET);
    expect(withText(el, 'label', en.settings.ai.remove_key)).toBeUndefined();
    submit(form(el));
    await idle(fixture);
    expect(lastPatch(api)).toEqual({ ai: { apiKey: SECRET } });
  });
});

describe('SettingsPage violations', () => {
  it('shows settings.ai_incomplete next to the switch, translated, and puts the focus there', async () => {
    const { el, fixture } = await open();
    check(input(el, 'ai-enabled'), true);
    await settle(fixture);
    submit(form(el));
    await idle(fixture);
    const error = text(el.querySelector('#ai-enabled-error'));
    expect(error).toContain('AI cannot be turned on without');
    expect(error).toContain(en.values.missing.base_url);
    expect(error).toContain(en.values.missing.model);
    expect(error).toContain(en.values.missing.api_key);
    expect(input(el, 'ai-enabled').getAttribute('aria-invalid')).toBe('true');
    expect(input(el, 'ai-enabled').getAttribute('aria-describedby')).toContain('ai-enabled-error');
    expect(document.activeElement).toBe(input(el, 'ai-enabled'));
    // The alert of the form only repeats what no field shows.
    expect(el.querySelector('form app-failure-alert li')).toBeNull();
  });

  it('shows the same violation in Portuguese when the language changes', async () => {
    const { el, fixture } = await open();
    check(input(el, 'ai-enabled'), true);
    await settle(fixture);
    submit(form(el));
    await idle(fixture);
    await TestBed.inject(I18nService).activate('pt-BR', false);
    await settle(fixture);
    expect(text(el.querySelector('#ai-enabled-error'))).toContain('A IA não pode ser ativada sem');
    expect(text(el.querySelector('#ai-enabled-error'))).toContain(ptBR.values.missing.api_key);
  });

  it.each([
    ['not a web address', 'validation.invalid_url', en.violations.validation.invalid_url],
    ['http://api.example.com/v1', 'validation.insecure_url', en.violations.validation.insecure_url],
  ])('shows the violation of the address %j next to the field', async (value, _code, message) => {
    const api = configured(false);
    const { el, fixture } = await open({ api });
    await edit(fixture, input(el, 'ai-base-url'), value);
    submit(form(el));
    await idle(fixture);
    expect(text(el.querySelector('#ai-base-url-error'))).toBe(message);
    expect(input(el, 'ai-base-url').getAttribute('aria-invalid')).toBe('true');
    expect(document.activeElement).toBe(input(el, 'ai-base-url'));
    // Typing again is a new attempt: the next save clears the old problem.
    await edit(fixture, input(el, 'ai-base-url'), 'https://api.example.com/v2');
    submit(form(el));
    await idle(fixture);
    expect(el.querySelector('#ai-base-url-error')).toBeNull();
  });

  it('shows validation.invalid_characters next to the key (API 0.2.3), in a text that fits a key, and sends no key again', async () => {
    const api = configured(false);
    const { el, fixture } = await open({ api });
    await edit(fixture, input(el, 'ai-api-key'), 'has a space');
    submit(form(el));
    await idle(fixture);
    expect(text(el.querySelector('#ai-api-key-error'))).toBe(
      en.violations.validation.invalid_characters,
    );
    expect(en.violations.validation.invalid_characters).toContain('key');
    expect(ptBR.violations.validation.invalid_characters).toContain('chave');
    expect(input(el, 'ai-api-key').getAttribute('aria-invalid')).toBe('true');
    expect(document.activeElement).toBe(input(el, 'ai-api-key'));
    await edit(fixture, input(el, 'ai-api-key'), SECRET);
    submit(form(el));
    await idle(fixture);
    expect(el.querySelector('#ai-api-key-error')).toBeNull();
    expect(api.settings.ai['apiKeyConfigured']).toBe(true);
  });

  it('answers a new address of an enabled AI without a key with ai_incomplete for the key only, and saves it once AI is turned off with it', async () => {
    const api = configured(true);
    const { el, fixture } = await open({ api });
    await edit(fixture, input(el, 'ai-base-url'), 'https://other.example.com/v1');
    expect(withText(el, 'span', en.settings.ai.base_url_clears_key)).toBeDefined();
    submit(form(el));
    await idle(fixture);
    const error = text(el.querySelector('#ai-enabled-error'));
    expect(error).toContain(en.values.missing.api_key);
    expect(error).not.toContain(en.values.missing.base_url);
    expect(document.activeElement).toBe(input(el, 'ai-enabled'));
    expect(api.settings.ai['baseUrl']).toBe('https://api.example.com/v1');

    check(input(el, 'ai-enabled'), false);
    await settle(fixture);
    submit(form(el));
    await idle(fixture);
    expect(lastPatch(api)).toEqual({
      ai: { enabled: false, baseUrl: 'https://other.example.com/v1' },
    });
    expect(el.querySelector('#ai-enabled-error')).toBeNull();
    expect(api.settings.ai).toMatchObject({ enabled: false, apiKeyConfigured: false });
    expect(input(el, 'ai-base-url').value).toBe('https://other.example.com/v1');
    expect(text(el.querySelector('#ai-api-key-hint'))).toBe(en.settings.ai.api_key_missing);
  });

  it('shows each violation next to its field, and lists the ones the form has no place for in the alert', async () => {
    const api = configured(false);
    api.forceNext('updateSettings', '400', 'validationSeveralViolations');
    const { el, fixture } = await open({ api });
    await edit(fixture, input(el, 'ai-model'), 'other');
    submit(form(el));
    await idle(fixture);
    expect(text(el.querySelector('#ai-enabled-error'))).toContain('true or false');
    expect(text(el.querySelector('#ai-base-url-error'))).toBe(
      en.violations.validation.insecure_url,
    );
    expect(text(el.querySelector('#ai-model-error'))).toBe(en.violations.validation.empty);
    expect(text(el.querySelector('form [role="alert"]'))).toContain(en.settings.save_failed);
    expect(text(el.querySelector('form [role="alert"]'))).toContain(
      en.violations.validation.invalid_language,
    );
    // Only what no field shows: the three violations that sit next to their fields are not repeated.
    expect(all(el, 'form [role="alert"] li').map((item) => text(item))).toEqual([
      en.violations.validation.invalid_language,
      en.violations.validation.unknown_field,
    ]);
    expect(document.activeElement).toBe(input(el, 'ai-enabled'));
  });
});

describe('SettingsPage language', () => {
  it('has the language picker, and a pick changes the language of the whole page at once', async () => {
    const api = new MockApi();
    const { el, fixture, harness } = await open({ api });
    const select = el.querySelector('#app-language') as HTMLSelectElement;
    expect(select).not.toBeNull();
    pick(select, 'pt-BR');
    await idle(fixture);
    expect(text(el.querySelector('h1'))).toBe(ptBR.settings.title);
    expect(harness.api.settings.language).toBe('pt-BR');
  });

  it('does not touch the language when the AI settings are saved', async () => {
    const api = configured(false);
    api.settings.language = 'pt-BR';
    const { el, fixture } = await open({ api });
    await edit(fixture, input(el, 'ai-model'), 'other');
    submit(form(el));
    await idle(fixture);
    expect(lastPatch(api)).toEqual({ ai: { model: 'other' } });
    expect(api.settings.language).toBe('pt-BR');
  });
});

describe('SettingsPage with the desktop shell', () => {
  it('asks nothing before the backend is ready, loads when it is, and again after a restart', async () => {
    const desktop = createFakeDesktop();
    const { el, fixture, harness } = await open({ desktop, api: configured(false) });
    expect(harness.seen).toHaveLength(0);
    expect(el.querySelector('form')).toBeNull();
    desktop.emitStatus({ state: 'ready' });
    await idle(fixture);
    expect(input(el, 'ai-model').value).toBe('glm-4.6');
    desktop.emitStatus({ state: 'restarting', attempt: 1 });
    await idle(fixture);
    expect(el.querySelector('form')).toBeNull();
    desktop.emitStatus({ state: 'ready' });
    await idle(fixture);
    expect(input(el, 'ai-model').value).toBe('glm-4.6');
  });
});
