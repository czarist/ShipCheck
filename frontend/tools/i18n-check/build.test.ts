// I18N-09: the built locales/ folder is the source folder, byte for byte.
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { afterAll, beforeEach, describe, expect, it } from 'vitest';
import { checkBuildLocales } from './build.ts';

const MANIFEST =
  '{\n  "version": 1,\n  "locales": [\n    { "tag": "en" },\n    { "tag": "pt-BR" }\n  ]\n}\n';
const roots: string[] = [];
afterAll(() => {
  for (const root of roots) rmSync(root, { recursive: true, force: true });
});

let source = '';
let built = '';
beforeEach(() => {
  const root = mkdtempSync(join(tmpdir(), 'shipcheck-build-'));
  roots.push(root);
  source = join(root, 'src');
  built = join(root, 'dist');
  mkdirSync(source);
  mkdirSync(built);
  for (const [name, text] of [
    ['index.json', MANIFEST],
    ['en.json', '{"a":"x"}\n'],
    ['pt-BR.json', '{"a":"y"}\n'],
  ] as const) {
    writeFileSync(join(source, name), text);
    writeFileSync(join(built, name), text);
  }
});

describe('I18N-09 built locales', () => {
  it('passes when every file is identical and nothing else is there', () => {
    expect(checkBuildLocales(source, built)).toEqual([]);
  });

  it('fails when the build has no locales folder', () => {
    expect(checkBuildLocales(source, join(built, 'missing'))[0]?.message).toContain(
      'no locales folder',
    );
  });

  it('fails on a missing file, a changed byte and an extra file', () => {
    rmSync(join(built, 'pt-BR.json'));
    writeFileSync(join(built, 'en.json'), '{"a":"x"}\r\n');
    writeFileSync(join(built, 'notes.txt'), 'x');
    const problems = checkBuildLocales(source, built).map(
      (p) => `${p.rule} ${p.key}: ${p.message}`,
    );
    expect(problems).toEqual([
      'I18N-09 en.json: built file differs from frontend/src/locales (it must be copied byte for byte)',
      'I18N-09 pt-BR.json: locale file missing from the build',
      'I18N-09 notes.txt: unexpected file in the build locales folder',
    ]);
  });
});
