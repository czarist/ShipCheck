import type { InputSequenceEntry } from '../api/models';

/**
 * Adapters from the result document `input_sequence.summary/1` (docs/input-sequence.md 5.2) to what a chart or a
 * table needs. They are pure and know nothing of the DOM, so the stage that draws (a timeline of the activity
 * and the transfer curves) only maps their output to shapes. Every number comes from the backend and is treated
 * as untrusted: a count that is not a finite number is 0, never a NaN in a template.
 */

/** The activity of a recording has 48 slots over its span; the curve of a control has 16 buckets. */
export const ACTIVITY_SLOTS = 48;
export const CURVE_BUCKETS = 16;

const finite = (value: unknown): number =>
  typeof value === 'number' && Number.isFinite(value) && value > 0 ? value : 0;

export interface ActivityBar {
  /** 0 to 47. */
  readonly slot: number;
  /** Rows of the raw input in this slot. */
  readonly count: number;
  /** The slot starts here, in milliseconds from the start of the recording. */
  readonly startMs: number;
  /** The slot ends here (exclusive), in milliseconds from the start of the recording. */
  readonly endMs: number;
  /** `count` over the busiest slot: 0 to 1 (0 for every slot of a recording with no rows). */
  readonly share: number;
}

/**
 * The timeline of one recording: one bar per slot of `activity`. `[]` for a recording that has none (`empty` and
 * `invalid` ones). The backend puts a row at `t` microseconds in slot `min(47, t * 48 / (span + 1))`, with the span
 * in microseconds (docs/input-sequence.md 3.6); the document carries it only rounded to milliseconds, so the
 * edges are computed the same way from `durationMs * 1000 + 1` and are exact to within the rounding (half a
 * millisecond). The last slot ends at `durationMs`.
 */
export function activityBars(
  entry: Pick<InputSequenceEntry, 'activity' | 'durationMs'>,
): readonly ActivityBar[] {
  const counts = entry.activity.map(finite);
  if (counts.length === 0) return [];
  const peak = Math.max(...counts);
  const spanMicros = finite(entry.durationMs) * 1000 + 1;
  const edgeMs = (slot: number): number => Math.floor((slot * spanMicros) / counts.length / 1000);
  return counts.map((count, slot) => ({
    slot,
    count,
    startMs: edgeMs(slot),
    endMs: edgeMs(slot + 1),
    share: peak > 0 ? count / peak : 0,
  }));
}

/** The busiest slot of a timeline, or `null` when no slot has a row. */
export function busiestBar(bars: readonly ActivityBar[]): ActivityBar | null {
  let best: ActivityBar | null = null;
  for (const bar of bars)
    if (bar.count > 0 && (best === null || bar.count > best.count)) best = bar;
  return best;
}

export interface CurvePoint {
  /** 0 to 15. */
  readonly bucket: number;
  /** The raw magnitude that the bucket covers, in permille (the bucket is half open: from included, to excluded). */
  readonly fromPermille: number;
  readonly toPermille: number;
  /** The raw magnitude in the middle of the bucket: where a point of the curve is drawn. */
  readonly rawPermille: number;
  /** The mean applied magnitude of the pairs in the bucket, in permille, or `null` when none fell in it. */
  readonly appliedPermille: number | null;
}

/**
 * The transfer curve of one control: raw magnitude against applied magnitude, 16 buckets of 62.5 permille. A
 * bucket without a pair is `null` and stays `null` (a gap, never a zero: the game was not measured there).
 * `[]` when the control has no curve (the statistic was not computed).
 */
export function curvePoints(
  curve: readonly (number | null)[] | null | undefined,
): readonly CurvePoint[] {
  if (!curve || curve.length === 0) return [];
  const width = 1000 / curve.length;
  return curve.map((value, bucket) => ({
    bucket,
    fromPermille: bucket * width,
    toPermille: (bucket + 1) * width,
    rawPermille: (bucket + 0.5) * width,
    appliedPermille:
      typeof value === 'number' && Number.isFinite(value)
        ? Math.min(1000, Math.max(0, value))
        : null,
  }));
}

/** The runs of consecutive buckets that have a value: a line is drawn through each, never across a gap. */
export function curveRuns(points: readonly CurvePoint[]): readonly (readonly CurvePoint[])[] {
  const runs: CurvePoint[][] = [];
  let current: CurvePoint[] = [];
  for (const point of points) {
    if (point.appliedPermille === null) {
      if (current.length > 0) runs.push(current);
      current = [];
    } else {
      current.push(point);
    }
  }
  if (current.length > 0) runs.push(current);
  return runs;
}

/**
 * Minutes and seconds of a duration for the words around it: tenths of a second under a minute. From 59.95
 * seconds on, the tenths would round up to "60 s", so those durations are shown in whole seconds ("1 min 0 s").
 */
export function durationParts(durationMs: number): {
  readonly minutes: number;
  readonly seconds: number;
} {
  const ms = finite(durationMs);
  if (ms < 59_950) return { minutes: 0, seconds: Math.round(ms / 100) / 10 };
  const whole = Math.round(ms / 1000);
  return { minutes: Math.floor(whole / 60), seconds: whole % 60 };
}
