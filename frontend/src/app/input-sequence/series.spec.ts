import { describe, expect, it } from 'vitest';
import { recordedSession } from '../../testing/input-sequence-fixtures';
import {
  ACTIVITY_SLOTS,
  CURVE_BUCKETS,
  activityBars,
  busiestBar,
  curvePoints,
  curveRuns,
  durationParts,
} from './series';

describe('activityBars', () => {
  it('makes one bar per slot with the share of the busiest one', () => {
    const entry = recordedSession().sequences[0];
    const bars = activityBars(entry as never);
    expect(bars).toHaveLength(ACTIVITY_SLOTS);
    expect(bars.map((bar) => bar.count)).toEqual(entry?.activity);
    expect(Math.max(...bars.map((bar) => bar.share))).toBe(1);
    expect(bars[0]?.share).toBe(0.5);
  });

  it('divides the span in microseconds plus one, as the backend does, with no gap and no overlap', () => {
    const bars = activityBars({ activity: Array(48).fill(1), durationMs: 58_132 });
    expect(bars[0]?.startMs).toBe(0);
    expect(bars.at(-1)?.endMs).toBe(58_132);
    for (let i = 1; i < bars.length; i++) expect(bars[i]?.startMs).toBe(bars[i - 1]?.endMs);
  });

  it('puts the edges where the backend slot formula puts them, to within the rounding of the duration', () => {
    // 48 slots over 4.8 s (span 4 800 000 us): slot k starts at k * 100 ms (k * 4 800 001 / 48 us).
    const bars = activityBars({ activity: Array(48).fill(1), durationMs: 4_800 });
    expect(bars.map((bar) => bar.startMs)).toEqual(Array.from({ length: 48 }, (_, k) => k * 100));
    expect(bars.at(-1)?.endMs).toBe(4_800);
  });

  it('has no bar for a recording without activity and no share for one without rows', () => {
    expect(activityBars({ activity: [], durationMs: 0 })).toEqual([]);
    const silent = activityBars({ activity: [0, 0, 0], durationMs: 10 });
    expect(silent.map((bar) => bar.share)).toEqual([0, 0, 0]);
    expect(busiestBar(silent)).toBeNull();
  });

  it('treats a number that is not a count as 0, never as NaN', () => {
    const bars = activityBars({ activity: [Number.NaN, -3, 2, Infinity], durationMs: Number.NaN });
    expect(bars.map((bar) => bar.count)).toEqual([0, 0, 2, 0]);
    expect(bars.every((bar) => Number.isFinite(bar.share) && Number.isFinite(bar.startMs))).toBe(
      true,
    );
  });

  it('finds the busiest slot, the first one when two tie', () => {
    const bars = activityBars({ activity: [1, 4, 4, 2], durationMs: 100 });
    expect(busiestBar(bars)?.slot).toBe(1);
  });
});

describe('curvePoints and curveRuns', () => {
  it('maps the 16 buckets to raw magnitudes of 62.5 permille and keeps the holes as null', () => {
    const points = curvePoints([0, 0, null, 15, ...Array(12).fill(500)]);
    expect(points).toHaveLength(CURVE_BUCKETS);
    expect(points[0]).toMatchObject({
      bucket: 0,
      fromPermille: 0,
      toPermille: 62.5,
      rawPermille: 31.25,
    });
    expect(points[15]?.toPermille).toBe(1000);
    expect(points[2]?.appliedPermille).toBeNull();
    expect(points[3]?.appliedPermille).toBe(15);
  });

  it('has no point for a control without a curve', () => {
    expect(curvePoints(null)).toEqual([]);
    expect(curvePoints(undefined)).toEqual([]);
    expect(curvePoints([])).toEqual([]);
  });

  it('keeps a value inside 0 to 1000 and a value that is not a number as a hole', () => {
    const points = curvePoints([-5, 2000, Number.NaN, 400]);
    expect(points.map((point) => point.appliedPermille)).toEqual([0, 1000, null, 400]);
  });

  it('draws a line through each run of buckets with a value, never across a hole', () => {
    const runs = curveRuns(curvePoints([1, 2, null, null, 5, null, 7, 8, 9]));
    expect(runs.map((run) => run.map((point) => point.bucket))).toEqual([[0, 1], [4], [6, 7, 8]]);
    expect(curveRuns(curvePoints([null, null]))).toEqual([]);
    expect(curveRuns([])).toEqual([]);
  });
});

describe('durationParts', () => {
  it.each([
    [0, 0, 0],
    [58_132, 0, 58.1],
    [59_949, 0, 59.9],
    [59_950, 1, 0],
    [59_999, 1, 0],
    [60_000, 1, 0],
    [125_000, 2, 5],
    [3_725_400, 62, 5],
    [Number.NaN, 0, 0],
    [-5, 0, 0],
  ])('%d ms is %d min %d s', (ms, minutes, seconds) => {
    expect(durationParts(ms)).toEqual({ minutes, seconds });
  });
});
