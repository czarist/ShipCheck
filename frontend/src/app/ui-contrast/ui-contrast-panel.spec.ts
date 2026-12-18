import { TestBed } from '@angular/core/testing';
import { afterEach, describe, expect, it } from 'vitest';
import en from '../../locales/en.json';
import ptBR from '../../locales/pt-BR.json';
import { createFakeDesktop, renderComponent, settle } from '../../testing/harness';
import { MockApi } from '../../testing/mock-api';
import { all, idle, text, until, withText } from '../../testing/page-helpers';
import {
  brokenExports,
  completeExports,
  mixedExports,
  structureOnly,
} from '../../testing/ui-contrast-fixtures';
import { I18nService } from '../i18n/i18n.service';
import { UiContrastPanel } from './ui-contrast-panel';

afterEach(() => {
  document.body.innerHTML = '';
});

interface Setup {
  readonly schema?: string;
  readonly hasResult?: boolean;
  readonly desktop?: ReturnType<typeof createFakeDesktop>;
}

async function open(document: unknown = brokenExports(), setup: Setup = {}) {
  const api = new MockApi({ empty: true });
  const project = api.addProject('Aurora');
  const run = api.addRun(project.id, {});
  api.setModuleResult(run.id, 'ui_contrast', document, setup.schema ?? 'ui_contrast.summary/1');
  const rendered = await renderComponent(UiContrastPanel, {
    api,
    ...(setup.desktop ? { desktop: setup.desktop } : {}),
    inputs: {
      runId: run.id,
      row: { moduleId: 'ui_contrast', hasResult: setup.hasResult ?? true },
    },
  });
  await idle(rendered.fixture);
  return { ...rendered, api, run, project };
}

const card = (el: ParentNode, index: number) =>
  el.querySelector(`li[data-item="${index}"]`) as HTMLElement;
const part = (root: ParentNode, name: string) => text(root.querySelector(`[data-part="${name}"]`));
const vision = (root: ParentNode, name: string) =>
  root.querySelector(`li[data-vision="${name}"]`) as HTMLElement;

describe('UiContrastPanel with what the rules write (ui-broken)', () => {
  it('shows the totals, the level in force with its three requirements and, for the export, its state, labels and counts', async () => {
    const { el } = await open();
    expect(text(el.querySelector('h2'))).toBe(en.ui_contrast.heading);
    expect(text(el.querySelector('#ui-contrast-scope-note'))).toBe(en.ui_contrast.scope_note);
    expect(text(el.querySelector('#ui-contrast-found'))).toBe('1');
    expect(text(el.querySelector('#ui-contrast-analyzed'))).toBe('1');
    expect(el.querySelector('#ui-contrast-not-analyzed')).toBeNull();
    expect(part(el, 'level')).toBe('AA');
    expect(part(el, 'required-text')).toBe('4.5:1');
    expect(part(el, 'required-large')).toBe('3:1');
    expect(part(el, 'required-component')).toBe('3:1');
    const entry = el.querySelector('li[data-export="0"]') as HTMLElement;
    expect(text(entry.querySelector('h4'))).toBe('screens.ui-contrast.json');
    expect(text(entry.querySelector('[data-state]'))).toContain(en.ui_contrast.state.ok);
    expect(text(entry.querySelector('dl'))).toContain('Menu, HUD and settings');
    expect(text(entry.querySelector('dl'))).toContain('Engine' + en.ui_contrast.export.not_given);
    expect(part(entry, 'screens')).toBe('3');
    expect(part(entry, 'text-elements')).toBe('6');
    expect(part(entry, 'component-elements')).toBe('3');
    expect(part(entry, 'exempt-elements')).toBe('1');
    expect(part(entry, 'failing-text')).toBe('3');
    expect(part(entry, 'failing-component')).toBe('1');
    expect(part(entry, 'collapsing-protanopia')).toBe('2');
    expect(part(entry, 'collapsing-deuteranopia')).toBe('0');
    expect(part(entry, 'worst-ratio')).toBe('1.57:1');
  });

  it('lists the screens of the export, the failing ones first as the document orders them', async () => {
    const { el } = await open();
    const rows = all(el, 'tr[data-screen]').map((row) => text(row));
    expect(rows[0]).toBe('main_menu 4 2 0');
    expect(rows).toHaveLength(brokenExports().exports[0]?.screenList?.length ?? -1);
    expect(el.querySelector('[data-part="screens-omitted"]')).toBeNull();
  });

  it('writes a card for each element with the ratio beside the requirement and the result in words, not in colour alone', async () => {
    const { el } = await open();
    const first = card(el, 0);
    expect(text(first.querySelector('h6'))).toBe(
      'Element \u2068error_text\u2069 on screen \u2068main_menu\u2069',
    );
    expect(part(first, 'item-kind')).toBe(en.ui_contrast.item.kind_text);
    expect(part(first, 'item-size-class')).toBe(en.values.size_class.normal);
    expect(part(first, 'item-ratio')).toBe('4.07:1');
    expect(part(first, 'item-required')).toBe('4.5:1');
    expect(part(first, 'item-result')).toBe(en.ui_contrast.item.fail);
    expect(first.querySelector('[data-part="item-result"] .fa-circle-xmark')).not.toBeNull();
    const second = card(el, 1);
    expect(part(second, 'item-result')).toBe(en.ui_contrast.item.pass);
    expect(second.querySelector('[data-part="item-result"] .fa-circle-check')).not.toBeNull();
    const component = all(el, 'li[data-item]').find(
      (one) => part(one, 'item-kind') === en.ui_contrast.item.kind_component,
    ) as HTMLElement;
    expect(component.querySelector('[data-part="item-size-class"]')).toBeNull();
  });

  it('paints the four colour pairs from the colours of the document and writes them as text: the simulation is never recomputed', async () => {
    const { el } = await open();
    const danger = all(el, 'li[data-item]').find((one) =>
      text(one.querySelector('h6')).includes('danger_label'),
    ) as HTMLElement;
    const normal = vision(danger, 'normal');
    expect(text(normal)).toContain(en.ui_contrast.item.vision_normal);
    expect(text(normal)).toContain('Foreground #ff0000, background #000000');
    expect(normal.querySelector('[data-part="swatch"]')?.getAttribute('data-fg')).toBe('#ff0000');
    const protan = vision(danger, 'protanopia');
    expect(text(protan)).toContain(en.values.vision_mode.protanopia);
    expect(text(protan)).toContain('Foreground #6d5f00, background #000000');
    expect(text(protan)).toContain('3.28:1');
    expect(protan.querySelector('rect')?.getAttribute('fill')).toBe('#000000');
    expect(protan.querySelector('[data-collapses="true"]')).not.toBeNull();
    expect(text(protan.querySelector('[data-collapses]'))).toBe(en.ui_contrast.item.collapses);
    const deuter = vision(danger, 'deuteranopia');
    expect(text(deuter.querySelector('[data-collapses]'))).toBe(en.ui_contrast.item.holds);
    expect(all(danger, 'svg[aria-hidden="true"]')).toHaveLength(4);
  });

  it('draws a component as an outline in its foreground colour and a text as a sample in it', async () => {
    const { el } = await open();
    const component = all(el, 'li[data-item]').find(
      (one) => part(one, 'item-kind') === en.ui_contrast.item.kind_component,
    ) as HTMLElement;
    expect(component.querySelector('svg text')).toBeNull();
    expect(component.querySelector('svg rect[stroke]')?.getAttribute('stroke')).toBe('#e0e0e0');
    expect(card(el, 0).querySelector('svg text')?.getAttribute('fill')).toBe('#ff0000');
  });

  it('asks the backend for the findings of the module on the button', async () => {
    const { el, fixture } = await open();
    let asked = 0;
    fixture.componentInstance.showFindings.subscribe(() => (asked += 1));
    (withText(el, 'button', en.ui_contrast.show_findings) as HTMLButtonElement).click();
    expect(asked).toBe(1);
  });

  it('writes the limits of a run from the constants of the document, in the note', async () => {
    const { el } = await open();
    expect(el.textContent).toContain('at most 4 exports');
    expect(el.textContent).toContain('at most 8 screens and 12 elements of each');
  });

  it('writes the numbers and the words in the language of the page, which changes at run time', async () => {
    const { el, fixture } = await open();
    await TestBed.inject(I18nService).activate('pt-BR', false);
    await settle(fixture);
    expect(text(el.querySelector('h2'))).toBe(ptBR.ui_contrast.heading);
    expect(part(el, 'required-text')).toBe('4,5:1');
    expect(part(card(el, 0), 'item-ratio')).toBe('4,07:1');
    expect(text(vision(card(el, 0), 'protanopia'))).toContain(ptBR.values.vision_mode.protanopia);
  });
});

describe('UiContrastPanel with the result before the rules (every statistic null)', () => {
  it('says "not judged" for each number and never 0, and describes no screen or element', async () => {
    const { el } = await open(structureOnly());
    expect(el.querySelector('#ui-contrast-thresholds')).toBeNull();
    expect(text(el.querySelector('#ui-contrast-thresholds-not-judged'))).toBe(
      en.ui_contrast.thresholds.not_judged,
    );
    const entry = el.querySelector('li[data-export="0"]') as HTMLElement;
    for (const name of [
      'failing-text',
      'failing-component',
      'collapsing-protanopia',
      'collapsing-deuteranopia',
      'collapsing-tritanopia',
      'worst-ratio',
    ])
      expect(part(entry, name), name).toBe(en.ui_contrast.not_judged);
    expect(part(entry, 'screens')).toBe('3');
    expect(text(entry.querySelector('[data-part="export-not-judged"]'))).toBe(
      en.ui_contrast.export.not_judged,
    );
    expect(entry.querySelector('li[data-item]')).toBeNull();
    expect(entry.querySelector('tr[data-screen]')).toBeNull();
  });
});

describe('UiContrastPanel with a run that has every state', () => {
  it('shows the exports left out of the run, an empty and an invalid export, and the lists that leave elements out', async () => {
    const { el } = await open(mixedExports());
    expect(text(el.querySelector('#ui-contrast-found'))).toBe('6');
    expect(text(el.querySelector('#ui-contrast-analyzed'))).toBe('4');
    expect(text(el.querySelector('#ui-contrast-not-analyzed'))).toContain('Only 4 of 6');
    const states = all(el, 'li[data-export] [data-state]').map((one) =>
      one.getAttribute('data-state'),
    );
    expect(states).toEqual(['ok', 'empty', 'invalid', 'ok']);
    const empty = el.querySelector('li[data-export="1"]') as HTMLElement;
    expect(text(empty)).toContain(en.ui_contrast.export.empty_note);
    expect(part(empty, 'failing-text')).toBe('0');
    expect(part(empty, 'worst-ratio')).toBe(en.ui_contrast.export.worst_none);
    const invalid = el.querySelector('li[data-export="2"]') as HTMLElement;
    expect(text(invalid)).toContain(en.ui_contrast.export.invalid_note);
    expect(invalid.querySelector('dl')).toBeNull();
    const hostile = el.querySelector('li[data-export="0"]') as HTMLElement;
    expect(text(hostile.querySelector('[data-part="screens-omitted"]'))).toBe(
      '2 more screens are not listed here.',
    );
    expect(text(hostile.querySelector('[data-part="items-omitted"]'))).toBe(
      '8 more elements are not listed here; the elements with a problem come first.',
    );
  });

  it('shows text from the export as plain text in a bidi isolate, never as markup', async () => {
    const { el } = await open(mixedExports());
    const hostile = el.querySelector('li[data-export="0"]') as HTMLElement;
    expect(hostile.querySelector('b')).toBeNull();
    expect(text(hostile.querySelector('dl'))).toContain('<b>x</b>');
    expect(hostile.querySelectorAll('bdi').length).toBeGreaterThan(2);
    expect(hostile.querySelector('h4 bdi')).not.toBeNull();
    const title = text(hostile.querySelector('li[data-item] h6'));
    expect(title).toContain('\uFFFD');
    expect(title).not.toContain('\u2066');
  });

  it('says when no export was found', async () => {
    const { el } = await open({
      exportsTotal: 1,
      exportsAnalyzed: 1,
      thresholds: null,
      exports: [],
    });
    expect(text(el.querySelector('#ui-contrast-none'))).toBe(en.ui_contrast.none);
  });

  it('shows the stricter level and what it requires', async () => {
    const strict = await open(completeExports());
    expect(part(strict.el, 'level')).toBe('AAA');
    expect(part(strict.el, 'required-text')).toBe('7:1');
    expect(part(strict.el, 'worst-ratio')).toBe('21:1');
    expect(part(strict.el, 'item-result')).toBe(en.ui_contrast.item.pass);
  });

  it('shows a failed element with the label of an unknown state and a size class it does not know as they are', async () => {
    const document = brokenExports();
    (document.exports[0] as { state: string }).state = 'half';
    const { el } = await open(document);
    expect(text(el.querySelector('[data-state="half"]'))).toContain(en.ui_contrast.state.unknown);
  });
});

describe('UiContrastPanel loading and failing', () => {
  it('leaves the section out when the module has no result, without asking for one', async () => {
    const { el, api } = await open(brokenExports(), { hasResult: false });
    expect(el.querySelector('section')).toBeNull();
    expect(api.requests.filter((request) => request.path.endsWith('/result'))).toHaveLength(0);
  });

  it('leaves the section out for a result of a schema this build does not know', async () => {
    const { el } = await open(brokenExports(), { schema: 'ui_contrast.summary/2' });
    expect(el.querySelector('section')).toBeNull();
  });

  it('shows why the result could not be loaded and loads it again on Try again', async () => {
    const api = new MockApi({ empty: true });
    const project = api.addProject('Aurora');
    const run = api.addRun(project.id, {});
    api.setModuleResult(run.id, 'ui_contrast', brokenExports(), 'ui_contrast.summary/1');
    api.forceNext('getModuleResult', '404', 'moduleRunNotFound');
    const { el, fixture } = await renderComponent(UiContrastPanel, {
      api,
      inputs: { runId: run.id, row: { moduleId: 'ui_contrast', hasResult: true } },
    });
    await idle(fixture);
    expect(text(el.querySelector('[role="alert"]'))).toContain(en.ui_contrast.failed);
    (withText(el, 'button', en.common.retry) as HTMLButtonElement).click();
    await idle(fixture);
    expect(el.querySelector('[role="alert"]')).toBeNull();
    expect(text(el.querySelector('#ui-contrast-found'))).toBe('1');
  });

  it('shows an answer of the wrong shape as an unreadable answer, never as a broken template', async () => {
    const wrong = brokenExports() as unknown as { exports: { items: { fg: unknown }[] }[] };
    wrong.exports[0]!.items[0]!.fg = 'url(javascript:alert(1))';
    const { el } = await open(wrong);
    expect(el.querySelector('li[data-export]')).toBeNull();
    expect(text(el.querySelector('[role="alert"]'))).toContain(
      en.client_errors.unreadable_response,
    );
  });

  it('reads the result of another run when the run changes, and nothing is left of the first', async () => {
    const { el, fixture, api, project } = await open(brokenExports());
    const second = api.addRun(project.id, {});
    api.setModuleResult(second.id, 'ui_contrast', mixedExports(), 'ui_contrast.summary/1');
    fixture.componentRef.setInput('runId', second.id);
    await until(fixture, () => text(el.querySelector('#ui-contrast-found')) === '6');
    expect(all(el, 'li[data-export]')).toHaveLength(4);
  });

  it('asks nothing before the shell says the backend is ready and forgets the result while it restarts', async () => {
    const desktop = createFakeDesktop();
    const { el, fixture, api } = await open(brokenExports(), { desktop });
    expect(api.requests).toHaveLength(0);
    expect(text(el.querySelector('[role="status"]'))).toContain(en.common.loading);
    desktop.emitStatus({ state: 'ready' } as never);
    await idle(fixture);
    expect(text(el.querySelector('#ui-contrast-found'))).toBe('1');
    desktop.emitStatus({ state: 'restarting', attempt: 1 } as never);
    await idle(fixture);
    expect(el.querySelector('#ui-contrast-found')).toBeNull();
    desktop.emitStatus({ state: 'ready' } as never);
    await idle(fixture);
    expect(text(el.querySelector('#ui-contrast-found'))).toBe('1');
  });
});
