import { describe, expect, it } from 'vitest';
import type { AudioCuesCue } from '../api/models';
import {
  firstUncoveredSlot,
  secondsOfMs,
  timelineSlots,
  uncoveredMarks,
  uncoveredOf,
} from './series';

const flat = (value: number): number[] => Array<number>(16).fill(value);

describe('series of Audio Cues', () => {
  it('divides the session into 16 slots with the span of each and the share of the scale', () => {
    const audio = flat(0);
    audio[0] = 4;
    audio[3] = 2;
    const uncovered = flat(0);
    uncovered[3] = 1;
    const { slots, scale } = timelineSlots({ audio, uncovered }, 16000);
    expect(slots).toHaveLength(16);
    expect(scale).toBe(4);
    expect(slots[0]).toMatchObject({ fromMs: 0, toMs: 1000, audioShare: 1, uncoveredShare: 0 });
    expect(slots[3]).toMatchObject({
      fromMs: 3000,
      toMs: 4000,
      audioShare: 0.5,
      uncoveredShare: 0.25,
    });
    expect(slots[15]?.toMs).toBe(16000);
    expect(firstUncoveredSlot(slots)?.slot).toBe(3);
  });

  it('has no slots without a timeline and no first gap when nothing is uncovered', () => {
    expect(timelineSlots(null, 1000)).toEqual({ slots: [], scale: 0 });
    expect(
      firstUncoveredSlot(timelineSlots({ audio: flat(1), uncovered: flat(0) }, 0).slots),
    ).toBeNull();
  });

  it('treats a count that is not a whole number as 0, never a NaN', () => {
    const audio = flat(1) as unknown[];
    audio[0] = 'x';
    audio[1] = -3;
    audio[2] = Number.NaN;
    const { slots } = timelineSlots({ audio, uncovered: flat(0) } as never, Number.NaN);
    expect(slots.slice(0, 4).map((slot) => slot.audio)).toEqual([0, 0, 0, 1]);
    expect(slots[0]).toMatchObject({ fromMs: 0, toMs: 0 });
  });

  it('puts the uncovered times of all cues in time order, once each, over the span of the session', () => {
    const cues = [
      { uncoveredMs: [30000, 10000] },
      { uncoveredMs: [10000, 60000] },
      { uncoveredMs: null },
      { uncoveredMs: [-5, Number.NaN] },
    ] as unknown as AudioCuesCue[];
    expect(uncoveredMarks(cues, 40000)).toEqual([
      { ms: 10000, left: 25 },
      { ms: 30000, left: 75 },
      { ms: 60000, left: 100 },
    ]);
    expect(uncoveredMarks(cues, 0).map((mark) => mark.left)).toEqual([0, 0, 0]);
  });

  it('adds the missed and the direction-lost occurrences, or says it was not computed', () => {
    expect(uncoveredOf({ missed: 2, directionLost: 3 } as AudioCuesCue)).toBe(5);
    expect(uncoveredOf({ missed: null, directionLost: 3 } as AudioCuesCue)).toBeNull();
    expect(uncoveredOf({ missed: 1, directionLost: null } as AudioCuesCue)).toBeNull();
  });

  it('writes seconds with one decimal', () => {
    expect(secondsOfMs(58000)).toBe(58);
    expect(secondsOfMs(1250)).toBe(1.3);
    expect(secondsOfMs(-1)).toBe(0);
  });
});
