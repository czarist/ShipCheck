import { TestBed } from '@angular/core/testing';
import { describe, expect, it } from 'vitest';
import { configureHarness } from '../../testing/harness';
import {
  brokenPlaytest,
  mixedPlaytest,
  structureOnly,
} from '../../testing/performance-budget-fixtures';
import { ApiClient } from './api-client';

/** The client of the Performance Budget result (REST 0.5.0, `getModuleResult`): what the panel reads is checked. */
describe('ApiClient Performance Budget result (API 0.5.0)', () => {
  type Doc = Record<string, any>;
  const unreadable = { ok: false, failure: { source: 'client', code: 'unreadable_response' } };

  const setup = (document: unknown) => {
    const h = configureHarness();
    const project = h.api.addProject('Aurora');
    const run = h.api.addRun(project.id, {});
    h.api.setModuleResult(run.id, 'performance_budget', document, 'performance_budget.summary/1');
    return { h, run, api: TestBed.inject(ApiClient) };
  };
  /** A copy of the mixed result in which `change` has put one member of the document in a wrong type. */
  const broken = (change: (document: Doc) => void): unknown => {
    const document = structuredClone(mixedPlaytest()) as unknown as Doc;
    change(document);
    return document;
  };
  const entry = (document: Doc) => document['captures'][0];
  const scene = (document: Doc) => entry(document).scenes[0];

  it('reads the result with the statistics of the rules', async () => {
    const { run, api } = setup(brokenPlaytest());
    expect(await api.getModuleResult(run.id, 'performance_budget')).toMatchObject({
      ok: true,
      data: {
        schema: 'performance_budget.summary/1',
        document: { capturesTotal: 1, thresholds: { minFps: 30 } },
      },
    });
  });

  it('reads the result as the first task writes it, with every statistic null', async () => {
    const { run, api } = setup(structureOnly());
    expect(await api.getModuleResult(run.id, 'performance_budget')).toMatchObject({
      ok: true,
      data: { document: { thresholds: null } },
    });
  });

  it('accepts the mixed result, whose nulls are all documented', async () => {
    const { run, api } = setup(mixedPlaytest());
    expect(await api.getModuleResult(run.id, 'performance_budget')).toMatchObject({ ok: true });
  });

  it.each<[string, unknown]>([
    ['without the totals', { captures: [] }],
    ['with a capture list that is not a list', { ...brokenPlaytest(), captures: {} }],
    ['with a total that is not whole', broken((d) => (d['capturesTotal'] = 1.5))],
    ['with an analyzed count that is null', broken((d) => (d['capturesAnalyzed'] = null))],
    ['with thresholds that are not a record', broken((d) => (d['thresholds'] = 5))],
    ['with a threshold that is missing', broken((d) => delete d['thresholds'].spikeMs)],
    ['with a capture path that is a number', broken((d) => (entry(d).path = 1))],
    ['with a state that is a number', broken((d) => (entry(d).state = 1))],
    ['with labels that are not a record', broken((d) => (entry(d).capture = 'x'))],
    ['with a label that is a number', broken((d) => (entry(d).capture.name = 7))],
    ['with metrics that are not text', broken((d) => (entry(d).metrics = [1]))],
    ['with a frame count that is a string', broken((d) => (entry(d).frames = '9'))],
    ['with scenes omitted that are missing', broken((d) => delete entry(d).scenesOmitted)],
    ['with scenes that are not a list', broken((d) => (entry(d).scenes = {}))],
    ['with a scene id that is a number', broken((d) => (scene(d).id = 1))],
    ['with a visit count that is null', broken((d) => (scene(d).visits = null))],
    ['with a budget that is a string', broken((d) => (scene(d).budget = 'x'))],
    ['with a budget member that is not whole', broken((d) => (scene(d).budget.minFps = 1.5))],
    ['with a frame time that has a string', broken((d) => (scene(d).frameTimeUs.p95 = '1'))],
    ['with low-FPS stretches that are not a record', broken((d) => (scene(d).lowFps = 1))],
    ['with a low-FPS count that is missing', broken((d) => delete scene(d).lowFps.runs)],
    ['with spans that are not pairs', broken((d) => (scene(d).lowFps.spans = [[1]]))],
    ['with spans that are not a list', broken((d) => (scene(d).lowFps.spans = 1))],
    ['with spikes that lack their count', broken((d) => (scene(d).spikes = {}))],
    ['with a worst spike that is a string', broken((d) => (scene(d).spikes.worstMs = '1'))],
    ['with draw calls that have a string', broken((d) => (scene(d).drawCalls.peak = '1'))],
    ['with a memory that has no peak', broken((d) => (scene(d).memory = {}))],
    ['with a memory growth that is a string', broken((d) => (scene(d).memory.endBytes = 'x'))],
    ['with gaps that have a string', broken((d) => (scene(d).gaps = { count: 'x' }))],
    ['with a strip that is a list', broken((d) => (scene(d).strip = []))],
    ['with a strip of the wrong length', broken((d) => (scene(d).strip.maxUs = [1, 2]))],
    ['with a strip value that is a string', broken((d) => (scene(d).strip.avgUs[0] = 'x'))],
  ])(
    'answers a result %s as an unreadable answer, never as a broken template',
    async (_name, document) => {
      const { run, api } = setup(document);
      expect(await api.getModuleResult(run.id, 'performance_budget')).toMatchObject(unreadable);
    },
  );
});
