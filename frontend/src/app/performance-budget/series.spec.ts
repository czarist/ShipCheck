import { describe, expect, it } from 'vitest';
import {
  budgetUs,
  fpsOfUs,
  heatSegments,
  msOfUs,
  secondsOfMs,
  stripSlots,
  worstSlot,
} from './series';

describe('frame time conversions', () => {
  it('writes microseconds as milliseconds with one decimal, and 0 for what is not a number', () => {
    expect(msOfUs(20000)).toBe(20);
    expect(msOfUs(16667)).toBe(16.7);
    expect(msOfUs(Number.NaN)).toBe(0);
    expect(msOfUs(-5)).toBe(0);
  });

  it('writes the FPS as the whole number below, and null for a frame time of 0', () => {
    expect(fpsOfUs(20000)).toBe(50);
    expect(fpsOfUs(33334)).toBe(29);
    expect(fpsOfUs(0)).toBeNull();
    expect(fpsOfUs(Number.NaN)).toBeNull();
  });

  it('turns the FPS budget into the frame time it allows, and null when the rule is off', () => {
    expect(budgetUs(50)).toBe(20000);
    expect(budgetUs(null)).toBeNull();
    expect(budgetUs(undefined)).toBeNull();
    expect(budgetUs(0)).toBeNull();
  });

  it('rounds seconds to a tenth', () => {
    expect(secondsOfMs(69260)).toBe(69.3);
    expect(secondsOfMs(-1)).toBe(0);
  });
});

describe('stripSlots', () => {
  const strip = {
    avgUs: [10000, 20000, ...Array<number | null>(14).fill(null)],
    maxUs: [20000, 40000, ...Array<number | null>(14).fill(null)],
  };

  it('keeps an empty slice empty (never 0) and scales the others to the largest value', () => {
    const { slots, scaleUs } = stripSlots(strip);
    expect(slots).toHaveLength(16);
    expect(scaleUs).toBe(40000);
    expect(slots[0]).toMatchObject({ maxUs: 20000, avgUs: 10000, share: 0.5 });
    expect(slots[1]?.share).toBe(1);
    expect(slots[2]).toMatchObject({ maxUs: null, avgUs: null, share: 0 });
  });

  it('puts the budget line inside the picture even when it is above every slice', () => {
    expect(stripSlots(strip, 100000).scaleUs).toBe(100000);
    expect(stripSlots(strip, 100000).slots[1]?.share).toBe(0.4);
  });

  it('has nothing for a scene without a strip, and treats a value that is not a number as empty', () => {
    expect(stripSlots(null)).toEqual({ slots: [], scaleUs: 0 });
    const odd = stripSlots({ avgUs: [Number.NaN, -1], maxUs: [Number.NaN, -1] });
    expect(odd.slots.map((slot) => slot.maxUs)).toEqual([null, null]);
    expect(odd.scaleUs).toBe(0);
  });

  it('finds the worst slice, the first one when two are equal, and none for an empty strip', () => {
    expect(worstSlot(stripSlots(strip).slots)?.slot).toBe(1);
    expect(worstSlot(stripSlots({ avgUs: [1, 1], maxUs: [5, 5] }).slots)?.slot).toBe(0);
    expect(worstSlot(stripSlots({ avgUs: [null], maxUs: [null] }).slots)).toBeNull();
    expect(worstSlot([])).toBeNull();
  });
});

describe('heatSegments', () => {
  it('places each span over the capture in percent of its length', () => {
    const [first] = heatSegments([[53340, 6320]], 69260);
    expect(first?.left).toBeCloseTo(77.01, 1);
    expect(first?.width).toBeCloseTo(9.12, 1);
    expect(first).toMatchObject({ index: 0, startMs: 53340, durationMs: 6320 });
  });

  it('keeps a short stretch visible and never lets a mark leave the bar', () => {
    const [tiny, late] = heatSegments(
      [
        [10, 1],
        [99999, 5000],
      ],
      100000,
    );
    expect(tiny?.width).toBe(0.5);
    expect((late?.left ?? 0) + (late?.width ?? 0)).toBeLessThanOrEqual(100);
  });

  it('drops a pair that is not two numbers, and draws nothing without a span of time', () => {
    expect(heatSegments([[1], [1, 2, 3], [Number.NaN, 5], [-1, 5]], 1000)).toEqual([]);
    expect(heatSegments([[1, 2]], 0)).toEqual([]);
    expect(heatSegments(null, 1000)).toEqual([]);
    expect(heatSegments(undefined, 1000)).toEqual([]);
  });
});
