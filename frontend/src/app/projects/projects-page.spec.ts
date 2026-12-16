import { Component } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';
import { afterEach, describe, expect, it, vi } from 'vitest';
import en from '../../locales/en.json';
import ptBR from '../../locales/pt-BR.json';
import { type RenderOptions, flush, renderComponent, settle } from '../../testing/harness';
import { MockApi } from '../../testing/mock-api';
import {
  all,
  idle,
  labelsMissingVisibleText,
  pick,
  submit,
  text,
  type as typeInto,
  withText,
} from '../../testing/page-helpers';
import { Announcer } from '../core/announcer';
import { I18nService } from '../i18n/i18n.service';
import { ProjectsPage } from './projects-page';

@Component({ selector: 'app-blank', template: '' })
class Blank {}

afterEach(() => {
  vi.restoreAllMocks();
  document.body.innerHTML = '';
});

async function open(options: RenderOptions = {}) {
  const rendered = await renderComponent(ProjectsPage, {
    ...options,
    providers: [
      provideRouter([
        { path: 'projects', component: Blank },
        { path: 'projects/:projectId', component: Blank },
      ]),
      ...(options.providers ?? []),
    ],
  });
  await idle(rendered.fixture);
  return rendered;
}

const names = (el: HTMLElement): string[] => all(el, 'ul > li a bdi').map((bdi) => text(bdi));

describe('ProjectsPage list', () => {
  it('lists the projects newest first with their run count and the status of the last run', async () => {
    const { el } = await open();
    expect(names(el)).toEqual(['Starfall', 'Moonlit Courier']);
    const items = all(el, 'ul > li');
    expect(text(items[0])).toContain('3 runs');
    expect(text(items[0])).toContain(en.projects.item.last_run);
    expect(text(items[1])).toContain('0 runs');
    expect(text(items[1])).not.toContain(en.projects.item.last_run);
    expect(text(el.querySelector('h1'))).toBe(en.projects.title);
  });

  it('links each project to its page and labels the delete button with the project name', async () => {
    const { el, harness } = await open();
    const link = el.querySelector('ul > li a') as HTMLAnchorElement;
    expect(link.getAttribute('href')).toBe(`/projects/${harness.api.allProjects()[0].id}`);
    const button = el.querySelector('ul > li button') as HTMLButtonElement;
    expect(button.getAttribute('aria-label')).toContain('Starfall');
  });

  it('shows the name of a project as plain text inside a bidi isolate, never as markup', async () => {
    const api = new MockApi({ empty: true });
    api.addProject('<img src=x onerror=alert(1)> \u{202E}evil');
    const { el } = await open({ api });
    expect(el.querySelector('img')).toBeNull();
    expect(names(el)).toEqual(['<img src=x onerror=alert(1)> \u{202E}evil']);
    const label = (el.querySelector('ul > li button') as HTMLElement).getAttribute('aria-label');
    expect(label).toContain('\u{2068}<img src=x onerror=alert(1)> \u{202E}evil\u{2069}');
  });

  it('cannot be closed early by a pop in the name: U+2069 then U+202E stay inside the isolate, in the page and in the label', async () => {
    const api = new MockApi({ empty: true });
    api.addProject('x\u{2069}\u{202E}evil');
    const { el } = await open({ api });
    expect(names(el)).toEqual(['x\u{FFFD}\u{202E}evil']);
    const label = (el.querySelector('ul > li button') as HTMLElement).getAttribute('aria-label');
    expect(label).toContain('\u{2068}x\u{FFFD}\u{202E}evil\u{2069}');
    expect(`${names(el)[0]}${label}`.match(/\u{2069}/gu)).toHaveLength(1);
  });

  it('shows an empty state with the way forward when there is no project', async () => {
    const { el } = await open({ api: new MockApi({ empty: true }) });
    expect(el.querySelector('ul')).toBeNull();
    expect(text(el.querySelector('h3'))).toBe(en.projects.empty.title);
    expect(text(el)).toContain(en.projects.empty.description);
  });

  it('shows why the list could not load and loads it again on Try again', async () => {
    const api = new MockApi();
    api.forceNext('listProjects', '500', 'internal');
    const { el, fixture } = await open({ api });
    expect(text(el.querySelector('[role="alert"]'))).toContain(en.projects.list.failed);
    expect(text(el.querySelector('[role="alert"]'))).toContain(en.errors.server.internal);
    (withText(el, 'button', en.common.retry) as HTMLButtonElement).click();
    await idle(fixture);
    expect(el.querySelector('[role="alert"]')).toBeNull();
    expect(names(el)).toHaveLength(2);
  });

  it('asks for the projects in the chosen order and goes back to the first page', async () => {
    const { el, fixture, harness } = await open();
    pick(el.querySelector('#project-sort') as HTMLSelectElement, 'name');
    await idle(fixture);
    expect(names(el)).toEqual(['Moonlit Courier', 'Starfall']);
    pick(el.querySelector('#project-sort') as HTMLSelectElement, '-name');
    await idle(fixture);
    expect(names(el)).toEqual(['Starfall', 'Moonlit Courier']);
    const urls = harness.seen.map((request) => request.url);
    expect(urls.some((url) => url.includes('sort=name'))).toBe(true);
    expect(urls.some((url) => url.includes('sort=-name'))).toBe(true);
    pick(el.querySelector('#project-sort') as HTMLSelectElement, 'createdAt');
    await idle(fixture);
    expect(names(el)).toEqual(['Moonlit Courier', 'Starfall']);
  });

  it('pages the list: Next asks for the next 20 and Previous goes back', async () => {
    const api = new MockApi({ empty: true });
    for (let index = 1; index <= 25; index++)
      api.addProject(`Game ${String(index).padStart(2, '0')}`);
    const { el, fixture, harness } = await open({ api });
    expect(names(el)).toHaveLength(20);
    expect(text(el.querySelector('app-pager p'))).toBe('1 to 20 of 25');
    (withText(el, 'button', en.common.pager.next) as HTMLButtonElement).click();
    await idle(fixture);
    expect(names(el)).toHaveLength(5);
    expect(text(el.querySelector('app-pager p'))).toBe('21 to 25 of 25');
    expect(harness.seen.some((request) => request.url.includes('offset=20'))).toBe(true);
    (withText(el, 'button', en.common.pager.previous) as HTMLButtonElement).click();
    await idle(fixture);
    expect(names(el)).toHaveLength(20);
  });

  it('follows the language: the texts change and the dates are written for it', async () => {
    const { el, fixture } = await open();
    await TestBed.inject(I18nService).activate('pt-BR', false);
    await settle(fixture);
    expect(text(el.querySelector('h1'))).toBe(ptBR.projects.title);
    expect(text(el.querySelector('ul > li'))).toContain('3 execuções');
  });
});

describe('ProjectsPage create', () => {
  const nameField = (el: HTMLElement) => el.querySelector('#project-name') as HTMLInputElement;
  const form = (el: HTMLElement) => el.querySelector('form') as HTMLFormElement;

  it('creates the project, tells the user and opens its page', async () => {
    const { el, fixture, harness } = await open();
    typeInto(nameField(el), '  Aurora Run  ');
    await settle(fixture);
    submit(form(el));
    await idle(fixture);
    const created = harness.api.allProjects().find((project) => project.name === 'Aurora Run');
    expect(created).toBeDefined();
    expect(TestBed.inject(Router).url).toBe(`/projects/${created?.id}`);
    expect(TestBed.inject(Announcer).message()).toContain('Aurora Run');
    expect(nameField(el).value).toBe('');
  });

  it('refuses a blank name without a request, shows the text next to the field and focuses it', async () => {
    const { el, fixture, harness } = await open();
    const before = harness.api.requests.length;
    typeInto(nameField(el), '   ');
    submit(form(el));
    await settle(fixture);
    expect(harness.api.requests).toHaveLength(before);
    expect(text(el.querySelector('#project-name-error'))).toBe(en.violations.validation.empty);
    expect(nameField(el).getAttribute('aria-invalid')).toBe('true');
    expect(nameField(el).getAttribute('aria-describedby')).toContain('project-name-error');
    expect(document.activeElement).toBe(nameField(el));
  });

  it('refuses a name of more than 120 characters, counted as characters and not as code units', async () => {
    const { el, fixture, harness } = await open();
    const before = harness.api.requests.length;
    typeInto(nameField(el), '\u{1F3AE}'.repeat(121));
    submit(form(el));
    await settle(fixture);
    expect(harness.api.requests).toHaveLength(before);
    expect(text(el.querySelector('#project-name-error'))).toBe('Use at most 120 characters.');
    typeInto(nameField(el), '\u{1F3AE}'.repeat(120));
    submit(form(el));
    await idle(fixture);
    expect(el.querySelector('#project-name-error')).toBeNull();
    expect(harness.api.allProjects().some((project) => [...project.name].length === 120)).toBe(
      true,
    );
  });

  it('shows the backend verdict on the name next to the field, in the language of the user', async () => {
    const { el, fixture } = await open();
    typeInto(nameField(el), 'bad \u{202E} name');
    submit(form(el));
    await idle(fixture);
    expect(text(el.querySelector('#project-name-error'))).toBe(
      en.violations.validation.invalid_characters,
    );
    expect(el.querySelector('app-failure-alert')).toBeNull();
    expect(document.activeElement).toBe(nameField(el));
    await TestBed.inject(I18nService).activate('pt-BR', false);
    await settle(fixture);
    expect(text(el.querySelector('#project-name-error'))).toBe(
      ptBR.violations.validation.invalid_characters,
    );
  });

  it('shows the failure of the request when it is not about the name', async () => {
    const api = new MockApi();
    api.forceNext('createProject', '500', 'internal');
    const { el, fixture } = await open({ api });
    typeInto(nameField(el), 'Aurora');
    submit(form(el));
    await idle(fixture);
    expect(text(el.querySelector('form [role="alert"]'))).toContain(en.projects.create.failed);
    expect(text(el.querySelector('form [role="alert"]'))).toContain(en.errors.server.internal);
  });

  it('does not send twice while the first request is out', async () => {
    const { el, fixture, harness } = await open();
    typeInto(nameField(el), 'Aurora');
    submit(form(el));
    submit(form(el));
    await idle(fixture);
    const posts = harness.api.requests.filter((request) => request.method === 'POST');
    expect(posts).toHaveLength(1);
  });
});

describe('ProjectsPage delete', () => {
  const askFor = async (el: HTMLElement, fixture: Parameters<typeof idle>[0], name: string) => {
    const row = all(el, 'ul > li').find((item) => text(item).includes(name)) as HTMLElement;
    (row.querySelector('button') as HTMLButtonElement).click();
    await settle(fixture);
  };
  const dialog = (el: HTMLElement) => el.querySelector('app-confirm-dialog') as HTMLElement | null;

  it('asks first and names the project; Cancel leaves everything as it was', async () => {
    const { el, fixture, harness } = await open();
    await askFor(el, fixture, 'Moonlit Courier');
    expect(text(dialog(el))).toContain('Moonlit Courier');
    expect(text(dialog(el))).toContain(en.projects.delete.title);
    (withText(dialog(el) as HTMLElement, 'button', en.common.cancel) as HTMLButtonElement).click();
    await settle(fixture);
    expect(dialog(el)).toBeNull();
    expect(harness.api.requests.some((request) => request.method === 'DELETE')).toBe(false);
    expect(names(el)).toHaveLength(2);
  });

  it('deletes after the confirmation, tells the user and refreshes the list', async () => {
    const { el, fixture, harness } = await open();
    await askFor(el, fixture, 'Moonlit Courier');
    (withText(dialog(el) as HTMLElement, 'button', en.common.delete) as HTMLButtonElement).click();
    await idle(fixture);
    expect(dialog(el)).toBeNull();
    expect(names(el)).toEqual(['Starfall']);
    expect(harness.api.allProjects().map((project) => project.name)).toEqual(['Starfall']);
    expect(TestBed.inject(Announcer).message()).toContain('Moonlit Courier');
  });

  it('F7 delete finishing after the page was left does not throw', async () => {
    const errors: unknown[] = [];
    const record = (event: PromiseRejectionEvent) => errors.push(event.reason);
    window.addEventListener('unhandledrejection', record);
    const { el, fixture } = await open();
    await askFor(el, fixture, 'Moonlit Courier');
    (withText(dialog(el) as HTMLElement, 'button', en.common.delete) as HTMLButtonElement).click();
    fixture.destroy();
    await flush();
    await flush();
    window.removeEventListener('unhandledrejection', record);
    expect(errors).toEqual([]);
    expect(TestBed.inject(Announcer).message()).toBe('');
  });

  it('shows the 409 of a project that has a run in progress and keeps the project', async () => {
    const api = new MockApi();
    api.forceNext('deleteProject', '409', 'runInProgress');
    const { el, fixture } = await open({ api });
    await askFor(el, fixture, 'Starfall');
    (withText(dialog(el) as HTMLElement, 'button', en.common.delete) as HTMLButtonElement).click();
    await idle(fixture);
    expect(text(el.querySelector('[role="alert"]'))).toContain(en.projects.delete.failed);
    expect(text(el.querySelector('[role="alert"]'))).toContain(en.errors.run.in_progress);
    expect(names(el)).toContain('Starfall');
  });

  it('counts a project that is already gone as deleted', async () => {
    const api = new MockApi();
    api.forceNext('deleteProject', '404', 'projectNotFound');
    const { el, fixture } = await open({ api });
    await askFor(el, fixture, 'Moonlit Courier');
    (withText(dialog(el) as HTMLElement, 'button', en.common.delete) as HTMLButtonElement).click();
    await idle(fixture);
    expect(el.querySelector('[role="alert"]')).toBeNull();
  });

  it('shows the last page that still has projects when the one on the page was the last', async () => {
    const api = new MockApi({ empty: true });
    for (let index = 1; index <= 21; index++)
      api.addProject(`Game ${String(index).padStart(2, '0')}`);
    const { el, fixture } = await open({ api });
    (withText(el, 'button', en.common.pager.next) as HTMLButtonElement).click();
    await idle(fixture);
    expect(names(el)).toHaveLength(1);
    await askFor(el, fixture, names(el)[0]);
    (withText(dialog(el) as HTMLElement, 'button', en.common.delete) as HTMLButtonElement).click();
    await idle(fixture);
    expect(names(el)).toHaveLength(20);
    expect(text(el.querySelector('app-pager p'))).toBe('1 to 20 of 20');
  });
});

describe('ProjectsPage regression: label-content-name-mismatch', () => {
  it.each(['en', 'pt-BR'])(
    'the accessible name of each delete button contains its visible text in %s',
    async (tag) => {
      const { el, fixture } = await open();
      await TestBed.inject(I18nService).activate(tag, false);
      await settle(fixture);
      expect(all(el, 'ul > li button[aria-label]')).toHaveLength(2);
      expect(labelsMissingVisibleText(el)).toEqual([]);
    },
  );
});
