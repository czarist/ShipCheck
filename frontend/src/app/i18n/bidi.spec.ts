import { describe, expect, it } from 'vitest';
import { isolate, neutralize } from './bidi';

const FSI = '\u{2068}';
const PDI = '\u{2069}';
const RLO = '\u{202E}';

describe('isolate', () => {
  it('wraps text in a first strong isolate and its pop, so it cannot reorder the text around it', () => {
    expect(isolate('abc')).toBe(`${FSI}abc${PDI}`);
    expect(isolate('')).toBe(`${FSI}${PDI}`);
  });

  it('keeps an override or embedding control inside the isolate', () => {
    const wrapped = isolate(`evil${RLO}gnp.exe`);
    expect(wrapped.startsWith(FSI)).toBe(true);
    expect(wrapped.endsWith(PDI)).toBe(true);
    expect(wrapped).toContain(RLO);
  });

  it('cannot be closed early: a pop in the text is replaced, so the override after it stays inside', () => {
    const wrapped = isolate(`a${PDI}${RLO}b`);
    expect(wrapped).toBe(`${FSI}a\u{FFFD}${RLO}b${PDI}`);
    // The only isolate controls left are the two that isolate() adds.
    expect(wrapped.match(/[\u{2066}-\u{2069}]/gu)).toEqual([FSI, PDI]);
  });

  it.each(['\u{2066}', '\u{2067}', '\u{2068}', '\u{2069}'])(
    'replaces the isolate control U+%s in the text',
    (control) => {
      expect(isolate(`x${control}y`)).toBe(`${FSI}x\u{FFFD}y${PDI}`);
    },
  );
});

describe('neutralize', () => {
  it('replaces each of U+2066 to U+2069 with U+FFFD and leaves everything else as it is', () => {
    expect(neutralize('\u{2066}\u{2067}\u{2068}\u{2069}')).toBe('\u{FFFD}\u{FFFD}\u{FFFD}\u{FFFD}');
    expect(neutralize(`/tmp/<b>x</b>${RLO}fdp.exe`)).toBe(`/tmp/<b>x</b>${RLO}fdp.exe`);
    expect(neutralize('')).toBe('');
  });
});
