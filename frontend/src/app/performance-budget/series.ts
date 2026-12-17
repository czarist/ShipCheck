import type { PerformanceBudgetScene } from '../api/models';

/**
 * Adapters from the result document `performance_budget.summary/1` (docs/performance-budget.md 5.2) to what a
 * chart or a table needs. They are pure and know nothing of the DOM. Every number comes from the backend and is
 * treated as untrusted: a value that is not a finite number is `null` or 0, never a NaN in a template.
 */

/** The strip of a scene has 16 slots over the frames of the scene, in order. */
export const STRIP_SLOTS = 16;
/** What a run judges and describes (docs/performance-budget.md 5.2): at most 6 captures, 3 scenes of each. */
export const MAX_CAPTURES = 6;
export const MAX_SCENES = 3;
/** The backend keeps at most this many low-FPS spans of a scene. */
export const MAX_SPANS = 4;

const finite = (value: unknown): number =>
  typeof value === 'number' && Number.isFinite(value) && value > 0 ? value : 0;

/** A frame time in microseconds as milliseconds with one decimal (never a NaN). */
export const msOfUs = (us: number): number => Math.round(finite(us) / 100) / 10;

/** The FPS of a frame time in microseconds, as the whole number below (docs/performance-budget.md PB-16); `null` for 0. */
export function fpsOfUs(us: number): number | null {
  const value = finite(us);
  return value === 0 ? null : Math.floor(1_000_000 / value);
}

/** The frame time that a minimum FPS allows, in microseconds, or `null` when the rule is off. */
export function budgetUs(minFps: number | null | undefined): number | null {
  return typeof minFps === 'number' && Number.isFinite(minFps) && minFps > 0
    ? 1_000_000 / minFps
    : null;
}

export interface StripSlot {
  /** 0 to 15. */
  readonly slot: number;
  /** The integer mean and the maximum of the frame time of the slot, in microseconds; `null` for an empty slot. */
  readonly avgUs: number | null;
  readonly maxUs: number | null;
  /** `maxUs` over the scale of the chart: 0 to 1 (0 for an empty slot). */
  readonly share: number;
}

const valueOrNull = (value: unknown): number | null =>
  typeof value === 'number' && Number.isFinite(value) && value >= 0 ? value : null;

/**
 * The timeline of a scene, one entry per slot of `strip`. The scale is the largest value of the slots and of the
 * budget line, so the line is always inside the picture. `[]` when the scene has no strip (not judged).
 */
export function stripSlots(
  strip: PerformanceBudgetScene['strip'],
  budget: number | null = null,
): { readonly slots: readonly StripSlot[]; readonly scaleUs: number } {
  if (!strip) return { slots: [], scaleUs: 0 };
  const maxes = strip.maxUs.map(valueOrNull);
  const avgs = strip.avgUs.map(valueOrNull);
  const scaleUs = Math.max(budget ?? 0, ...maxes.map((value) => value ?? 0));
  const slots = maxes.map((maxUs, slot) => ({
    slot,
    maxUs,
    avgUs: avgs[slot] ?? null,
    share: maxUs !== null && scaleUs > 0 ? maxUs / scaleUs : 0,
  }));
  return { slots, scaleUs };
}

/** The slot with the largest frame time, or `null` when every slot is empty. */
export function worstSlot(slots: readonly StripSlot[]): StripSlot | null {
  let best: StripSlot | null = null;
  for (const slot of slots)
    if (slot.maxUs !== null && (best === null || slot.maxUs > (best.maxUs ?? 0))) best = slot;
  return best;
}

export interface HeatSegment {
  readonly index: number;
  readonly startMs: number;
  readonly durationMs: number;
  /** Position and width in percent of the span of the capture, inside 0 to 100. */
  readonly left: number;
  readonly width: number;
}

/**
 * The low-FPS stretches of a scene as segments over the span of the capture (`spans` are `[startMs, durationMs]`
 * from the origin of the capture). A pair that is not two numbers is dropped; a segment is at least 0.5 percent
 * wide so that a short stretch can be seen, and never leaves the bar.
 */
export function heatSegments(
  spans: readonly (readonly number[])[] | null | undefined,
  spanMs: number,
): readonly HeatSegment[] {
  const total = finite(spanMs);
  if (!spans || total === 0) return [];
  const out: HeatSegment[] = [];
  for (const pair of spans) {
    const start = valueOrNull(pair[0]);
    const length = valueOrNull(pair[1]);
    if (pair.length !== 2 || start === null || length === null) continue;
    const left = Math.min(99.5, (start / total) * 100);
    const width = Math.min(100 - left, Math.max(0.5, (length / total) * 100));
    out.push({ index: out.length, startMs: start, durationMs: length, left, width });
  }
  return out;
}

/** Seconds of a time in milliseconds, with one decimal. */
export const secondsOfMs = (ms: number): number => Math.round(finite(ms) / 100) / 10;
