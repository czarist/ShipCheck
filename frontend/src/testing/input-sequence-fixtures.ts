import type {
  InputSequenceControl,
  InputSequenceEntry,
  InputSequenceSummary,
} from '../app/api/models';
import { API_EXAMPLES } from './generated/api-examples';

/** The result of the contract's example (B11: thresholds and statistics filled). */
export function recordedSession(): InputSequenceSummary {
  return structuredClone(
    API_EXAMPLES.getModuleResult['200'].recordedSession.document,
  ) as unknown as InputSequenceSummary;
}

const withoutStatistics = (control: InputSequenceControl): InputSequenceControl => ({
  ...control,
  reachPositivePermille: null,
  reachNegativePermille: null,
  steadySamples: null,
  deadZonePermille: null,
  response: null,
  curve: null,
});

/** What B10 writes (docs/input-sequence.md 5.2): the structure of the document, every statistic `null`. */
export function structureOnly(): InputSequenceSummary {
  const summary = recordedSession();
  return {
    ...summary,
    thresholds: null,
    sequences: summary.sequences.map((entry) => ({
      ...entry,
      controls: entry.controls.map(withoutStatistics),
    })),
  };
}

const activity = (fill: number): number[] => Array.from({ length: 48 }, () => fill);

/**
 * Every state at once: a recording with devices of the three kinds, controls with and without measurements (a
 * curve with holes, a response with fewer than five answered onsets) and omitted controls, an empty one, an
 * invalid one, and more recordings found than judged. Text from the files is hostile on purpose.
 */
export function mixedSession(): InputSequenceSummary {
  const base = recordedSession().sequences[0] as InputSequenceEntry;
  const axis = base.controls[0] as InputSequenceControl;
  const ok: InputSequenceEntry = {
    ...base,
    path: 'takes/\u{202E}gnp.input-sequence.json',
    recording: { name: '<b>Boss fight</b>', profile: null },
    devices: [
      { id: 'pad', kind: 'gamepad', controls: 3 },
      { id: 'kb', kind: 'keyboard', controls: 1 },
      { id: 'ms', kind: 'mouse', controls: 1 },
    ],
    durationMs: 125_000,
    activity: activity(2),
    controls: [
      {
        ...axis,
        response: { onsets: 12, unanswered: 4, p50Ms: 90, p95Ms: 140 },
        curve: [0, 0, null, null, 90, 170, null, 330, 400, 480, 560, 640, 720, 800, 880, 960],
      },
      {
        ...axis,
        control: 'trigger_r',
        type: 'trigger',
        reachNegativePermille: null,
        deadZonePermille: null,
        response: { onsets: 3, unanswered: 0, p50Ms: null, p95Ms: null },
        curve: null,
      },
      {
        ...withoutStatistics(axis),
        device: 'kb',
        control: 'key_space',
        type: 'button',
      },
      { ...withoutStatistics(axis), device: 'ms', control: 'wheel', type: 'mystery' as never },
    ],
    controlsOmitted: 3,
  };
  const empty: InputSequenceEntry = {
    path: 'takes/silence.input-sequence.json',
    state: 'empty',
    recording: { name: null, profile: null },
    devices: [{ id: 'pad', kind: 'gamepad', controls: 2 }],
    events: 0,
    applied: 0,
    durationMs: 0,
    activity: [],
    controls: [],
    controlsOmitted: 0,
  };
  const invalid: InputSequenceEntry = {
    path: 'takes/broken.input-sequence.json',
    state: 'invalid',
    recording: null,
    devices: [],
    events: 0,
    applied: 0,
    durationMs: 0,
    activity: [],
    controls: [],
    controlsOmitted: 0,
  };
  return {
    sequencesTotal: 8,
    sequencesAnalyzed: 3,
    thresholds: recordedSession().thresholds,
    sequences: [ok, empty, invalid],
  };
}
