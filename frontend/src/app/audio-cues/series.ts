import type { AudioCuesCue, AudioCuesEntry } from '../api/models';

/**
 * Adapters from the result document `audio_cues.summary/1` (docs/audio-cues.md 5.2) to what a chart or a table
 * needs. They are pure and know nothing of the DOM. Every number comes from the backend and is treated as
 * untrusted: a value that is not a finite number is `null` or 0, never a NaN in a template.
 */

/** The timeline has 16 slots of equal time over the session. */
export const TIMELINE_SLOTS = 16;
/** What a run judges and describes (docs/audio-cues.md 5.2): at most 6 logs, 12 gameplay cues of each. */
export const MAX_LOGS = 6;
export const MAX_CUES = 12;
/** The backend lists at most this many uncovered times of a cue. */
export const MAX_UNCOVERED_TIMES = 8;

const finite = (value: unknown): number =>
  typeof value === 'number' && Number.isFinite(value) && value > 0 ? value : 0;

/** Seconds of a time in milliseconds, with one decimal (never a NaN). */
export const secondsOfMs = (ms: number): number => Math.round(finite(ms) / 100) / 10;

export interface TimelineSlot {
  /** 0 to 15. */
  readonly slot: number;
  readonly audio: number;
  readonly uncovered: number;
  /** The span of the slot in milliseconds from the origin of the log. */
  readonly fromMs: number;
  readonly toMs: number;
  /** `audio` and `uncovered` over the scale of the chart: 0 to 1. */
  readonly audioShare: number;
  readonly uncoveredShare: number;
}

/** A count that is not a whole number of at least 0 is 0. */
const count = (value: unknown): number =>
  typeof value === 'number' && Number.isSafeInteger(value) && value > 0 ? value : 0;

/**
 * The 16 slots of a log's `timeline`. The scale is the largest audio count, so the tallest bar fills the plot.
 * `[]` when the log has no timeline (`empty` and `invalid`).
 */
export function timelineSlots(
  timeline: AudioCuesEntry['timeline'],
  durationMs: number,
): { readonly slots: readonly TimelineSlot[]; readonly scale: number } {
  if (!timeline) return { slots: [], scale: 0 };
  const audio = timeline.audio.map(count);
  const uncovered = timeline.uncovered.map(count);
  const scale = Math.max(1, ...audio, ...uncovered);
  const total = finite(durationMs);
  const slots = audio.map((value, slot) => ({
    slot,
    audio: value,
    uncovered: uncovered[slot] ?? 0,
    fromMs: Math.floor((total * slot) / TIMELINE_SLOTS),
    toMs: Math.floor((total * (slot + 1)) / TIMELINE_SLOTS),
    audioShare: value / scale,
    uncoveredShare: (uncovered[slot] ?? 0) / scale,
  }));
  return { slots, scale };
}

/** The slot with the most uncovered occurrences (the first on a tie), or `null` when there is none. */
export function firstUncoveredSlot(slots: readonly TimelineSlot[]): TimelineSlot | null {
  return slots.find((slot) => slot.uncovered > 0) ?? null;
}

export interface Mark {
  readonly ms: number;
  /** Position in percent of the session, inside 0 to 100. */
  readonly left: number;
}

/**
 * The times of the uncovered occurrences listed by the cues of a log (`uncoveredMs`), in time order, each time once,
 * with their place over the span of the session. A value that is not a time is dropped.
 */
export function uncoveredMarks(cues: readonly AudioCuesCue[], durationMs: number): readonly Mark[] {
  const total = finite(durationMs);
  const times = new Set<number>();
  for (const cue of cues)
    for (const ms of cue.uncoveredMs ?? [])
      if (typeof ms === 'number' && Number.isFinite(ms) && ms >= 0) times.add(ms);
  return [...times]
    .sort((a, b) => a - b)
    .map((ms) => ({ ms, left: total === 0 ? 0 : Math.min(100, (ms / total) * 100) }));
}

/** The occurrences of a cue that were not covered as the document counts them; `null` when not computed. */
export function uncoveredOf(cue: AudioCuesCue): number | null {
  return cue.missed === null || cue.directionLost === null ? null : cue.missed + cue.directionLost;
}
