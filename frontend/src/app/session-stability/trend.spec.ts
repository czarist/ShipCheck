import { describe, expect, it } from 'vitest';
import { formatLevel, minutesOf, secondsOf } from './format';
import { SLOTS, slotTimeMs, trendView } from './trend';

const ramp = (holes: readonly number[] = []): (number | null)[] =>
  Array.from({ length: SLOTS }, (_, slot) => (holes.includes(slot) ? null : 100 + slot * 10));

describe('slotTimeMs', () => {
  it('follows the formula of docs/session-stability.md 5.2', () => {
    expect(slotTimeMs(0, 300000, 3300000)).toBe(300000 + Math.floor(3300000 / 64));
    expect(slotTimeMs(31, 300000, 3300000)).toBe(300000 + Math.floor((63 * 3300000) / 64));
    expect(slotTimeMs(5, 0, 0)).toBe(0);
  });
});

describe('trendView', () => {
  it('places the 32 values on one line from the lowest to the highest and keeps every number as the document has it', () => {
    const view = trendView(ramp(), 300000, 3300000, null);
    expect(view.points).toHaveLength(SLOTS);
    expect(view.lines).toHaveLength(1);
    expect(view.min).toBe(100);
    expect(view.max).toBe(410);
    expect(view.points[0]!.value).toBe(100);
    expect(view.points[0]!.y).toBeGreaterThan(view.points[31]!.y!);
    expect(view.points[1]!.x).toBeGreaterThan(view.points[0]!.x);
    expect(view.step).toBeNull();
  });

  it('breaks the line at an empty slot and never fills it in', () => {
    const view = trendView(ramp([3, 4, 20]), 300000, 3300000, null);
    expect(view.lines).toHaveLength(3);
    expect(view.points[3]!.y).toBeNull();
    expect(view.points[3]!.value).toBeNull();
  });

  it('breaks the line at an empty first or last slot without leaving an empty line', () => {
    const view = trendView(ramp([0, 31]), 0, 3300000, null);
    expect(view.lines).toHaveLength(1);
    expect(view.lines[0]!.split(' ')).toHaveLength(30);
  });

  it('draws a flat series in the middle and a series without values as nothing', () => {
    const flat = trendView(
      Array.from({ length: SLOTS }, () => 5),
      0,
      1000,
      null,
    );
    expect(new Set(flat.points.map((point) => point.y)).size).toBe(1);
    const none = trendView(
      Array.from({ length: SLOTS }, () => null),
      0,
      1000,
      null,
    );
    expect(none.lines).toEqual([]);
    expect(none.min).toBeNull();
    expect(none.max).toBeNull();
  });

  it('puts the step at the slot of its time, kept inside the chart', () => {
    const analyzed = 3200000;
    const at = trendView(ramp(), 300000, analyzed, 300000 + 16 * 100000);
    expect(at.step?.slot).toBe(16);
    expect(at.step?.x).toBe(at.points[16]!.x);
    expect(trendView(ramp(), 300000, analyzed, 0).step?.slot).toBe(0);
    expect(trendView(ramp(), 300000, analyzed, 99999999).step?.slot).toBe(31);
    expect(trendView(ramp(), 300000, 0, 5000).step).toBeNull();
  });
});

describe('formatLevel', () => {
  it('writes bytes as a size, units as a number and keeps the sign of a negative rate', () => {
    expect(formatLevel(5242880, 'bytes', 'en')).toBe('5 MB');
    expect(formatLevel(-5242880, 'bytes', 'en')).toBe('-5 MB');
    expect(formatLevel(1234, 'count', 'en')).toBe('1,234');
    expect(formatLevel(-14, 'count', 'en')).toBe('-14');
    expect(formatLevel(0, 'count', 'pt-BR')).toBe('0');
  });

  it('turns milliseconds into minutes and seconds with one decimal', () => {
    expect(minutesOf(3300000)).toBe(55);
    expect(minutesOf(90000)).toBe(1.5);
    expect(secondsOf(10000)).toBe(10);
    expect(secondsOf(60001)).toBe(60);
  });
});
