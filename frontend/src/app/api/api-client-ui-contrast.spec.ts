import { TestBed } from '@angular/core/testing';
import { describe, expect, it } from 'vitest';
import { configureHarness } from '../../testing/harness';
import {
  brokenExports,
  completeExports,
  mixedExports,
  structureOnly,
} from '../../testing/ui-contrast-fixtures';
import { ApiClient } from './api-client';

/** The client of the UI Contrast result (REST 0.7.0, `getModuleResult`): what the panel reads is checked. */
describe('ApiClient UI Contrast result (API 0.7.0)', () => {
  type Doc = Record<string, any>;
  const unreadable = { ok: false, failure: { source: 'client', code: 'unreadable_response' } };

  const setup = (document: unknown) => {
    const h = configureHarness();
    const project = h.api.addProject('Aurora');
    const run = h.api.addRun(project.id, {});
    h.api.setModuleResult(run.id, 'ui_contrast', document, 'ui_contrast.summary/1');
    return { h, run, api: TestBed.inject(ApiClient) };
  };
  const broken = (change: (document: Doc) => void): unknown => {
    const document = structuredClone(brokenExports()) as unknown as Doc;
    change(document);
    return document;
  };
  const entry = (document: Doc) => document['exports'][0];
  const item = (document: Doc) => entry(document).items[0];

  it.each([
    ['with the statistics of the rules', brokenExports()],
    ['as the first task writes it, every statistic null', structureOnly()],
    ['the complete sample', completeExports()],
    ['the mixed result, whose nulls and empty lists are all documented', mixedExports()],
  ])('reads the result %s', async (_name, document) => {
    const { run, api } = setup(document);
    expect(await api.getModuleResult(run.id, 'ui_contrast')).toMatchObject({
      ok: true,
      data: { schema: 'ui_contrast.summary/1' },
    });
  });

  it.each<[string, unknown]>([
    ['without the totals', { exports: [] }],
    ['with an export list that is not a list', { ...brokenExports(), exports: {} }],
    ['with a total that is not whole', broken((d) => (d['exportsTotal'] = 1.5))],
    ['with an analyzed count that is null', broken((d) => (d['exportsAnalyzed'] = null))],
    ['with thresholds that are not a record', broken((d) => (d['thresholds'] = 5))],
    ['with a threshold that is missing', broken((d) => delete d['thresholds'].textHundredths)],
    ['with a level that is a number', broken((d) => (d['thresholds'].level = 1))],
    ['with an export path that is a number', broken((d) => (entry(d).path = 1))],
    ['with a state that is a number', broken((d) => (entry(d).state = 1))],
    ['with labels that are not a record', broken((d) => (entry(d).export = 'x'))],
    ['with a label that is a number', broken((d) => (entry(d).export.name = 7))],
    ['with a count that is a string', broken((d) => (entry(d).screens = '3'))],
    ['with a failing count that is a string', broken((d) => (entry(d).failingText = 'x'))],
    ['with collapsing that is a list', broken((d) => (entry(d).collapsing = []))],
    [
      'with a collapsing mode that is missing',
      broken((d) => delete entry(d).collapsing.tritanopia),
    ],
    ['with a worst ratio that is a string', broken((d) => (entry(d).worstRatioHundredths = 'x'))],
    ['with an omitted count that is a string', broken((d) => (entry(d).itemsOmitted = 'x'))],
    ['with screens that are not a list', broken((d) => (entry(d).screenList = {}))],
    ['with a screen id that is a number', broken((d) => (entry(d).screenList[0].id = 1))],
    ['with a screen count that is a string', broken((d) => (entry(d).screenList[0].failing = 'x'))],
    ['with items that are not a list', broken((d) => (entry(d).items = {}))],
    ['with an item id that is a number', broken((d) => (item(d).id = 1))],
    ['with an item kind this build does not know', broken((d) => (item(d).kind = 'image'))],
    ['with a size class that is a number', broken((d) => (item(d).sizeClass = 1))],
    ['with a colour that is not #rrggbb', broken((d) => (item(d).fg = 'red'))],
    ['with a colour that could carry markup', broken((d) => (item(d).bg = '#000000;x'))],
    ['with a colour in capitals', broken((d) => (item(d).bg = '#FF0000'))],
    ['with a ratio that is a string', broken((d) => (item(d).ratioHundredths = '4.07'))],
    ['with a requirement that is null', broken((d) => (item(d).requiredHundredths = null))],
    ['with passes that is not a boolean', broken((d) => (item(d).passes = 'yes'))],
    ['with a simulation that is missing', broken((d) => delete item(d).simulated)],
    [
      'with a mode of the simulation that is missing',
      broken((d) => delete item(d).simulated.tritanopia),
    ],
    [
      'with a simulated colour that is wrong',
      broken((d) => (item(d).simulated.protanopia.fg = 'x')),
    ],
    [
      'with a simulated ratio that is a string',
      broken((d) => (item(d).simulated.protanopia.ratioHundredths = 'x')),
    ],
    [
      'with collapses that is not a boolean',
      broken((d) => (item(d).simulated.protanopia.collapses = 1)),
    ],
  ])(
    'answers a result %s as an unreadable answer, never as a broken template',
    async (_name, document) => {
      const { run, api } = setup(document);
      expect(await api.getModuleResult(run.id, 'ui_contrast')).toMatchObject(unreadable);
    },
  );
});
