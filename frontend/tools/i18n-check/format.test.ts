import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { afterAll, beforeEach, describe, expect, it } from 'vitest';
import { formatLocaleFiles } from './format.ts';

const roots: string[] = [];
afterAll(() => {
  for (const root of roots) rmSync(root, { recursive: true, force: true });
});

let dir = '';
beforeEach(() => {
  dir = mkdtempSync(join(tmpdir(), 'shipcheck-format-'));
  roots.push(dir);
});

const put = (name: string, text: string): void => writeFileSync(join(dir, name), text);
const read = (name: string): string => readFileSync(join(dir, name), 'utf8');

describe('formatLocaleFiles', () => {
  it('rewrites a file to the canonical form and leaves the manifest alone', () => {
    const manifest = '{ "version": 1, "locales": [ {"tag":"en"} ] }';
    put('index.json', manifest);
    put('en.json', '\uFEFF{\r\n    "b": {"y": "1", "x": "2"},\r\n    "a": {"k": "v"}\r\n}');
    const result = formatLocaleFiles(dir, true);
    expect(result).toEqual({ changed: ['en.json'], errors: [] });
    expect(read('en.json')).toBe(
      '{\n  "a": {\n    "k": "v"\n  },\n  "b": {\n    "x": "2",\n    "y": "1"\n  }\n}\n',
    );
    expect(read('index.json')).toBe(manifest);
    expect(formatLocaleFiles(dir, true)).toEqual({ changed: [], errors: [] });
  });

  it('only reports in check mode', () => {
    put('en.json', '{"b":"1","a":"2"}');
    expect(formatLocaleFiles(dir, false).changed).toEqual(['en.json']);
    expect(read('en.json')).toBe('{"b":"1","a":"2"}');
  });

  it('refuses invalid JSON and duplicate keys, and keeps formatting the other files', () => {
    put('en.json', '{"a": ');
    put('es.json', '{"a": "1", "a": "2"}');
    put('pt-BR.json', '{"b": "1", "a": "2"}');
    const result = formatLocaleFiles(dir, true);
    expect(result.changed).toEqual(['pt-BR.json']);
    expect(result.errors).toHaveLength(2);
    expect(result.errors[0]).toContain('en.json: unexpected character');
    expect(result.errors[1]).toBe('es.json: duplicate keys a; remove them first');
    expect(read('es.json')).toBe('{"a": "1", "a": "2"}');
  });
});
