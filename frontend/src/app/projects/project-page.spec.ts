import { Component } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { afterEach, describe, expect, it, vi } from 'vitest';
import en from '../../locales/en.json';
import ptBR from '../../locales/pt-BR.json';
import {
  type RenderOptions,
  createFakeDesktop,
  flush,
  renderComponent,
  settle,
} from '../../testing/harness';
import { createGate, sleep } from '../../testing/gate';
import { MockApi } from '../../testing/mock-api';
import {
  all,
  idle,
  labelsMissingVisibleText,
  pick,
  submit,
  text,
  type as typeInto,
  until,
  withText,
} from '../../testing/page-helpers';
import { Announcer } from '../core/announcer';
import { POLL_INTERVAL_MS } from '../core/tokens';
import { I18nService } from '../i18n/i18n.service';
import { ProjectPage, cleanPath, isActive } from './project-page';

@Component({ selector: 'app-blank', template: '' })
class Blank {}

const STARFALL = '0198f3c2-7b1e-7c3a-9d41-5a6f0e2b8c11';
const MOONLIT = '0198f3a0-11c4-7e22-a0b3-91d4c7e5f2a6';

afterEach(() => {
  vi.restoreAllMocks();
  document.body.innerHTML = '';
});

async function open(projectId = STARFALL, options: RenderOptions = {}) {
  const rendered = await renderComponent(ProjectPage, {
    ...options,
    inputs: { projectId },
    providers: [
      provideRouter([
        { path: 'projects', component: Blank },
        { path: 'runs/:runId', component: Blank },
      ]),
      { provide: POLL_INTERVAL_MS, useValue: 5 },
      ...(options.providers ?? []),
    ],
  });
  await idle(rendered.fixture);
  return rendered;
}

const rows = (el: HTMLElement): HTMLElement[] => all(el, '#runs-title ~ ul > li');
const field = (el: HTMLElement) => el.querySelector('#run-path') as HTMLInputElement;
const form = (el: HTMLElement) => el.querySelector('form') as HTMLFormElement;
const lastPost = (api: MockApi) =>
  api.requests.filter((request) => request.method === 'POST').at(-1);

describe('cleanPath', () => {
  it.each([
    ['/home/dev/builds/starfall', '/home/dev/builds/starfall'],
    ['  /home/dev/builds  ', '/home/dev/builds'],
    ['"/home/dev/my build"', '/home/dev/my build'],
    ["'/home/dev/my build'", '/home/dev/my build'],
    ['  "C:\\Games\\Starfall"  ', 'C:\\Games\\Starfall'],
    ['" /home/dev "', '/home/dev'],
    ['""/home/dev""', '"/home/dev"'],
    ['"/home/dev\'', '"/home/dev\''],
    ['"', '"'],
    ['""', ''],
    ['   ', ''],
    ['', ''],
  ])('turns %j into %j', (raw, clean) => {
    expect(cleanPath(raw)).toBe(clean);
  });
});

describe('isActive', () => {
  it.each([
    ['queued', true],
    ['running', true],
    ['completed', false],
    ['failed', false],
  ])('%s is %s', (status, active) => {
    expect(isActive({ status } as never)).toBe(active);
  });
});

describe('ProjectPage runs', () => {
  it('shows the project, its runs with status, input and counts, and a link to each result', async () => {
    const { el } = await open();
    expect(text(el.querySelector('h1'))).toBe('Starfall');
    expect(el.querySelector('h1 bdi')).not.toBeNull();
    expect(text(el.querySelector('header'))).toContain('3 runs');
    const items = rows(el);
    expect(items).toHaveLength(3);
    const first = items.find((item) => text(item).includes('starfall-0.3.2')) as HTMLElement;
    expect(text(first)).toContain(en.runs.status.completed);
    expect(text(first)).toContain(en.runs.input_kind.folder);
    expect(text(first)).toContain('/home/dev/builds/starfall-0.3.2');
    expect(text(first)).toContain('842 files');
    // The date says what it is the date of.
    expect(text(first)).toContain(en.runs.item.created.split(' {')[0]);
    const link = first.querySelector('a') as HTMLAnchorElement;
    expect(link.getAttribute('href')).toBe('/runs/0198f3d4-90ab-7b3c-b6e2-4f1a8c0d7e19');
    expect(link.getAttribute('aria-label')).toContain('/home/dev/builds/starfall-0.3.2');
    expect(text(el.querySelector('a[href="/projects"]'))).toBe(en.projects.back);
  });

  it('shows the path of a run as plain text, isolated from the text around it', async () => {
    const api = new MockApi();
    api.addRun(STARFALL, { input: { kind: 'folder', path: '/tmp/<b>x</b>\u202Efdp.exe' } });
    const { el } = await open(STARFALL, { api });
    expect(el.querySelector('li b')).toBeNull();
    expect(all(el, '#runs-title ~ ul bdi').map((bdi) => text(bdi))).toContain(
      '/tmp/<b>x</b>\u202Efdp.exe',
    );
  });

  it('cannot be closed early by a pop in a path or a name: U+2069 then U+202E stay inside the isolate, in the page and in the labels', async () => {
    const api = new MockApi({ empty: true });
    const project = api.addProject('p\u{2069}\u{202E}q');
    api.addRun(project.id, { input: { kind: 'folder', path: '/tmp/a\u{2069}\u{202E}fdp.exe' } });
    const { el } = await open(project.id, { api });
    expect(text(el.querySelector('h1 bdi'))).toBe('p\u{FFFD}\u{202E}q');
    const bdis = all(el, '#runs-title ~ ul bdi').map((bdi) => bdi.textContent);
    expect(bdis).toContain('/tmp/a\u{FFFD}\u{202E}fdp.exe');
    for (const bdi of [...bdis, text(el.querySelector('h1 bdi'))])
      expect(bdi).not.toContain('\u{2069}');
    for (const button of all(el, '#runs-title ~ ul [aria-label]')) {
      const label = button.getAttribute('aria-label') as string;
      expect(label).toContain('\u{2068}/tmp/a\u{FFFD}\u{202E}fdp.exe\u{2069}');
      expect(label.match(/\u{2069}/gu)).toHaveLength(1);
    }
  });

  it('shows the empty state of a project without runs and the form that starts one', async () => {
    const { el } = await open(MOONLIT);
    expect(rows(el)).toHaveLength(0);
    expect(text(el.querySelector('h3'))).toBe(en.runs.empty.title);
    expect(field(el)).not.toBeNull();
    expect(el.querySelector('#run-kind')).not.toBeNull();
  });

  it('shows why the project could not load and loads it again on Try again', async () => {
    const api = new MockApi();
    api.forceNext('getProject', '404', 'projectNotFound');
    const { el, fixture } = await open(STARFALL, { api });
    expect(text(el.querySelector('[role="alert"]'))).toContain(en.projects.page.failed);
    expect(text(el.querySelector('[role="alert"]'))).toContain(en.errors.project.not_found);
    (withText(el, 'button', en.common.retry) as HTMLButtonElement).click();
    await idle(fixture);
    expect(text(el.querySelector('h1'))).toBe('Starfall');
  });

  it('shows why the runs could not load and loads them again on Try again', async () => {
    const api = new MockApi();
    api.forceNext('listRuns', '500', 'internal');
    const { el, fixture } = await open(STARFALL, { api });
    expect(text(el.querySelector('#runs-title ~ app-failure-alert'))).toContain(
      en.runs.list.failed,
    );
    (
      withText(el, '#runs-title ~ app-failure-alert button', en.common.retry) as HTMLButtonElement
    ).click();
    await idle(fixture);
    expect(rows(el)).toHaveLength(3);
  });

  it('reads the other project when the route changes, without keeping the first one on screen', async () => {
    const { el, fixture } = await open(STARFALL);
    fixture.componentRef.setInput('projectId', MOONLIT);
    await idle(fixture);
    expect(text(el.querySelector('h1'))).toBe('Moonlit Courier');
    expect(rows(el)).toHaveLength(0);
  });

  it('pages the runs by 20', async () => {
    const api = new MockApi({ empty: true });
    const project = api.addProject('Big');
    for (let index = 0; index < 25; index++) api.addRun(project.id);
    const { el, fixture, harness } = await open(project.id, { api });
    expect(rows(el)).toHaveLength(20);
    (withText(el, 'button', en.common.pager.next) as HTMLButtonElement).click();
    await idle(fixture);
    expect(rows(el)).toHaveLength(5);
    expect(harness.seen.some((request) => request.url.includes('offset=20'))).toBe(true);
  });

  it('follows the language', async () => {
    const { el, fixture } = await open();
    await TestBed.inject(I18nService).activate('pt-BR', false);
    await settle(fixture);
    expect(text(el.querySelector('#runs-title'))).toBe(ptBR.runs.list.heading);
    expect(text(rows(el)[0])).toContain(ptBR.runs.status.failed);
    expect(text(rows(el)[1])).toContain(ptBR.runs.status.completed);
  });
});

describe('ProjectPage start a run', () => {
  it('sends the path without the quotes a file manager adds, shows the run and keeps asking until it ends', async () => {
    const { el, fixture, harness } = await open(MOONLIT);
    // The live region holds one message at a time and the 5 ms poll may replace it before the assertion
    // runs, so record every announcement instead of reading the region at an arbitrary moment (F12).
    const announced: string[] = [];
    const announcer = TestBed.inject(Announcer);
    const announce = announcer.announce.bind(announcer);
    vi.spyOn(announcer, 'announce').mockImplementation((message, owner) => {
      announced.push(message);
      announce(message, owner);
    });
    typeInto(field(el), '  "/home/dev/builds/aurora 1.0"  ');
    pick(el.querySelector('#run-kind') as HTMLSelectElement, 'folder');
    await settle(fixture);
    submit(form(el));
    await idle(fixture);
    expect(JSON.parse(lastPost(harness.api)?.body ?? '{}')).toEqual({
      input: { kind: 'folder', path: '/home/dev/builds/aurora 1.0' },
    });
    expect(field(el).value).toBe('');
    expect(announced[0]).toBe(en.runs.start.done);
    expect(rows(el)).toHaveLength(1);
    expect(text(el.querySelector('header'))).toContain('1 run');

    // The mock moves the run one step each time it is read: the page keeps reading until it has ended.
    await until(fixture, () => text(rows(el)[0]).includes(en.runs.status.completed));
    expect(text(rows(el)[0])).toContain('/home/dev/builds/aurora 1.0');
    await until(fixture, () =>
      announced.some((message) => message.includes(en.runs.status.completed)),
    );
    expect(announced.at(-1)).toContain(en.runs.status.completed);
    expect(announcer.message()).toContain(en.runs.status.completed);
    const reads = harness.api.requests.length;
    await new Promise<void>((resolve) => setTimeout(resolve, 40));
    expect(harness.api.requests.length).toBe(reads);
  });

  it('shows the phase of a run that is in progress', async () => {
    const api = new MockApi();
    const run = api.addRun(MOONLIT, {
      status: 'running',
      phase: 'ingesting',
      input: { kind: 'zip', path: '/home/dev/a.zip' },
      finishedAt: null,
    });
    api.autoAdvance = false;
    const { el } = await open(MOONLIT, { api });
    const item = rows(el)[0];
    expect(text(item)).toContain(en.runs.status.running);
    expect(text(item)).toContain(en.runs.phase.ingesting);
    expect(text(item)).toContain(en.runs.input_kind.zip);
    // Only a finished run can be deleted; a running one has no remove button.
    expect(withText(item, 'button', en.common.delete)).toBeUndefined();
    expect(withText(item, 'button', en.runs.item.cancel)).toBeUndefined();
    expect(run.status).toBe('running');
  });

  it('sends a zip when the kind is zip', async () => {
    const { el, fixture, harness } = await open(MOONLIT);
    pick(el.querySelector('#run-kind') as HTMLSelectElement, 'zip');
    typeInto(field(el), "'/home/dev/builds/aurora.zip'");
    await settle(fixture);
    submit(form(el));
    await idle(fixture);
    expect(JSON.parse(lastPost(harness.api)?.body ?? '{}')).toEqual({
      input: { kind: 'zip', path: '/home/dev/builds/aurora.zip' },
    });
  });

  it('refuses an empty path without a request and focuses the field', async () => {
    const { el, fixture, harness } = await open(MOONLIT);
    const before = harness.api.requests.length;
    typeInto(field(el), ' "" ');
    submit(form(el));
    await settle(fixture);
    expect(harness.api.requests).toHaveLength(before);
    expect(text(el.querySelector('#run-path-error'))).toBe(en.violations.validation.empty);
    expect(field(el).getAttribute('aria-invalid')).toBe('true');
    expect(field(el).getAttribute('aria-describedby')).toContain('run-path-error');
    expect(document.activeElement).toBe(field(el));
  });

  it('shows the violation of a path that is not absolute next to the field, in both languages', async () => {
    const { el, fixture } = await open(MOONLIT);
    typeInto(field(el), 'builds/aurora');
    submit(form(el));
    await idle(fixture);
    expect(text(el.querySelector('#run-path-error'))).toBe(en.violations.validation.invalid_path);
    expect(el.querySelector('form app-failure-alert')).toBeNull();
    await TestBed.inject(I18nService).activate('pt-BR', false);
    await settle(fixture);
    expect(text(el.querySelector('#run-path-error'))).toBe(ptBR.violations.validation.invalid_path);
  });

  it.each([
    ['/nowhere', 'not_found', en.errors.input.not_found],
    ['/locked', 'not_readable', en.errors.input.not_readable],
    ['/home/dev/file.txt', 'kind_mismatch', 'The path is a file, which does not match'],
    ['/home/dev/bad.zip', 'archive_unreadable', en.errors.input.archive_unreadable],
  ])(
    'shows the 422 of %s (input.%s) translated and starts nothing',
    async (path, code, message) => {
      const api = new MockApi();
      api.fileSystem = {
        '/locked': 'unreadable',
        '/home/dev/file.txt': 'file',
        '/home/dev/bad.zip': 'bad_zip',
      };
      const { el, fixture } = await open(MOONLIT, { api });
      // kind_mismatch needs a folder asked for a file; archive_unreadable a zip asked for a bad zip.
      pick(
        el.querySelector('#run-kind') as HTMLSelectElement,
        code === 'archive_unreadable' ? 'zip' : 'folder',
      );
      typeInto(field(el), path);
      await settle(fixture);
      submit(form(el));
      await idle(fixture);
      const alert = el.querySelector('form [role="alert"]');
      expect(text(alert)).toContain(en.runs.start.failed);
      expect(text(alert)).toContain(message);
      expect(rows(el)).toHaveLength(0);
    },
  );

  it('shows the failure of the request when it is not about the path', async () => {
    const api = new MockApi();
    api.forceNext('startRun', '404', 'projectNotFound');
    const { el, fixture } = await open(MOONLIT, { api });
    typeInto(field(el), '/home/dev/builds/aurora');
    submit(form(el));
    await idle(fixture);
    expect(text(el.querySelector('form [role="alert"]'))).toContain(en.errors.project.not_found);
  });

  it('does not send twice while the first request is out', async () => {
    const { el, fixture, harness } = await open(MOONLIT);
    typeInto(field(el), '/home/dev/builds/aurora');
    submit(form(el));
    submit(form(el));
    await idle(fixture);
    expect(harness.api.requests.filter((request) => request.method === 'POST')).toHaveLength(1);
  });

  it('goes back to the first page of runs when a run starts on another page', async () => {
    const api = new MockApi({ empty: true });
    const project = api.addProject('Big');
    for (let index = 0; index < 22; index++) api.addRun(project.id);
    const { el, fixture } = await open(project.id, { api });
    (withText(el, 'button', en.common.pager.next) as HTMLButtonElement).click();
    await idle(fixture);
    expect(rows(el)).toHaveLength(2);
    typeInto(field(el), '/home/dev/builds/aurora');
    submit(form(el));
    await idle(fixture);
    expect(rows(el)).toHaveLength(20);
    expect(text(el.querySelector('app-pager p'))).toBe('1 to 20 of 23');
  });
});

describe('ProjectPage cancel and delete', () => {
  const queued = (api: MockApi, projectId = MOONLIT) => {
    api.autoAdvance = false;
    return api.addRun(projectId, {
      status: 'queued',
      engine: null,
      startedAt: null,
      finishedAt: null,
      modules: [],
      input: { kind: 'folder', path: '/home/dev/queued' },
    });
  };
  const dialog = (el: HTMLElement) => el.querySelector('app-confirm-dialog') as HTMLElement | null;

  it('cancels a queued run without asking: deleting it is how a queued run is cancelled', async () => {
    const api = new MockApi();
    const run = queued(api);
    const { el, fixture } = await open(MOONLIT, { api });
    const button = withText(rows(el)[0], 'button', en.runs.item.cancel) as HTMLButtonElement;
    expect(button.getAttribute('aria-label')).toContain('/home/dev/queued');
    button.focus();
    button.click();
    await idle(fixture);
    expect(api.run(run.id)).toBeUndefined();
    expect(rows(el)).toHaveLength(0);
    expect(TestBed.inject(Announcer).message()).toBe(en.runs.cancel.done);
    // The button went away with the run: the focus is on the heading of the list, not lost to the document.
    expect(document.activeElement).toBe(el.querySelector('#runs-title'));
  });

  it('asks before it deletes a finished run, and Cancel keeps it', async () => {
    const { el, fixture, harness } = await open();
    const finished = rows(el)[0];
    (withText(finished, 'button', en.common.delete) as HTMLButtonElement).click();
    await settle(fixture);
    expect(text(dialog(el))).toContain('/home/dev/builds/starfall-0.3.3');
    (withText(dialog(el) as HTMLElement, 'button', en.common.cancel) as HTMLButtonElement).click();
    await settle(fixture);
    expect(dialog(el)).toBeNull();
    expect(harness.api.requests.some((request) => request.method === 'DELETE')).toBe(false);
    expect(rows(el)).toHaveLength(3);
  });

  it('deletes a finished run after the confirmation and updates the counters of the project', async () => {
    document.body.insertAdjacentHTML('afterbegin', '<main id="main" tabindex="-1"></main>');
    const { el, fixture, harness } = await open();
    (withText(rows(el)[0], 'button', en.common.delete) as HTMLButtonElement).click();
    await settle(fixture);
    (withText(dialog(el) as HTMLElement, 'button', en.common.delete) as HTMLButtonElement).click();
    await idle(fixture);
    expect(dialog(el)).toBeNull();
    expect(rows(el)).toHaveLength(2);
    expect(text(el.querySelector('header'))).toContain('2 runs');
    expect(harness.api.project(STARFALL)?.runCount).toBe(2);
    expect(TestBed.inject(Announcer).message()).toBe(en.runs.delete.done);
    // The row and the dialog are gone: the focus is on the main region (the browser test proves it with a real modal dialog).
    expect(document.activeElement?.id).toBe('main');
  });

  it('shows the 409 of a run that started in the meantime and shows the run as it is', async () => {
    const api = new MockApi();
    api.forceNext('deleteRun', '409', 'runInProgress');
    const { el, fixture } = await open(STARFALL, { api });
    (withText(rows(el)[0], 'button', en.common.delete) as HTMLButtonElement).click();
    await settle(fixture);
    (withText(dialog(el) as HTMLElement, 'button', en.common.delete) as HTMLButtonElement).click();
    await idle(fixture);
    expect(text(el.querySelector('#runs-title ~ app-failure-alert'))).toContain(
      en.runs.remove.failed,
    );
    expect(text(el.querySelector('#runs-title ~ app-failure-alert'))).toContain(
      en.errors.run.in_progress,
    );
    expect(rows(el)).toHaveLength(3);
  });

  it('counts a run that is already gone as removed', async () => {
    const api = new MockApi();
    const run = queued(api);
    api.forceNext('deleteRun', '404', 'runNotFound');
    const { el, fixture } = await open(MOONLIT, { api });
    (withText(rows(el)[0], 'button', en.runs.item.cancel) as HTMLButtonElement).click();
    await idle(fixture);
    expect(el.querySelector('[role="alert"]')).toBeNull();
    expect(TestBed.inject(Announcer).message()).toBe(en.runs.cancel.done);
    expect(api.run(run.id)).toBeDefined();
  });
});

describe('ProjectPage polling interval', () => {
  it('asks again after the default interval of one second, not after a value that only the tests set', async () => {
    const api = new MockApi();
    api.autoAdvance = false;
    api.addRun(MOONLIT, { status: 'running', phase: 'ingesting', finishedAt: null, modules: [] });
    const timeout = vi.spyOn(globalThis, 'setTimeout');
    const { fixture } = await renderComponent(ProjectPage, {
      api,
      inputs: { projectId: MOONLIT },
      providers: [provideRouter([])],
    });
    await idle(fixture);
    expect(timeout.mock.calls.some(([, delay]) => delay === 1000)).toBe(true);
    fixture.destroy();
  });
});

describe('ProjectPage regression: polling-after-destroy', () => {
  it('asks for nothing once the page is destroyed, not even when the answer that was on its way arrives later', async () => {
    const api = new MockApi();
    api.autoAdvance = false;
    api.addRun(MOONLIT, {
      status: 'running',
      phase: 'ingesting',
      finishedAt: null,
      modules: [],
    });
    const gate = createGate(api);
    const { fixture, harness } = await open(MOONLIT, { api, apiFetch: gate.apiFetch });
    gate.hold((request) => new URL(request.url).pathname.endsWith('/runs'));
    await until(fixture, () => gate.waiting() > 0);

    fixture.destroy();
    const sent = harness.seen.length;
    gate.release();
    await sleep(60);
    expect(harness.seen.length).toBe(sent);
  });

  it('does not start the runs list again from a start or a delete that finishes after the page is gone', async () => {
    const api = new MockApi();
    api.autoAdvance = false;
    const run = api.addRun(MOONLIT, {
      status: 'queued',
      engine: null,
      startedAt: null,
      finishedAt: null,
      modules: [],
      input: { kind: 'folder', path: '/home/dev/queued' },
    });
    const gate = createGate(api);
    const { el, fixture, harness } = await open(MOONLIT, { api, apiFetch: gate.apiFetch });
    gate.hold((request) => request.method === 'DELETE');
    (withText(rows(el)[0], 'button', en.runs.item.cancel) as HTMLButtonElement).click();
    await until(fixture, () => gate.waiting() > 0);

    fixture.destroy();
    const sent = harness.seen.length;
    gate.release();
    await sleep(60);
    expect(harness.seen.length).toBe(sent);
    expect(api.run(run.id)).toBeUndefined();
  });
});

describe('ProjectPage with the desktop shell', () => {
  it('asks nothing before the shell says the backend is ready, then loads, and reloads after a restart', async () => {
    const desktop = createFakeDesktop();
    const { el, fixture, harness } = await open(STARFALL, { desktop });
    expect(harness.seen).toHaveLength(0);
    expect(text(el.querySelector('[role="status"]'))).toContain(en.common.loading);

    desktop.emitStatus({ state: 'ready' });
    await idle(fixture);
    expect(text(el.querySelector('h1'))).toBe('Starfall');
    expect(rows(el)).toHaveLength(3);

    desktop.emitStatus({ state: 'restarting', attempt: 1 });
    await idle(fixture);
    expect(el.querySelector('h1')).toBeNull();
    const before = harness.seen.length;
    desktop.emitStatus({ state: 'ready' });
    await idle(fixture);
    expect(harness.seen.length).toBeGreaterThan(before);
    expect(rows(el)).toHaveLength(3);
  });
});

describe('ProjectPage regression: label-content-name-mismatch', () => {
  it.each(['en', 'pt-BR'])(
    'the accessible name of each button and link of a run contains its visible text in %s',
    async (tag) => {
      const api = new MockApi();
      api.autoAdvance = false;
      api.addRun(MOONLIT, {
        status: 'queued',
        engine: null,
        startedAt: null,
        finishedAt: null,
        modules: [],
      });
      api.addRun(MOONLIT);
      const { el, fixture } = await open(MOONLIT, { api });
      await TestBed.inject(I18nService).activate(tag, false);
      await settle(fixture);
      expect(
        all(el, '#runs-title ~ ul button[aria-label], #runs-title ~ ul a[aria-label]'),
      ).toHaveLength(4);
      expect(labelsMissingVisibleText(el)).toEqual([]);
    },
  );
});

describe('ProjectPage system choosers (F3, docs/desktop.md 4.1, 4.2 and 8.5)', () => {
  async function openDesktop(desktop = createFakeDesktop()) {
    const rendered = await open(STARFALL, { desktop });
    desktop.emitStatus({ state: 'ready' });
    await idle(rendered.fixture);
    return { ...rendered, desktop };
  }
  const chooser = (el: HTMLElement, label: string) =>
    withText(el, 'button[type="button"]', label) as HTMLButtonElement | undefined;

  it('shows no chooser in a plain browser, and nothing else changes', async () => {
    const { el } = await open();
    expect(chooser(el, en.runs.start.choose_folder)).toBeUndefined();
    expect(chooser(el, en.runs.start.choose_file)).toBeUndefined();
    expect(el.querySelector('#run-pick-hint')).toBeNull();
    expect(field(el)).not.toBeNull();
  });

  it('shows no chooser when the shell is older and has none', async () => {
    const old = createFakeDesktop();
    Reflect.deleteProperty(old, 'pickFile');
    const { el } = await openDesktop(old);
    expect(chooser(el, en.runs.start.choose_folder)).toBeUndefined();
  });

  it('shows both choosers with their hint, and opens none before a click', async () => {
    const { el, desktop } = await openDesktop();
    expect(chooser(el, en.runs.start.choose_folder)).toBeDefined();
    expect(chooser(el, en.runs.start.choose_file)).toBeDefined();
    expect(text(el.querySelector('#run-pick-hint'))).toBe(en.runs.start.picker_hint);
    expect(desktop.pickFolder).not.toHaveBeenCalled();
    expect(desktop.pickFile).not.toHaveBeenCalled();
  });

  it('puts the chosen folder in the field as a folder, focuses it, and leaves it editable and unchecked', async () => {
    const { el, fixture, desktop, harness } = await openDesktop();
    pick(el.querySelector('#run-kind') as HTMLSelectElement, 'zip');
    await settle(fixture);
    chooser(el, en.runs.start.choose_folder)?.click();
    await idle(fixture);
    expect(desktop.pickFolder).toHaveBeenCalledTimes(1);
    expect((el.querySelector('#run-kind') as HTMLSelectElement).value).toBe('folder');
    expect(field(el).value).toBe('/home/dev/builds/chosen');
    expect(document.activeElement).toBe(field(el));
    expect(el.querySelector('#run-path-error')).toBeNull();
    // Nothing was asked of the backend about the path: it is judged when the run starts.
    expect(harness.api.requests.filter((request) => request.method === 'POST')).toHaveLength(0);
    typeInto(field(el), '/home/dev/builds/other');
    await idle(fixture);
    expect(field(el).value).toBe('/home/dev/builds/other');
  });

  it('puts the chosen zip in the field as a zip and starts the run with it only on submit', async () => {
    const { el, fixture, desktop, harness } = await openDesktop();
    chooser(el, en.runs.start.choose_file)?.click();
    await idle(fixture);
    expect(desktop.pickFile).toHaveBeenCalledTimes(1);
    expect((el.querySelector('#run-kind') as HTMLSelectElement).value).toBe('zip');
    expect(field(el).value).toBe('/home/dev/builds/chosen.zip');
    submit(form(el));
    await idle(fixture);
    expect(JSON.parse(lastPost(harness.api)?.body ?? '{}')).toEqual({
      input: { kind: 'zip', path: '/home/dev/builds/chosen.zip' },
    });
  });

  it('does not change the field when the user cancels, and shows no error', async () => {
    const { el, fixture, desktop } = await openDesktop();
    typeInto(field(el), '/home/dev/keep');
    desktop.pickFolder.mockResolvedValueOnce(null);
    chooser(el, en.runs.start.choose_folder)?.click();
    await idle(fixture);
    expect(field(el).value).toBe('/home/dev/keep');
    expect(el.querySelector('#run-pick-error')).toBeNull();
  });

  it.each([
    ['desktop.busy', en.client_errors.desktop_busy],
    ['desktop.not_applicable', en.client_errors.desktop_not_applicable],
    ['desktop.dialog_failed', en.client_errors.desktop_dialog_failed],
  ])('shows the text of %s as an alert and keeps the field', async (code, expected) => {
    const { el, fixture, desktop } = await openDesktop();
    typeInto(field(el), '/home/dev/keep');
    desktop.pickFile.mockRejectedValueOnce(new Error(code));
    chooser(el, en.runs.start.choose_file)?.click();
    await idle(fixture);
    const alert = el.querySelector('#run-pick-error') as HTMLElement;
    expect(alert.getAttribute('role')).toBe('alert');
    expect(text(alert)).toBe(expected);
    expect(field(el).value).toBe('/home/dev/keep');
    // The next try clears the old problem.
    chooser(el, en.runs.start.choose_file)?.click();
    await idle(fixture);
    expect(el.querySelector('#run-pick-error')).toBeNull();
  });

  it('refuses a second chooser while one is open, and disables the buttons meanwhile', async () => {
    const { el, fixture, desktop } = await openDesktop();
    let close: (path: string | null) => void = () => undefined;
    desktop.pickFolder.mockReturnValueOnce(
      new Promise<string | null>((resolve) => {
        close = resolve;
      }),
    );
    chooser(el, en.runs.start.choose_folder)?.click();
    await settle(fixture);
    expect(chooser(el, en.runs.start.choose_file)?.disabled).toBe(true);
    chooser(el, en.runs.start.choose_folder)?.click();
    expect(desktop.pickFolder).toHaveBeenCalledTimes(1);
    close('/home/dev/builds/late');
    await idle(fixture);
    expect(field(el).value).toBe('/home/dev/builds/late');
    expect(chooser(el, en.runs.start.choose_file)?.disabled).toBe(false);
  });

  it('ignores the answer of a chooser that closes after the page was left', async () => {
    const { el, fixture, desktop } = await openDesktop();
    let close: (path: string | null) => void = () => undefined;
    desktop.pickFile.mockReturnValueOnce(
      new Promise<string | null>((resolve) => {
        close = resolve;
      }),
    );
    chooser(el, en.runs.start.choose_file)?.click();
    await settle(fixture);
    fixture.destroy();
    close('/home/dev/builds/late.zip');
    await flush();
    expect(desktop.pickFile).toHaveBeenCalledTimes(1);
  });

  it('writes the choosers in Portuguese', async () => {
    const { el, fixture } = await openDesktop(createFakeDesktop());
    await TestBed.inject(I18nService).activate('pt-BR', false);
    await settle(fixture);
    expect(chooser(el, ptBR.runs.start.choose_folder)).toBeDefined();
    expect(chooser(el, ptBR.runs.start.choose_file)).toBeDefined();
  });
});

describe('ProjectPage choosers in the keyboard order and the descriptions (F3 review)', () => {
  async function openDesktop() {
    const desktop = createFakeDesktop();
    const rendered = await open(STARFALL, { desktop });
    desktop.emitStatus({ state: 'ready' });
    await idle(rendered.fixture);
    return { ...rendered, desktop };
  }

  it('puts the choosers between the field and the Start button (after the module choice) in the tab order', async () => {
    const { el } = await openDesktop();
    const order = all(el, 'form input, form button').map((control) => text(control) || control.id);
    expect(order).toEqual([
      'run-module-audio_cues',
      'run-module-build_integrity',
      'run-module-input_sequence',
      'run-module-layout_stress',
      'run-module-performance_budget',
      'run-module-session_stability',
      'run-module-ui_contrast',
      'run-path',
      en.runs.start.choose_folder,
      en.runs.start.choose_file,
      en.runs.start.submit,
    ]);
  });

  it('describes the field with the hint of the choosers, and with the rejection while it is shown', async () => {
    const { el, fixture, desktop } = await openDesktop();
    expect(field(el).getAttribute('aria-describedby')).toBe('run-path-hint run-pick-hint');
    desktop.pickFolder.mockRejectedValueOnce(new Error('desktop.busy'));
    (withText(el, 'button', en.runs.start.choose_folder) as HTMLButtonElement).click();
    await idle(fixture);
    expect(field(el).getAttribute('aria-describedby')).toBe(
      'run-path-hint run-pick-hint run-pick-error',
    );
    expect(el.querySelector('#run-pick-error')).not.toBeNull();
  });

  it('clears the rejection when the user edits the field', async () => {
    const { el, fixture, desktop } = await openDesktop();
    desktop.pickFile.mockRejectedValueOnce(new Error('desktop.dialog_failed'));
    (withText(el, 'button', en.runs.start.choose_file) as HTMLButtonElement).click();
    await idle(fixture);
    expect(el.querySelector('#run-pick-error')).not.toBeNull();
    typeInto(field(el), '/home/dev/typed');
    await idle(fixture);
    expect(el.querySelector('#run-pick-error')).toBeNull();
    expect(field(el).getAttribute('aria-describedby')).toBe('run-path-hint run-pick-hint');
  });

  it('describes the field with its hint only in a plain browser', async () => {
    const { el } = await open();
    expect(field(el).getAttribute('aria-describedby')).toBe('run-path-hint');
  });
});
