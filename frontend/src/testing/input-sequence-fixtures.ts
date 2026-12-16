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

const GOLDEN_THRESHOLDS = {
  maxDeadZonePermille: 150,
  severeDeadZonePermille: 250,
  restNoisePermille: 50,
  maxAsymmetryPermille: 100,
  maxAxisGapPermille: 150,
  maxDeadZoneGapPermille: 50,
  maxResponseMs: 100,
  maxUnansweredPermille: 200,
};

const goldenControls = (
  left: { x: InputSequenceControl; y: InputSequenceControl },
  button: InputSequenceControl,
): InputSequenceControl[] => [
  left.x,
  left.y,
  {
    device: 'pad',
    control: 'trigger_r',
    type: 'trigger',
    samples: 13,
    appliedSamples: 13,
    reachPositivePermille: 1000,
    reachNegativePermille: null,
    steadySamples: 71,
    deadZonePermille: null,
    response: { onsets: 6, unanswered: 0, p50Ms: 32, p95Ms: 32 },
    curve: null,
  },
  button,
];

const goldenAxis = (
  control: string,
  numbers: Pick<
    InputSequenceControl,
    | 'samples'
    | 'appliedSamples'
    | 'reachPositivePermille'
    | 'reachNegativePermille'
    | 'steadySamples'
    | 'deadZonePermille'
    | 'curve'
  >,
): InputSequenceControl => ({
  device: 'pad',
  control,
  type: 'axis',
  response: null,
  ...numbers,
});

const goldenButton = (appliedSamples: number, response: InputSequenceControl['response']) =>
  ({
    device: 'pad',
    control: 'button_a',
    type: 'button',
    samples: 17,
    appliedSamples,
    reachPositivePermille: null,
    reachNegativePermille: null,
    steadySamples: null,
    deadZonePermille: null,
    response,
    curve: null,
  }) satisfies InputSequenceControl;

/**
 * The document of `backend/src/test/resources/golden/input-sequence-broken.summary.json` (B11, copied number
 * for number): two recordings of one gamepad, with a dead zone of 200, a reach of 700, a curve that stops at
 * 666 (four buckets without a pair), a zero dead zone and a button that answers late and misses two presses.
 */
export function goldenBroken(): InputSequenceSummary {
  const pad = [{ id: 'pad', kind: 'gamepad', controls: 4 }] as const;
  return {
    sequencesTotal: 2,
    sequencesAnalyzed: 2,
    thresholds: { ...GOLDEN_THRESHOLDS },
    sequences: [
      {
        path: 'session-a.input-sequence.json',
        state: 'ok',
        recording: { name: 'Racer calibration', profile: 'aggressive dead zone' },
        devices: [...pad],
        events: 196,
        applied: 140,
        durationMs: 58132,
        activity: [
          8, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 5, 4, 4,
          4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 3, 4, 4, 4, 3, 5, 4, 4,
        ],
        controls: goldenControls(
          {
            x: goldenAxis('left_x', {
              samples: 91,
              appliedSamples: 59,
              reachPositivePermille: 1000,
              reachNegativePermille: 800,
              steadySamples: 130,
              deadZonePermille: 200,
              curve: [0, 0, 0, 15, 93, 171, 249, 327, 406, 484, 562, 640, 718, 796, 874, 968],
            }),
            y: goldenAxis('left_y', {
              samples: 75,
              appliedSamples: 51,
              reachPositivePermille: 700,
              reachNegativePermille: 700,
              steadySamples: 144,
              deadZonePermille: 100,
              curve: [
                0,
                0,
                55,
                124,
                194,
                263,
                333,
                402,
                472,
                541,
                610,
                666,
                null,
                null,
                null,
                null,
              ],
            }),
          },
          goldenButton(17, { onsets: 8, unanswered: 0, p50Ms: 32, p95Ms: 32 }),
        ),
        controlsOmitted: 0,
      },
      {
        path: 'session-b.input-sequence.json',
        state: 'ok',
        recording: { name: 'Racer calibration', profile: 'zero dead zone, laggy button' },
        devices: [...pad],
        events: 228,
        applied: 224,
        durationMs: 67830,
        activity: [
          8, 5, 5, 4, 5, 5, 4, 5, 5, 5, 4, 5, 5, 4, 5, 5, 5, 4, 5, 5, 4, 5, 5, 5, 4, 5, 5, 4, 5, 5,
          5, 4, 5, 5, 4, 5, 5, 4, 5, 5, 5, 3, 5, 5, 4, 4, 5, 5,
        ],
        controls: goldenControls(
          {
            x: goldenAxis('left_x', {
              samples: 99,
              appliedSamples: 99,
              reachPositivePermille: 1000,
              reachNegativePermille: 1000,
              steadySamples: 138,
              deadZonePermille: 0,
              curve: [27, 87, 150, 212, 275, 337, 400, 462, 525, 587, 650, 712, 775, 837, 900, 975],
            }),
            y: goldenAxis('left_y', {
              samples: 99,
              appliedSamples: 99,
              reachPositivePermille: 1000,
              reachNegativePermille: 1000,
              steadySamples: 169,
              deadZonePermille: 0,
              curve: [31, 87, 150, 212, 275, 337, 400, 462, 525, 587, 650, 712, 775, 837, 900, 975],
            }),
          },
          goldenButton(13, { onsets: 8, unanswered: 2, p50Ms: 130, p95Ms: 130 }),
        ),
        controlsOmitted: 0,
      },
    ],
  };
}
