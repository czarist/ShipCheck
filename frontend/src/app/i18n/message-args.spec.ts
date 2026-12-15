import { describe, expect, it } from 'vitest';
import { type ArgsContext, toMessageArgs, toSegment } from './message-args';

const labels: Record<string, string> = {
  'values.kind.audio_clip': 'Audio clip',
  'values.kind.png': 'PNG image',
};

const ctx = (overrides: Partial<ArgsContext> = {}): ArgsContext => ({
  tag: 'en',
  label: (param, value) => labels[`values.${param}.${value}`],
  dateParams: ['since', 'seenAt'],
  ...overrides,
});

describe('toMessageArgs: bidi isolation of text from analyzed files', () => {
  it('puts the strings that are not labels in an isolate, in lists too, and leaves labels, numbers and dates alone', () => {
    const args = toMessageArgs(
      {
        path: 'a\u{202E}b.txt',
        paths: ['x', 'y'],
        kind: 'png',
        n: 3,
        since: '2026-12-15T10:00:00Z',
      },
      ctx({ isolateStrings: true }),
    );
    expect(args['path']).toBe('\u{2068}a\u{202E}b.txt\u{2069}');
    expect(args['paths']).toBe('\u{2068}x\u{2069} and \u{2068}y\u{2069}');
    expect(args['kind']).toBe('PNG image');
    expect(args['n']).toBe(3);
    expect(args['since']).toBeInstanceOf(Date);
  });

  it('cannot be closed early by a pop in the text: U+2069 followed by U+202E stays inside the isolate', () => {
    const hostile = 'a\u{2069}\u{202E}b.txt';
    const args = toMessageArgs(
      { path: hostile, paths: [hostile, 'y'] },
      ctx({ isolateStrings: true }),
    );
    expect(args['path']).toBe('\u{2068}a\u{FFFD}\u{202E}b.txt\u{2069}');
    expect(args['paths']).toBe('\u{2068}a\u{FFFD}\u{202E}b.txt\u{2069} and \u{2068}y\u{2069}');
    for (const value of [args['path'], args['paths']])
      expect(String(value).match(/\u{2069}/gu)).toHaveLength(
        String(value).match(/\u{2068}/gu)?.length ?? 0,
      );
  });

  it('isolates nothing by default (errors and violations carry no text from a file)', () => {
    expect(toMessageArgs({ path: 'a.txt' }, ctx())['path']).toBe('a.txt');
  });
});

describe('toSegment', () => {
  it.each([
    ['apiKey', 'api_key'],
    ['baseUrl', 'base_url'],
    ['AudioClip', 'audio_clip'],
    ['maxRetries2Go', 'max_retries2_go'],
    ['already_snake', 'already_snake'],
    ['PNG', 'png'],
    ['x', 'x'],
  ])('%s -> %s', (name, segment) => {
    expect(toSegment(name)).toBe(segment);
  });
});

describe('toMessageArgs (docs/i18n.md, "From API params to arguments")', () => {
  it('passes strings and numbers, and writes booleans as "true" or "false"', () => {
    expect(
      toMessageArgs({ path: 'a/b.png', max: 5, ratio: 0.5, flag: true, off: false }, ctx()),
    ).toEqual({
      path: 'a/b.png',
      max: 5,
      ratio: 0.5,
      flag: 'true',
      off: 'false',
    });
  });

  it('replaces an enum-typed value by its label when the key exists, and keeps the raw value otherwise', () => {
    expect(toMessageArgs({ kind: 'audio_clip' }, ctx())).toEqual({ kind: 'Audio clip' });
    expect(toMessageArgs({ kind: 'AudioClip' }, ctx())).toEqual({ kind: 'Audio clip' });
    expect(toMessageArgs({ kind: 'PNG' }, ctx())).toEqual({ kind: 'PNG image' });
    expect(toMessageArgs({ kind: 'video' }, ctx())).toEqual({ kind: 'video' });
    expect(toMessageArgs({ kind: 'not an identifier' }, ctx())).toEqual({
      kind: 'not an identifier',
    });
  });

  it('never parses values as message syntax', () => {
    expect(toMessageArgs({ path: '{evil, plural, other {x}}' }, ctx())).toEqual({
      path: '{evil, plural, other {x}}',
    });
  });

  it('turns date-time params into Date objects, and keeps an unparsable value as text', () => {
    const args = toMessageArgs({ since: '2026-03-04T10:20:30Z', seenAt: 'yesterday' }, ctx());
    expect(args['since']).toEqual(new Date('2026-03-04T10:20:30Z'));
    expect(args['seenAt']).toBe('yesterday');
  });

  it('takes the date-time params of the contract when none are given', () => {
    expect(
      toMessageArgs({ since: '2026-03-04T10:20:30Z' }, ctx({ dateParams: undefined })),
    ).toEqual({
      since: '2026-03-04T10:20:30Z',
    });
  });

  it('joins lists with the locale conjunction and adds <name>Count', () => {
    expect(toMessageArgs({ paths: ['a', 'b', 'c'] }, ctx())).toEqual({
      paths: 'a, b, and c',
      pathsCount: 3,
    });
    expect(toMessageArgs({ paths: ['a', 'b', 'c'] }, ctx({ tag: 'pt-BR' }))).toEqual({
      paths: 'a, b e c',
      pathsCount: 3,
    });
    expect(toMessageArgs({ paths: ['a'] }, ctx())).toEqual({ paths: 'a', pathsCount: 1 });
  });

  it('formats numbers and dates inside a list, and labels enum values', () => {
    expect(toMessageArgs({ sizes: [1500, 2] }, ctx())).toEqual({
      sizes: '1,500 and 2',
      sizesCount: 2,
    });
    expect(toMessageArgs({ since: ['2026-03-04T10:20:30Z'] }, ctx())).toEqual({
      since: '2026-03-04T10:20:30.000Z',
      sinceCount: 1,
    });
    expect(toMessageArgs({ kind: ['audio_clip', 'png'] }, ctx())).toEqual({
      kind: 'Audio clip and PNG image',
      kindCount: 2,
    });
  });

  it('gives only <name>Count for an empty list or a list of objects, and drops objects and null', () => {
    expect(toMessageArgs({ none: [], things: [{ a: 1 }, { a: 2 }] }, ctx())).toEqual({
      noneCount: 0,
      thingsCount: 2,
    });
    expect(toMessageArgs({ nested: { a: 1 }, nothing: null, undef: undefined }, ctx())).toEqual({});
  });
});
