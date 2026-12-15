import { describe, expect, it } from 'vitest';
import { canonicalJson, flatten, parseJson, sortKeys } from './json.ts';

describe('parseJson', () => {
  it('reads every JSON value type', () => {
    const { value, duplicates } = parseJson(
      ' {"a": [1, -2.5e3, true, false, null, "x\\n\\u00e9"], "b": {"c": {}}, "d": []} ',
    );
    expect(value).toEqual({ a: [1, -2500, true, false, null, 'x\né'], b: { c: {} }, d: [] });
    expect(duplicates).toEqual([]);
  });

  it('reports duplicate keys with their dotted path, and keeps the last value', () => {
    const { value, duplicates } = parseJson('{"a": {"b": 1, "b": 2}, "c": 1, "c": 2}');
    expect(duplicates).toEqual(['a.b', 'c']);
    expect(value).toEqual({ a: { b: 2 }, c: 2 });
  });

  it.each([
    ['', 'unexpected character'],
    ['{', 'expected a string key'],
    ['{"a" 1}', 'expected ":"'],
    ['{"a": 1,}', 'expected a string key'],
    ['{"a": 1 "b": 2}', 'expected "," or "}"'],
    ['[1 2]', 'expected "," or "]"'],
    ['[1,', 'unexpected character'],
    ['"open', 'unterminated string'],
    ['{"a": 01}', 'expected "," or "}"'],
    ['{"a": tru}', 'unexpected character'],
    ['{} {}', 'unexpected content after the value'],
  ])('rejects %j', (text, message) => {
    expect(() => parseJson(text)).toThrow(message);
  });

  it('rejects a control character and a bad escape inside a string', () => {
    expect(() => parseJson('"a\tb"')).toThrow();
    expect(() => parseJson('"a\\qb"')).toThrow();
  });
});

describe('canonical form', () => {
  it('sorts keys in code unit order at every depth, with two spaces and one final newline', () => {
    expect(canonicalJson({ b: { z: '1', a: '2' }, B: 'x', a: ['q', { y: 1, x: 2 }] })).toBe(
      '{\n  "B": "x",\n  "a": [\n    "q",\n    {\n      "x": 2,\n      "y": 1\n    }\n  ],\n  "b": {\n    "a": "2",\n    "z": "1"\n  }\n}\n',
    );
    expect(sortKeys('text')).toBe('text');
    expect(sortKeys(null)).toBeNull();
  });
});

describe('flatten', () => {
  it('flattens objects to dotted keys, keeping non-object and empty-object leaves', () => {
    expect([...flatten({ a: { b: 'x', c: 1, d: {}, e: ['y'], f: null } }).entries()]).toEqual([
      ['a.b', 'x'],
      ['a.c', 1],
      ['a.d', {}],
      ['a.e', ['y']],
      ['a.f', null],
    ]);
    expect(flatten({}).size).toBe(0);
    expect([...flatten([1]).entries()]).toEqual([['', [1]]]);
  });
});
