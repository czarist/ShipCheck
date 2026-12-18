import { Component } from '@angular/core';
import { provideRouter } from '@angular/router';
import { afterEach, describe, expect, it } from 'vitest';
import en from '../../locales/en.json';
import ptBR from '../../locales/pt-BR.json';
import { createFakeDesktop, renderComponent, settle } from '../../testing/harness';
import { MockApi } from '../../testing/mock-api';
import { all, check, idle, submit, text, type as typeInto } from '../../testing/page-helpers';
import { POLL_INTERVAL_MS } from '../core/tokens';
import { ProjectPage } from './project-page';

@Component({ selector: 'app-blank', template: '' })
class Blank {}

const MOONLIT = '0198f3a0-11c4-7e22-a0b3-91d4c7e5f2a6';

afterEach(() => {
  document.body.innerHTML = '';
});

async function open(api = new MockApi(), hint?: string) {
  const rendered = await renderComponent(ProjectPage, {
    api,
    ...(hint ? { hint } : {}),
    inputs: { projectId: MOONLIT },
    providers: [
      provideRouter([{ path: 'runs/:runId', component: Blank }]),
      { provide: POLL_INTERVAL_MS, useValue: 5 },
    ],
  });
  await idle(rendered.fixture);
  return { ...rendered, api };
}

const box = (el: HTMLElement, id: string) =>
  el.querySelector(`#run-module-${id}`) as HTMLInputElement;
const field = (el: HTMLElement) => el.querySelector('#run-path') as HTMLInputElement;
const form = (el: HTMLElement) => el.querySelector('form') as HTMLFormElement;
const bodyOf = (api: MockApi) =>
  JSON.parse(api.requests.filter((request) => request.method === 'POST').at(-1)?.body ?? 'null');

describe('ProjectPage module choice (F4, REST 0.4.0 moduleIds)', () => {
  it('offers every module but the core, none chosen, with what each one checks and the note on the core', async () => {
    const { el } = await open();
    const group = el.querySelector('fieldset#run-modules') as HTMLElement;
    expect(group).not.toBeNull();
    expect(text(group.querySelector('legend'))).toBe(en.runs.start.modules.legend);
    expect(text(group.querySelector('#run-modules-hint'))).toBe(
      `${en.runs.start.modules.hint} ${en.runs.start.modules.core_note}`,
    );
    expect(all(group, 'input[type="checkbox"]').map((input) => input.id)).toEqual([
      'run-module-audio_cues',
      'run-module-build_integrity',
      'run-module-input_sequence',
      'run-module-layout_stress',
      'run-module-performance_budget',
      'run-module-session_stability',
      'run-module-ui_contrast',
    ]);
    for (const input of all<HTMLInputElement>(group, 'input[type="checkbox"]')) {
      expect(input.checked).toBe(false);
      expect(input.disabled).toBe(false);
    }
    const label = el.querySelector('label[for="run-module-input_sequence"]');
    expect(text(label)).toBe(en.modules.name.input_sequence);
    expect(text(el.querySelector('#run-module-description-input_sequence'))).toBe(
      en.modules.description.input_sequence,
    );
    expect(box(el, 'input_sequence').getAttribute('aria-describedby')).toBe(
      'run-module-description-input_sequence',
    );
    expect(group.getAttribute('aria-describedby')).toBe('run-modules-hint');
  });

  it('sends no moduleIds when none is chosen: every module runs', async () => {
    const { el, fixture, api } = await open();
    typeInto(field(el), '/home/dev/builds/aurora');
    submit(form(el));
    await idle(fixture);
    expect(bodyOf(api)).toEqual({ input: { kind: 'folder', path: '/home/dev/builds/aurora' } });
  });

  it('sends the chosen modules in the order of the list, and takes one back when it is unticked', async () => {
    const { el, fixture, api } = await open();
    check(box(el, 'input_sequence'), true);
    check(box(el, 'build_integrity'), true);
    check(box(el, 'build_integrity'), false);
    await settle(fixture);
    expect(box(el, 'build_integrity').checked).toBe(false);
    expect(box(el, 'input_sequence').checked).toBe(true);
    typeInto(field(el), '/home/dev/builds/aurora');
    submit(form(el));
    await idle(fixture);
    expect(bodyOf(api)).toEqual({
      input: { kind: 'folder', path: '/home/dev/builds/aurora' },
      moduleIds: ['input_sequence'],
    });
    // The skipped module of the started run is on the run's row, not on the form.
    check(box(el, 'build_integrity'), true);
    typeInto(field(el), '/home/dev/builds/aurora');
    submit(form(el));
    await idle(fixture);
    expect(bodyOf(api).moduleIds).toEqual(['build_integrity', 'input_sequence']);
  });

  it('shows a module that cannot run as unavailable and does not let it be chosen', async () => {
    const api = new MockApi();
    api.modules = api.modules.map((module) =>
      module.id === 'input_sequence' ? { ...module, state: 'unavailable' } : module,
    );
    const { el } = await open(api);
    expect(box(el, 'input_sequence').disabled).toBe(true);
    expect(text(el.querySelector('label[for="run-module-input_sequence"]'))).toBe(
      en.runs.start.modules.unavailable.replace('{name}', en.modules.name.input_sequence),
    );
  });

  it('shows a module of a later version by its id, without a description', async () => {
    const api = new MockApi();
    api.modules = [
      ...api.modules,
      { ...api.modules[1], id: 'future_module' } as (typeof api.modules)[number],
    ];
    const { el } = await open(api);
    expect(text(el.querySelector('label[for="run-module-future_module"]'))).toBe('future_module');
    expect(el.querySelector('#run-module-description-future_module')).toBeNull();
    expect(box(el, 'future_module').getAttribute('aria-describedby')).toBeNull();
  });

  it('writes the choice in both languages', async () => {
    const { el } = await open(new MockApi(), 'pt-BR');
    expect(text(el.querySelector('#run-modules legend'))).toBe(ptBR.runs.start.modules.legend);
    expect(text(el.querySelector('label[for="run-module-input_sequence"]'))).toBe(
      ptBR.modules.name.input_sequence,
    );
    expect(text(el.querySelector('#run-module-description-build_integrity'))).toBe(
      ptBR.modules.description.build_integrity,
    );
  });

  it('shows the violation of moduleIds next to the choice, and the others in the alert of the form', async () => {
    const api = new MockApi();
    const { el, fixture } = await open(api);
    check(box(el, 'input_sequence'), true);
    // The backend no longer has the module: `/moduleIds/0` is not a valid value, and the kind is wrong as well.
    const original = api.handle.bind(api);
    api.handle = (request) =>
      request.method === 'POST' && request.path.endsWith('/runs')
        ? {
            status: 400,
            headers: { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' },
            body: JSON.stringify({
              code: 'validation.failed',
              params: {
                violations: [
                  { field: '/moduleIds/0', code: 'validation.invalid_value', params: {} },
                  { field: '/input/kind', code: 'validation.invalid_value', params: {} },
                ],
              },
            }),
          }
        : original(request);
    typeInto(field(el), '/home/dev/builds/aurora');
    submit(form(el));
    await idle(fixture);
    expect(text(el.querySelector('#run-modules-error'))).toBe(
      en.violations.validation.invalid_value,
    );
    expect(el.querySelector('#run-modules')?.getAttribute('aria-describedby')).toBe(
      'run-modules-hint run-modules-error',
    );
    const alert = text(el.querySelector('form app-failure-alert'));
    expect(alert).toContain(en.runs.start.failed);
    // The module violation is not listed twice: only the one that has no field of its own is.
    expect(alert.split(en.violations.validation.invalid_value)).toHaveLength(2);
    // Choosing again takes the problem away.
    check(box(el, 'input_sequence'), false);
    await settle(fixture);
    expect(el.querySelector('#run-modules-error')).toBeNull();
  });

  it('shows only the violation of moduleIds next to the choice when it is the only one', async () => {
    const api = new MockApi();
    const { el, fixture } = await open(api);
    check(box(el, 'input_sequence'), true);
    api.modules = api.modules.filter((module) => module.id !== 'input_sequence');
    typeInto(field(el), '/home/dev/builds/aurora');
    submit(form(el));
    await idle(fixture);
    expect(text(el.querySelector('#run-modules-error'))).toBe(
      en.violations.validation.invalid_value,
    );
    expect(el.querySelector('form app-failure-alert')).toBeNull();
  });

  /** The backend answers the start of a run with these violations, whatever was sent. */
  const refuseWith = (api: MockApi, violations: { field: string; code: string }[]) => {
    const original = api.handle.bind(api);
    api.handle = (request) =>
      request.method === 'POST' && request.path.endsWith('/runs')
        ? {
            status: 400,
            headers: { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' },
            body: JSON.stringify({
              code: 'validation.failed',
              params: { violations: violations.map((v) => ({ ...v, params: {} })) },
            }),
          }
        : original(request);
  };

  it('shows every violation of moduleIds, and moves the focus to the checkbox of the first one', async () => {
    const api = new MockApi();
    const { el, fixture } = await open(api);
    check(box(el, 'build_integrity'), true);
    check(box(el, 'input_sequence'), true);
    refuseWith(api, [
      { field: '/moduleIds/1', code: 'validation.invalid_value' },
      { field: '/moduleIds/0', code: 'validation.invalid_value' },
    ]);
    typeInto(field(el), '/home/dev/builds/aurora');
    submit(form(el));
    await idle(fixture);
    const lines = all(el, '#run-modules-error p').map((line) => text(line));
    expect(lines).toEqual([
      en.violations.validation.invalid_value,
      en.violations.validation.invalid_value,
    ]);
    expect(el.querySelector('#run-modules-error')?.getAttribute('role')).toBe('alert');
    // The first violation is the item 1 of the request: the second module that was ticked.
    expect(document.activeElement).toBe(box(el, 'input_sequence'));
    expect(el.querySelector('form app-failure-alert')).toBeNull();
  });

  it('moves the focus to the first module that can be chosen when the list as a whole is refused', async () => {
    const api = new MockApi();
    const { el, fixture } = await open(api);
    check(box(el, 'input_sequence'), true);
    refuseWith(api, [{ field: '/moduleIds', code: 'validation.empty' }]);
    typeInto(field(el), '/home/dev/builds/aurora');
    submit(form(el));
    await idle(fixture);
    expect(text(el.querySelector('#run-modules-error'))).toBe(en.violations.validation.empty);
    expect(document.activeElement).toBe(box(el, 'audio_cues'));
  });

  it('moves the focus to the module choice, which comes first in the form, when the path is refused as well', async () => {
    const api = new MockApi();
    const { el, fixture } = await open(api);
    check(box(el, 'input_sequence'), true);
    refuseWith(api, [
      { field: '/input/path', code: 'validation.invalid_path' },
      { field: '/moduleIds/0', code: 'validation.invalid_value' },
    ]);
    typeInto(field(el), '/home/dev/builds/aurora');
    submit(form(el));
    await idle(fixture);
    expect(el.querySelector('#run-path-error')).not.toBeNull();
    expect(el.querySelector('#run-modules-error')).not.toBeNull();
    expect(document.activeElement).toBe(box(el, 'input_sequence'));
  });

  it('does not name a chosen module that is no longer ready after the list is read again', async () => {
    const desktop = createFakeDesktop();
    const api = new MockApi();
    const { el, fixture } = await renderComponent(ProjectPage, {
      api,
      desktop,
      inputs: { projectId: MOONLIT },
      providers: [provideRouter([]), { provide: POLL_INTERVAL_MS, useValue: 5 }],
    });
    desktop.emitStatus({ state: 'ready' } as never);
    await idle(fixture);
    check(box(el, 'input_sequence'), true);
    check(box(el, 'build_integrity'), true);
    // The backend restarts and the module cannot run any more: it is still listed, but it is no longer chosen.
    api.modules = api.modules.map((module) =>
      module.id === 'input_sequence' ? { ...module, state: 'unavailable' } : module,
    );
    desktop.emitStatus({ state: 'restarting', attempt: 1 } as never);
    await idle(fixture);
    desktop.emitStatus({ state: 'ready' } as never);
    await idle(fixture);
    expect(box(el, 'input_sequence').disabled).toBe(true);
    expect(box(el, 'input_sequence').checked).toBe(false);
    typeInto(field(el), '/home/dev/builds/aurora');
    submit(form(el));
    await idle(fixture);
    expect(bodyOf(api).moduleIds).toEqual(['build_integrity']);
  });

  it('says that the list of modules could not be loaded, still starts a run for every module, and loads the list again', async () => {
    const api = new MockApi();
    api.forceNext('listModules', '401', 'tokenMissing');
    const { el, fixture } = await open(api);
    expect(el.querySelector('fieldset#run-modules')).toBeNull();
    expect(text(el.querySelector('form app-failure-alert'))).toContain(
      en.runs.start.modules.failed,
    );
    typeInto(field(el), '/home/dev/builds/aurora');
    submit(form(el));
    await idle(fixture);
    expect(bodyOf(api).moduleIds).toBeUndefined();
    const retry = Array.from(el.querySelectorAll('form app-failure-alert button')).find(
      (button) => text(button) === en.common.retry,
    ) as HTMLButtonElement;
    retry.click();
    await idle(fixture);
    expect(el.querySelector('fieldset#run-modules')).not.toBeNull();
    expect(el.querySelector('form app-failure-alert')).toBeNull();
  });

  it('asks for the modules only when the backend is ready, and again after a restart', async () => {
    const desktop = createFakeDesktop();
    const api = new MockApi();
    const { el, fixture } = await renderComponent(ProjectPage, {
      api,
      desktop,
      inputs: { projectId: MOONLIT },
      providers: [provideRouter([]), { provide: POLL_INTERVAL_MS, useValue: 5 }],
    });
    await idle(fixture);
    expect(api.requests.some((request) => request.path === '/modules')).toBe(false);
    desktop.emitStatus({ state: 'ready' } as never);
    await idle(fixture);
    expect(api.requests.filter((request) => request.path === '/modules')).toHaveLength(1);
    expect(el.querySelector('fieldset#run-modules')).not.toBeNull();
    desktop.emitStatus({ state: 'restarting', attempt: 1 } as never);
    await idle(fixture);
    expect(el.querySelector('fieldset#run-modules')).toBeNull();
    desktop.emitStatus({ state: 'ready' } as never);
    await idle(fixture);
    expect(api.requests.filter((request) => request.path === '/modules')).toHaveLength(2);
  });

  it('drops a chosen module that the list no longer has once the list is read again', async () => {
    const desktop = createFakeDesktop();
    const api = new MockApi();
    const { el, fixture } = await renderComponent(ProjectPage, {
      api,
      desktop,
      inputs: { projectId: MOONLIT },
      providers: [provideRouter([]), { provide: POLL_INTERVAL_MS, useValue: 5 }],
    });
    desktop.emitStatus({ state: 'ready' } as never);
    await idle(fixture);
    check(box(el, 'input_sequence'), true);
    // The backend restarts without the module: the choice that cannot be sent any more goes away with it.
    api.modules = api.modules.filter((module) => module.id !== 'input_sequence');
    desktop.emitStatus({ state: 'restarting', attempt: 1 } as never);
    await idle(fixture);
    desktop.emitStatus({ state: 'ready' } as never);
    await idle(fixture);
    expect(el.querySelector('#run-module-input_sequence')).toBeNull();
    typeInto(field(el), '/home/dev/builds/aurora');
    submit(form(el));
    await idle(fixture);
    expect(bodyOf(api).moduleIds).toBeUndefined();
  });
});
