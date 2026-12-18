import { TestBed } from '@angular/core/testing';
import { describe, expect, it } from 'vitest';
import { configureHarness } from '../../testing/harness';
import {
  brokenExports,
  completeExports,
  mixedExports,
  structureOnly,
} from '../../testing/layout-stress-fixtures';
import { ApiClient } from './api-client';

/** The client of the Layout Stress result (REST 0.8.0, `getModuleResult`): what the panel reads is checked. */
describe('ApiClient Layout Stress result (API 0.8.0)', () => {
  type Doc = Record<string, any>;
  const unreadable = { ok: false, failure: { source: 'client', code: 'unreadable_response' } };

  const setup = (document: unknown) => {
    const h = configureHarness();
    const project = h.api.addProject('Aurora');
    const run = h.api.addRun(project.id, {});
    h.api.setModuleResult(run.id, 'layout_stress', document, 'layout_stress.summary/1');
    return { h, run, api: TestBed.inject(ApiClient) };
  };
  const broken = (change: (document: Doc) => void): unknown => {
    const document = structuredClone(brokenExports()) as unknown as Doc;
    change(document);
    return document;
  };
  const entry = (document: Doc) => document['exports'][0];
  const layout = (document: Doc) => entry(document).layouts[0];
  const item = (document: Doc) => layout(document).items[0];

  it.each([
    ['with the statistics of the rules', brokenExports()],
    ['as the first task writes it, every statistic null', structureOnly()],
    ['the complete sample', completeExports()],
    ['the mixed result, whose nulls and empty lists are all documented', mixedExports()],
  ])('reads the result %s', async (_name, document) => {
    const { run, api } = setup(document);
    expect(await api.getModuleResult(run.id, 'layout_stress')).toMatchObject({
      ok: true,
      data: { schema: 'layout_stress.summary/1' },
    });
  });

  it.each<[string, unknown]>([
    ['without the totals', { exports: [] }],
    ['with an export list that is not a list', { ...brokenExports(), exports: {} }],
    ['with a total that is not whole', broken((d) => (d['exportsTotal'] = 1.5))],
    ['with an analyzed count that is null', broken((d) => (d['exportsAnalyzed'] = null))],
    ['with thresholds that are not a record', broken((d) => (d['thresholds'] = 5))],
    ['with a threshold that is missing', broken((d) => delete d['thresholds'].minTargetPx)],
    ['with a level that is a number', broken((d) => (d['thresholds'].level = 1))],
    ['with an export path that is a number', broken((d) => (entry(d).path = 1))],
    ['with a state that is a number', broken((d) => (entry(d).state = 1))],
    ['with labels that are not a record', broken((d) => (entry(d).export = 'x'))],
    ['with a label that is a number', broken((d) => (entry(d).export.name = 7))],
    ['with a count that is a string', broken((d) => (entry(d).layoutsTotal = '4'))],
    ['with a failing count that is a string', broken((d) => (entry(d).failingElements = 'x'))],
    ['with an omitted count that is a string', broken((d) => (entry(d).layoutsOmitted = 'x'))],
    ['with byRule that is a list', broken((d) => (entry(d).byRule = []))],
    ['with a rule count that is missing', broken((d) => delete entry(d).byRule.covered)],
    ['with a rule count that is a string', broken((d) => (entry(d).byRule.tooSmall = 'x'))],
    ['with layouts that are not a list', broken((d) => (entry(d).layouts = {}))],
    ['with a screen id that is a number', broken((d) => (layout(d).screenId = 1))],
    ['with a width that is a string', broken((d) => (layout(d).width = '3440'))],
    ['with a safe area that is not a record', broken((d) => (layout(d).safeArea = 3))],
    ['with a safe area member that is missing', broken((d) => delete layout(d).safeArea.w)],
    ['with items that are not a list', broken((d) => (layout(d).items = {}))],
    ['with an item id that is a number', broken((d) => (item(d).id = 1))],
    ['with an item kind this build does not know', broken((d) => (item(d).kind = 'decor'))],
    ['with interactive that is not a boolean', broken((d) => (item(d).interactive = 'yes'))],
    ['with a box member that is a string', broken((d) => (item(d).x = '1'))],
    ['with issue bits that are null', broken((d) => (item(d).issueBits = null))],
  ])(
    'answers a result %s as an unreadable answer, never as a broken template',
    async (_name, document) => {
      const { run, api } = setup(document);
      expect(await api.getModuleResult(run.id, 'layout_stress')).toMatchObject(unreadable);
    },
  );
});
