import { TestBed } from '@angular/core/testing';
import { describe, expect, it } from 'vitest';
import {
  brokenSession,
  completeSession,
  mixedSession,
  structureOnly,
} from '../../testing/audio-cues-fixtures';
import { configureHarness } from '../../testing/harness';
import { ApiClient } from './api-client';

/** The client of the Audio Cues result (REST 0.6.0, `getModuleResult`): what the panel reads is checked. */
describe('ApiClient Audio Cues result (API 0.6.0)', () => {
  type Doc = Record<string, any>;
  const unreadable = { ok: false, failure: { source: 'client', code: 'unreadable_response' } };

  const setup = (document: unknown) => {
    const h = configureHarness();
    const project = h.api.addProject('Aurora');
    const run = h.api.addRun(project.id, {});
    h.api.setModuleResult(run.id, 'audio_cues', document, 'audio_cues.summary/1');
    return { h, run, api: TestBed.inject(ApiClient) };
  };
  const broken = (change: (document: Doc) => void): unknown => {
    const document = structuredClone(brokenSession()) as unknown as Doc;
    change(document);
    return document;
  };
  const log = (document: Doc) => document['logs'][0];
  const cue = (document: Doc) => log(document).cues[0];

  it.each([
    ['with the statistics of the rules', brokenSession()],
    ['as the first task writes it, every statistic null', structureOnly()],
    ['the complete sample', completeSession()],
    ['the mixed result, whose nulls are all documented', mixedSession()],
  ])('reads the result %s', async (_name, document) => {
    const { run, api } = setup(document);
    expect(await api.getModuleResult(run.id, 'audio_cues')).toMatchObject({
      ok: true,
      data: { schema: 'audio_cues.summary/1' },
    });
  });

  it.each<[string, unknown]>([
    ['without the totals', { logs: [] }],
    ['with a log list that is not a list', { ...brokenSession(), logs: {} }],
    ['with a total that is not whole', broken((d) => (d['logsTotal'] = 1.5))],
    ['with an analyzed count that is null', broken((d) => (d['logsAnalyzed'] = null))],
    ['with thresholds that are not a record', broken((d) => (d['thresholds'] = 5))],
    ['with a threshold that is missing', broken((d) => delete d['thresholds'].windowMs)],
    ['with a log path that is a number', broken((d) => (log(d).path = 1))],
    ['with a state that is a number', broken((d) => (log(d).state = 1))],
    ['with labels that are not a record', broken((d) => (log(d).log = 'x'))],
    ['with a label that is a number', broken((d) => (log(d).log.name = 7))],
    ['with a count that is a string', broken((d) => (log(d).audioEvents = '9'))],
    ['with a duration that is missing', broken((d) => delete log(d).durationMs)],
    ['with cues omitted that are missing', broken((d) => delete log(d).cuesOmitted)],
    ['with cues that are not a list', broken((d) => (log(d).cues = {}))],
    ['with a timeline that is a list', broken((d) => (log(d).timeline = []))],
    ['with a timeline of the wrong length', broken((d) => (log(d).timeline.audio = [1, 2]))],
    ['with a timeline value that is a string', broken((d) => (log(d).timeline.uncovered[0] = 'x'))],
    ['with a cue id that is a number', broken((d) => (cue(d).id = 1))],
    ['with a direction that is not a boolean', broken((d) => (cue(d).directional = 'yes'))],
    ['with a window that is not whole', broken((d) => (cue(d).windowMs = 1.5))],
    ['with alternatives that are null', broken((d) => (cue(d).alternatives = null))],
    ['with occurrences that are a string', broken((d) => (cue(d).occurrences = '4'))],
    ['with a covered count that is a string', broken((d) => (cue(d).covered = 'x'))],
    ['with a direction-lost count that is a string', broken((d) => (cue(d).directionLost = 'x'))],
    ['with a missed count that is a string', broken((d) => (cue(d).missed = 'x'))],
    ['with times that are not a list', broken((d) => (cue(d).uncoveredMs = 5))],
    ['with a time that is a string', broken((d) => (cue(d).uncoveredMs = ['x']))],
  ])(
    'answers a result %s as an unreadable answer, never as a broken template',
    async (_name, document) => {
      const { run, api } = setup(document);
      expect(await api.getModuleResult(run.id, 'audio_cues')).toMatchObject(unreadable);
    },
  );
});
