import { TestBed } from '@angular/core/testing';
import { afterEach, describe, expect, it, vi } from 'vitest';
import en from '../../locales/en.json';
import ptBR from '../../locales/pt-BR.json';
import { API_EXAMPLES } from '../../testing/generated/api-examples';
import { type RenderOptions, renderComponent, settle } from '../../testing/harness';
import { MockApi } from '../../testing/mock-api';
import { all, idle, text, withText } from '../../testing/page-helpers';
import { I18nService } from '../i18n/i18n.service';
import { formatBytes } from '../shared/bytes.pipe';
import { BuildIntegrityPanel, FILE_STATUSES } from './build-integrity-panel';

afterEach(() => {
  vi.restoreAllMocks();
  document.body.innerHTML = '';
});

type Doc = (typeof API_EXAMPLES.getModuleResult)['200']['brokenBuild']['document'];
const example = (name: 'brokenBuild' | 'invalidManifest' | 'noManifest'): Doc =>
  structuredClone(API_EXAMPLES.getModuleResult['200'][name].document) as Doc;

/** A finished run whose module `build_integrity` put this document. */
function runWith(document: unknown, schema?: string) {
  const api = new MockApi({ empty: true });
  const project = api.addProject('Aurora');
  const run = api.addRun(project.id, {});
  api.setModuleResult(run.id, 'build_integrity', document, schema);
  return { api, run };
}

async function open(
  document: unknown,
  inputs: Record<string, unknown> = {},
  options: RenderOptions = {},
  schema?: string,
) {
  const { api, run } = runWith(document, schema);
  const rendered = await renderComponent(BuildIntegrityPanel, {
    api,
    ...options,
    inputs: {
      runId: run.id,
      row: { moduleId: 'build_integrity', hasResult: true },
      ...inputs,
    },
  });
  await idle(rendered.fixture);
  return { ...rendered, api, run };
}

const status = (
  el: HTMLElement,
  name: string,
  scope = '#integrity-status-title ~ ul',
): HTMLElement => el.querySelector(`${scope} > li[data-status="${name}"]`) as HTMLElement;

describe('BuildIntegrityPanel with a manifest that was read', () => {
  it('shows the state, the build, the totals and the count of files per status with a bar each', async () => {
    const { el } = await open(example('brokenBuild'));
    expect(text(el.querySelector('#integrity-title'))).toBe(en.integrity.heading);
    expect(text(el.querySelector('#integrity-state'))).toBe(en.integrity.manifest_state.ok);
    expect(el.querySelector('#integrity-note')).toBeNull();
    const build = text(el.querySelector('#integrity-build-title')?.parentElement);
    for (const part of ['shipcheck.manifest.json', 'Starfall', '0.3.1', 'windows-x64'])
      expect(build).toContain(part);
    expect(text(el.querySelector('#integrity-expected'))).toBe('7');
    expect(text(el.querySelector('#integrity-unexpected'))).toBe('1');
    expect(text(el.querySelector('#integrity-broken'))).toBe('2');
    expect(text(el.querySelector('#integrity-hashed'))).toBe(formatBytes(119, 'en'));
    // Every one of the eight statuses is listed, also those that only a later task fills (hash, unverified).
    expect(all(el, '#integrity-status-title ~ ul > li')).toHaveLength(FILE_STATUSES.length);
    expect(text(status(el, 'ok'))).toContain(en.integrity.status.ok);
    expect(text(status(el, 'ok'))).toContain('2 of 7');
    expect(text(status(el, 'hash_mismatch'))).toContain(en.integrity.status.hash_mismatch);
    expect(text(status(el, 'unverified'))).toContain('0 of 7');
    expect(text(status(el, 'optional_missing'))).toContain(en.integrity.status.optional_missing);
    const okBar = status(el, 'ok').querySelector('[style]') as HTMLElement;
    expect(Number.parseFloat(okBar.style.width)).toBeCloseTo((2 * 100) / 7, 3);
    expect(okBar.className).toContain('bg-accent');
    expect((status(el, 'missing').querySelector('[style]') as HTMLElement).className).toContain(
      'bg-danger',
    );
    // The bars are decoration: the counts in the text say the same.
    expect(all(el, '#integrity-status-title ~ ul [aria-hidden="true"]').length).toBe(
      FILE_STATUSES.length,
    );
  });

  it('shows each group with the statuses it has files in', async () => {
    const { el } = await open(example('brokenBuild'));
    const group = el.querySelector('[data-group="audio"]') as HTMLElement;
    expect(text(group.querySelector('bdi'))).toBe('audio');
    expect(text(group)).toContain('2 expected files');
    const shown = all(group, 'li[data-status]').map((item) => item.getAttribute('data-status'));
    expect(shown).toEqual(['missing', 'case_mismatch']);
    expect(text(group.querySelector('li[data-status="missing"]'))).toContain('1 of 2');
    expect(text(group)).not.toContain(en.integrity.groups.empty);
  });

  it('says plainly that the view has no table of every expected file, and offers the findings', async () => {
    const { el, fixture } = await open(example('brokenBuild'));
    expect(text(el)).toContain(en.integrity.limit_note);
    const shown: string[] = [];
    fixture.componentInstance.showFindings.subscribe(() => shown.push('asked'));
    (withText(el, 'button', en.integrity.show_findings) as HTMLButtonElement).click();
    expect(shown).toEqual(['asked']);
  });

  it('does not show a zero for the unlisted files when the manifest did not ask for them', async () => {
    const document = example('brokenBuild');
    Object.assign(document, { unexpectedChecked: false, unexpected: 0 });
    const { el } = await open(document);
    expect(text(el.querySelector('#integrity-unexpected'))).toBe(
      en.integrity.totals.unexpected_not_checked,
    );
  });

  it('marks a list of findings that is not complete, and only then', async () => {
    const plain = await open(example('brokenBuild'));
    expect(plain.el.querySelector('#integrity-truncated')).toBeNull();
    document.body.innerHTML = '';
    TestBed.resetTestingModule();
    const cut = await open(example('brokenBuild'), { findingsTruncated: true });
    expect(text(cut.el.querySelector('#integrity-truncated'))).toBe(en.integrity.truncated);
  });

  it('writes the group with a count of zero and a group with files only in "ok"', async () => {
    const document = example('brokenBuild');
    const zero = Object.fromEntries(
      FILE_STATUSES.map((name) => [name, 0]),
    ) as unknown as typeof document.statuses;
    Object.assign(document, {
      groups: [
        { id: 'default', expected: 0, statuses: zero },
        { id: 'ui', expected: 3, statuses: { ...zero, ok: 3 } },
      ],
    });
    const { el } = await open(document);
    expect(text(el.querySelector('[data-group="default"]'))).toContain(en.integrity.groups.empty);
    const ui = el.querySelector('[data-group="ui"]') as HTMLElement;
    expect(all(ui, 'li[data-status]').map((li) => li.getAttribute('data-status'))).toEqual(['ok']);
    expect(text(ui)).toContain('3 of 3');
  });

  it('keeps the text of the build as plain text in a bidi isolate, never as markup', async () => {
    const document = example('brokenBuild');
    Object.assign(document.manifest as object, {
      path: 'dir\u{202E}/shipcheck.manifest.json',
      build: { name: '<img src=x onerror=alert(1)>', version: null, platform: 'win\u{2066}x' },
    });
    const { el } = await open(document);
    expect(el.querySelector('img')).toBeNull();
    expect(text(el)).toContain('<img src=x onerror=alert(1)>');
    expect(text(el)).not.toContain('\u{2066}');
    expect(all(el, 'bdi').some((bdi) => text(bdi).includes('\u{202E}'))).toBe(true);
    expect(text(el.querySelector('#integrity-build-title')?.parentElement)).toContain(
      en.integrity.build.unknown,
    );
  });

  it('renders in Portuguese when the language changes, without asking again', async () => {
    const { el, fixture, api } = await open(example('brokenBuild'));
    const asked = api.requests.length;
    await TestBed.inject(I18nService).activate('pt-BR', false);
    await settle(fixture);
    expect(text(el.querySelector('#integrity-title'))).toBe(ptBR.integrity.heading);
    expect(text(el.querySelector('#integrity-state'))).toBe(ptBR.integrity.manifest_state.ok);
    expect(text(status(el, 'ok'))).toContain(ptBR.integrity.status.ok);
    expect(text(status(el, 'ok'))).toContain('2 de 7');
    expect(api.requests).toHaveLength(asked);
  });
});

describe('BuildIntegrityPanel without a usable manifest', () => {
  it('says that an invalid manifest was not compared, with the unknown fields marked as not available', async () => {
    const { el } = await open(example('invalidManifest'));
    expect(text(el.querySelector('#integrity-state'))).toBe(en.integrity.manifest_state.invalid);
    expect(text(el.querySelector('#integrity-note'))).toBe(en.integrity.note.invalid);
    const build = text(el.querySelector('#integrity-build-title')?.parentElement);
    expect(build).toContain('shipcheck.manifest.json');
    expect(build.split(en.integrity.build.unknown)).toHaveLength(5); // format version, name, version, platform
    expect(el.querySelector('#integrity-totals-title')).toBeNull();
    expect(el.querySelector('#integrity-status-title')).toBeNull();
    expect(el.querySelector('#integrity-groups-title')).toBeNull();
  });

  it('says that a build without a manifest was not compared, and has no build section', async () => {
    const { el } = await open(example('noManifest'));
    expect(text(el.querySelector('#integrity-state'))).toBe(en.integrity.manifest_state.missing);
    expect(text(el.querySelector('#integrity-note'))).toBe(en.integrity.note.missing);
    expect(el.querySelector('#integrity-build-title')).toBeNull();
    expect(el.querySelector('#integrity-totals-title')).toBeNull();
  });

  it('says that more than one manifest was found', async () => {
    const document = example('noManifest');
    Object.assign(document, { manifestState: 'ambiguous' });
    const { el } = await open(document);
    expect(text(el.querySelector('#integrity-state'))).toBe(en.integrity.manifest_state.ambiguous);
    expect(text(el.querySelector('#integrity-note'))).toBe(en.integrity.note.ambiguous);
  });

  it('shows a state that this version does not know as a generic text, and the totals only when the manifest was read', async () => {
    const document = example('brokenBuild');
    Object.assign(document, { manifestState: 'quarantined' });
    const { el } = await open(document);
    expect(text(el.querySelector('#integrity-state'))).toBe(en.integrity.manifest_state.unknown);
    expect(el.querySelector('#integrity-note')).toBeNull();
    expect(el.querySelector('#integrity-totals-title')).toBeNull();
  });
});

describe('BuildIntegrityPanel loading', () => {
  it('shows nothing, not even the heading, for a result of a schema that this version does not know', async () => {
    const { el } = await open({ whatever: true }, {}, {}, 'build_integrity.summary/2');
    expect(el.querySelector('section')).toBeNull();
    expect(el.textContent?.trim()).toBe('');
  });

  it('shows nothing for a module row without a result and asks nothing', async () => {
    const { el, api } = await open(example('brokenBuild'), {
      row: { moduleId: 'build_integrity', hasResult: false },
    });
    expect(el.querySelector('section')).toBeNull();
    expect(api.requests.some((request) => request.path.endsWith('/result'))).toBe(false);
  });

  it('shows the failure with a retry, and loads again on Try again', async () => {
    const { api, run } = runWith(example('brokenBuild'));
    api.forceNext('getModuleResult', '409', 'moduleRunInProgress');
    const { el, fixture } = await renderComponent(BuildIntegrityPanel, {
      api,
      inputs: { runId: run.id, row: { moduleId: 'build_integrity', hasResult: true } },
    });
    await idle(fixture);
    expect(text(el.querySelector('app-failure-alert'))).toContain(en.integrity.failed);
    expect(text(el.querySelector('app-failure-alert'))).toContain(en.errors.module_run.in_progress);
    (withText(el, 'button', en.common.retry) as HTMLButtonElement).click();
    await idle(fixture);
    expect(el.querySelector('app-failure-alert')).toBeNull();
    expect(text(el.querySelector('#integrity-state'))).toBe(en.integrity.manifest_state.ok);
  });

  it('shows the 404 of a backend that has no such result as a failure, never as a crash', async () => {
    const { api, run } = runWith(example('brokenBuild'));
    api.forceNext('getModuleResult', '404', 'moduleRunNotFound');
    const { el, fixture } = await renderComponent(BuildIntegrityPanel, {
      api,
      inputs: { runId: run.id, row: { moduleId: 'build_integrity', hasResult: true } },
    });
    await idle(fixture);
    expect(text(el.querySelector('app-failure-alert'))).toContain(en.errors.module_run.not_found);
  });
});

describe('BuildIntegrityPanel scope and the mark of an unknown cut (F3 review)', () => {
  it('says in every state that it checks the build against its own manifest and is not a tamper or malware check', async () => {
    const states = [example('brokenBuild'), example('invalidManifest'), example('noManifest')];
    const first = await open(states[0]);
    expect(text(first.el.querySelector('#integrity-scope-note'))).toBe(en.integrity.scope_note);
    document.body.innerHTML = '';
    TestBed.resetTestingModule();
    const second = await open(states[1]);
    expect(text(second.el.querySelector('#integrity-scope-note'))).toBe(en.integrity.scope_note);
    document.body.innerHTML = '';
    TestBed.resetTestingModule();
    const third = await open(states[2]);
    expect(text(third.el.querySelector('#integrity-scope-note'))).toBe(en.integrity.scope_note);
  });

  it('says that it could not check whether the list of findings is complete, and not that it is cut', async () => {
    const { el } = await open(example('brokenBuild'), { findingsTruncated: 'unknown' });
    expect(text(el.querySelector('#integrity-truncated-unknown'))).toBe(
      en.integrity.truncated_unknown,
    );
    expect(el.querySelector('#integrity-truncated')).toBeNull();
  });
});
