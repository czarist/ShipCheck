import type { AudioCuesCue, AudioCuesEntry, AudioCuesSummary } from '../app/api/models';
import { API_EXAMPLES } from './generated/api-examples';

const cue = (
  id: string,
  rest: Partial<AudioCuesCue> & Pick<AudioCuesCue, 'directional' | 'occurrences'>,
): AudioCuesCue => ({
  id,
  windowMs: 200,
  alternatives: 1,
  covered: 0,
  directionLost: 0,
  missed: 0,
  uncoveredMs: [],
  ...rest,
});

const slots = (values: readonly number[]): number[] => [...values];

/** The complete sample of `docs/audio-cues.md` 8.3, as the contract example writes it. */
export function completeSession(): AudioCuesSummary {
  return structuredClone(
    API_EXAMPLES.getModuleResult['200'].recordedAudioSession.document,
  ) as unknown as AudioCuesSummary;
}

/** The broken sample of `docs/audio-cues.md` 8.4 (the golden file of the backend, with the rules' statistics). */
export function brokenSession(): AudioCuesSummary {
  return {
    logsTotal: 1,
    logsAnalyzed: 1,
    thresholds: { windowMs: 200, maxUncoveredPermille: 0 },
    logs: [
      {
        path: 'session.audio-cues.json',
        state: 'ok',
        log: { name: 'Dungeon run', engine: null, build: null },
        declaredCues: 7,
        declaredVisuals: 6,
        audioEvents: 20,
        visualEvents: 11,
        flavorOccurrences: 4,
        durationMs: 58000,
        timeline: {
          audio: slots([1, 0, 1, 1, 2, 1, 2, 0, 2, 2, 0, 2, 1, 2, 1, 2]),
          uncovered: slots([0, 0, 0, 1, 0, 1, 1, 0, 1, 1, 0, 2, 1, 0, 0, 2]),
        },
        cues: [
          cue('enemy_footstep_near', {
            directional: true,
            occurrences: 6,
            covered: 3,
            directionLost: 2,
            missed: 1,
            uncoveredMs: [20000, 30000, 40000],
          }),
          cue('objective_complete', {
            directional: false,
            alternatives: 2,
            occurrences: 3,
            covered: 1,
            missed: 2,
            uncoveredMs: [45000, 58000],
          }),
          cue('timer_expired', {
            directional: false,
            occurrences: 1,
            missed: 1,
            uncoveredMs: [55000],
          }),
          cue('low_health_beep', {
            directional: false,
            alternatives: 0,
            occurrences: 4,
            missed: 4,
            uncoveredMs: [12000, 22000, 33000, 43000],
          }),
          cue('boss_roar', { directional: false, occurrences: 0 }),
          cue('door_open', { directional: false, windowMs: 500, occurrences: 2, covered: 2 }),
        ],
        cuesOmitted: 0,
      },
    ],
  };
}

/** What the first task writes (docs/audio-cues.md 5.2): the structure, every statistic and `thresholds` `null`. */
export function structureOnly(): AudioCuesSummary {
  const document = brokenSession();
  return {
    ...document,
    thresholds: null,
    logs: document.logs.map((entry) => ({
      ...entry,
      timeline: null,
      cues: entry.cues.map((one) => ({
        ...one,
        windowMs: null,
        covered: null,
        directionLost: null,
        missed: null,
        uncoveredMs: null,
      })),
    })),
  };
}

const invalidLog = (path: string): AudioCuesEntry => ({
  path,
  state: 'invalid',
  log: null,
  declaredCues: 0,
  declaredVisuals: 0,
  audioEvents: 0,
  visualEvents: 0,
  flavorOccurrences: 0,
  durationMs: 0,
  timeline: null,
  cues: [],
  cuesOmitted: 0,
});

/** Every state, hostile text, more uncovered times than the list holds, an omitted cue and logs left out. */
export function mixedSession(): AudioCuesSummary {
  const broken = brokenSession().logs[0] as AudioCuesEntry;
  const crowded = cue('<b>boss_roar</b>', {
    directional: true,
    occurrences: 40,
    covered: 20,
    directionLost: 8,
    missed: 12,
    uncoveredMs: [100, 200, 300, 400, 500, 600, 700, 800],
  });
  return {
    logsTotal: 9,
    logsAnalyzed: 3,
    thresholds: { windowMs: 200, maxUncoveredPermille: 100 },
    logs: [
      {
        ...broken,
        path: 'takes/\u{202E}gnp.audio-cues.json',
        log: { name: '<b>Boss fight</b>', engine: '<img src=x onerror=alert(1)>', build: null },
        cues: [crowded, ...broken.cues.slice(0, 1)],
        cuesOmitted: 3,
      },
      {
        path: 'takes/silence.audio-cues.json',
        state: 'empty',
        log: { name: null, engine: null, build: null },
        declaredCues: 2,
        declaredVisuals: 1,
        audioEvents: 0,
        visualEvents: 0,
        flavorOccurrences: 0,
        durationMs: 0,
        timeline: null,
        cues: [],
        cuesOmitted: 0,
      },
      invalidLog('takes/broken.audio-cues.json'),
    ],
  };
}
