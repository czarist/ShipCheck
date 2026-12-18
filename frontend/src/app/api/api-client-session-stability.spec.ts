import { TestBed } from '@angular/core/testing';
import { describe, expect, it } from 'vitest';
import { configureHarness } from '../../testing/harness';
import { hostileLogs, soakLogs, structureOnly } from '../../testing/session-stability-fixtures';
import { ApiClient } from './api-client';

/** The client of the Session Stability result (REST 0.9.0, `getModuleResult`): what the panel reads is checked. */
describe('ApiClient Session Stability result (API 0.9.0)', () => {
  type Doc = Record<string, any>;
  const unreadable = { ok: false, failure: { source: 'client', code: 'unreadable_response' } };

  const setup = (document: unknown) => {
    const h = configureHarness();
    const project = h.api.addProject('Aurora');
    const run = h.api.addRun(project.id, {});
    h.api.setModuleResult(run.id, 'session_stability', document, 'session_stability.summary/1');
    return { h, run, api: TestBed.inject(ApiClient) };
  };
  const soak = (change: (document: Doc) => void): unknown => {
    const document = structuredClone(soakLogs()) as unknown as Doc;
    change(document);
    return document;
  };
  const entry = (document: Doc) => document['logs'][0];
  const resource = (document: Doc) => entry(document).resources[0];

  it.each([
    ['as the first task writes it, every statistic null', structureOnly()],
    ['with what the rules write', soakLogs()],
    ['with hostile text', hostileLogs()],
  ])('reads the result %s', async (_name, document) => {
    const { run, api } = setup(document);
    expect(await api.getModuleResult(run.id, 'session_stability')).toMatchObject({
      ok: true,
      data: { schema: 'session_stability.summary/1' },
    });
  });

  it.each<[string, unknown]>([
    ['without the totals', { logs: [] }],
    ['with a log list that is not a list', { ...soakLogs(), logs: {} }],
    ['with a total that is not whole', soak((d) => (d['logsTotal'] = 1.5))],
    ['with an analyzed count that is null', soak((d) => (d['logsAnalyzed'] = null))],
    ['with thresholds that are not a record', soak((d) => (d['thresholds'] = 5))],
    [
      'with a threshold that is missing',
      soak((d) => delete d['thresholds'].maxGrowthBytesPerMinute),
    ],
    ['with a log path that is a number', soak((d) => (entry(d).path = 1))],
    ['with a state that is a number', soak((d) => (entry(d).state = 1))],
    ['with labels that are not a record', soak((d) => (entry(d).session = 'x'))],
    ['with a label that is a number', soak((d) => (entry(d).session.name = 7))],
    ['with a count that is a string', soak((d) => (entry(d).samples = '4'))],
    ['with resources that are not a list', soak((d) => (entry(d).resources = {}))],
    ['with a resource id that is a number', soak((d) => (resource(d).id = 1))],
    ['with a kind this build does not know', soak((d) => (resource(d).kind = 'disk'))],
    ['with a unit this build does not know', soak((d) => (resource(d).unit = 'bits'))],
    ['with a window count that is a string', soak((d) => (resource(d).windowSamples = 'x'))],
    ['with a rate that is a string', soak((d) => (resource(d).ratePerMinute = 'x'))],
    ['with a trend this build does not know', soak((d) => (resource(d).trend = 'soaring'))],
    ['with a series that is not a list', soak((d) => (resource(d).series = {}))],
    ['with a series of the wrong length', soak((d) => (resource(d).series = [1, 2, 3]))],
    ['with a series value that is a string', soak((d) => (resource(d).series[3] = 'x'))],
  ])(
    'answers a result %s as an unreadable answer, never as a broken template',
    async (_name, document) => {
      const { run, api } = setup(document);
      expect(await api.getModuleResult(run.id, 'session_stability')).toMatchObject(unreadable);
    },
  );
});
