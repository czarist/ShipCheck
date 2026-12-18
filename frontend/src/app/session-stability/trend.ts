/** The number of slots of `series` (docs/session-stability.md 4.2, 5.2). */
export const SLOTS = 32;

const WIDTH = 320;
const HEIGHT = 110;
const LEFT = 8;
const RIGHT = 8;
const TOP = 10;
const BOTTOM = 20;

export interface TrendPoint {
  readonly slot: number;
  readonly x: number;
  /** `null` for a slot without samples (the chart marks it, the table says so). */
  readonly y: number | null;
  readonly value: number | null;
  /** From the origin of the file, by the formula of docs/session-stability.md 5.2. */
  readonly timeMs: number;
}

export interface TrendView {
  readonly width: number;
  readonly height: number;
  readonly baseline: number;
  readonly points: readonly TrendPoint[];
  /** The runs of consecutive slots that have a value, as `x,y x,y` lists for a polyline. */
  readonly lines: readonly string[];
  readonly min: number | null;
  readonly max: number | null;
  /** The slot and the x of the step marker, when the resource has a step. */
  readonly step: { readonly slot: number; readonly x: number } | null;
}

/** The time of slot `k` from the origin: `warmupMs + floor((2k + 1) * analyzedMs / 64)` (docs/session-stability.md 5.2). */
export const slotTimeMs = (slot: number, warmupMs: number, analyzedMs: number): number =>
  warmupMs + Math.floor(((2 * slot + 1) * analyzedMs) / 64);

/**
 * What the trend chart draws from the document's `series` only: every value is the one the module wrote, the chart
 * only places it. Nothing is estimated or filled in: an empty slot stays empty and breaks the line.
 */
export function trendView(
  series: readonly (number | null)[],
  warmupMs: number,
  analyzedMs: number,
  stepMs: number | null,
): TrendView {
  const present = series.filter((value): value is number => value !== null);
  const min = present.length === 0 ? null : Math.min(...present);
  const max = present.length === 0 ? null : Math.max(...present);
  const plotHeight = HEIGHT - TOP - BOTTOM;
  const plotWidth = WIDTH - LEFT - RIGHT;
  const yOf = (value: number): number =>
    min === null || max === null || max === min
      ? TOP + plotHeight / 2
      : TOP + (1 - (value - min) / (max - min)) * plotHeight;
  const points: TrendPoint[] = series.map((value, slot) => ({
    slot,
    x: LEFT + (slot * plotWidth) / (SLOTS - 1),
    y: value === null ? null : yOf(value),
    value,
    timeMs: slotTimeMs(slot, warmupMs, analyzedMs),
  }));
  const lines: string[] = [];
  let run: string[] = [];
  for (const point of points) {
    if (point.y === null) {
      if (run.length > 0) lines.push(run.join(' '));
      run = [];
    } else {
      run.push(`${round(point.x)},${round(point.y)}`);
    }
  }
  if (run.length > 0) lines.push(run.join(' '));
  let step: TrendView['step'] = null;
  if (stepMs !== null && analyzedMs > 0) {
    const slot = Math.min(
      SLOTS - 1,
      Math.max(0, Math.round(((stepMs - warmupMs) / analyzedMs) * SLOTS - 0.5)),
    );
    step = { slot, x: points[slot]?.x ?? LEFT };
  }
  return {
    width: WIDTH,
    height: HEIGHT,
    baseline: HEIGHT - BOTTOM + 8,
    points,
    lines,
    min,
    max,
    step,
  };
}

const round = (value: number): number => Math.round(value * 100) / 100;
