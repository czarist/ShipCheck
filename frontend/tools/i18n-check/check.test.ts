// Reading the inputs from disk, running the rules and printing the result (docs/i18n.md "Failure output").
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { afterAll, describe, expect, it } from 'vitest';
import { formatProblems, loadInput, runChecks } from './check.ts';
import { EN_TREE, PT_TREE, clone, makeInput, setPath } from './fixtures/input.ts';
import { canonicalJson } from './json.ts';
import { RULES } from './rules.ts';

const OPENAPI = resolve(import.meta.dirname, '../../../docs/api.openapi.yaml');
const roots: string[] = [];
afterAll(() => {
  for (const root of roots) rmSync(root, { recursive: true, force: true });
});

const MANIFEST = {
  version: 1,
  locales: [
    { tag: 'en', name: 'English', dir: 'ltr' },
    { tag: 'pt-BR', name: 'Português (Brasil)', dir: 'ltr' },
  ],
};

function project(files: Record<string, string>): string {
  const root = mkdtempSync(join(tmpdir(), 'shipcheck-check-'));
  roots.push(root);
  const all = {
    'src/locales/index.json': `${JSON.stringify(MANIFEST, null, 2)}\n`,
    'src/locales/en.json': canonicalJson(EN_TREE),
    'src/locales/pt-BR.json': canonicalJson(PT_TREE),
    'src/app/x.ts':
      "@Component({ selector: 'x', template: `{{ 'app.title' | t }}` }) export class X {}\n",
    ...files,
  };
  for (const [name, text] of Object.entries(all)) {
    const path = join(root, name);
    mkdirSync(dirname(path), { recursive: true });
    writeFileSync(path, text);
  }
  return root;
}

describe('loadInput', () => {
  it('reads the manifest, every listed locale, the sources and the allow-list', () => {
    const input = loadInput(
      project({
        'i18n.check.json': JSON.stringify({
          unused: [{ key: 'app.*', reason: 'kept' }, { key: 'x' }, {}],
        }),
      }),
      OPENAPI,
    );
    expect([...input.locales.keys()]).toEqual(['en', 'pt-BR']);
    expect(input.manifestError).toBeUndefined();
    expect(input.filesOnDisk).toEqual(['en', 'pt-BR']);
    expect(input.openapi.errorCodes.length).toBeGreaterThan(0);
    expect(input.scan.keys.map((use) => use.key)).toEqual(['app.title']);
    expect(input.allowed).toEqual([
      { key: 'app.*', reason: 'kept' },
      { key: 'x', reason: '' },
      { key: '', reason: '' },
    ]);
  });

  it('has an empty allow-list when the file is absent or has no "unused"', () => {
    expect(loadInput(project({}), OPENAPI).allowed).toEqual([]);
    expect(loadInput(project({ 'i18n.check.json': '{}' }), OPENAPI).allowed).toEqual([]);
  });

  it('reads the enum label configuration of I18N-11, and the closed sets of the OpenAPI document', () => {
    const input = loadInput(
      project({
        'i18n.check.json': JSON.stringify({
          enumLabels: [
            { schema: 'Severity', prefix: 'results.severity' },
            { schema: 'HealthStatus', prefix: 'app.health', extra: ['checking', 'unknown'] },
            { schema: 3 },
          ],
          enumExempt: [{ schema: 'HealthStatus', reason: 'elsewhere' }, { schema: 'X' }],
        }),
      }),
      OPENAPI,
    );
    expect(input.enumLabels).toEqual([
      { schema: 'Severity', prefix: 'results.severity', extra: [] },
      { schema: 'HealthStatus', prefix: 'app.health', extra: ['checking', 'unknown'] },
      { schema: '3', prefix: '', extra: [] },
    ]);
    expect(input.enumExempt).toEqual([
      { schema: 'HealthStatus', reason: 'elsewhere' },
      { schema: 'X', reason: '' },
    ]);
    expect(input.openapi.enums.get('Severity')).toEqual([
      'critical',
      'high',
      'medium',
      'low',
      'info',
    ]);
    expect(input.openapi.enums.get('RunStatus')).toEqual([
      'queued',
      'running',
      'completed',
      'failed',
    ]);
    const none = loadInput(project({}), OPENAPI);
    expect([none.enumLabels, none.enumExempt]).toEqual([[], []]);
  });

  it('collects the enum schemas that the params of errors, violations and findings reference', () => {
    const { paramEnumSchemas, enums } = loadInput(project({}), OPENAPI).openapi;
    expect([...paramEnumSchemas].every((name) => enums.has(name))).toBe(true);
    expect(paramEnumSchemas.has('FindingParamSkipReason')).toBe(true);
    expect(paramEnumSchemas.has('FindingParamCause')).toBe(true);
    for (const resource of ['Severity', 'RunStatus', 'ErrorCode', 'ViolationCode', 'FindingCode'])
      expect(paramEnumSchemas.has(resource)).toBe(false);
  });

  it('keeps going when the manifest does not parse, and reports it', () => {
    const input = loadInput(project({ 'src/locales/index.json': '{' }), OPENAPI);
    expect(input.manifestError).toContain('expected a string key');
    expect([...input.locales.keys()]).toEqual(['en']);
    expect(formatProblems(runChecks(input, ['I18N-01']))).toContain('manifest cannot be read');
  });

  it('keeps a locale that does not parse, with its error and duplicates', () => {
    const input = loadInput(
      project({ 'src/locales/pt-BR.json': '{"a": {"b": "x", "b": "y"}}' }),
      OPENAPI,
    );
    expect(input.locales.get('pt-BR')?.duplicates).toEqual(['a.b']);
    const broken = loadInput(project({ 'src/locales/pt-BR.json': '{"a": ' }), OPENAPI);
    expect(broken.locales.get('pt-BR')?.parseError).toContain('unexpected character');
    expect(broken.locales.get('pt-BR')?.parsed).toBeUndefined();
  });

  it('lists files without an entry, and does not read a locale the manifest does not list', () => {
    const input = loadInput(
      project({ 'src/locales/es.json': canonicalJson({ app: { title: 'x' } }) }),
      OPENAPI,
    );
    expect(input.filesOnDisk).toEqual(['en', 'es', 'pt-BR']);
    expect([...input.locales.keys()]).toEqual(['en', 'pt-BR']);
    const missing = loadInput(
      project({
        'src/locales/index.json': `${JSON.stringify({ version: 1, locales: [...MANIFEST.locales, { tag: 'fr' }, { name: 'x' }] })}\n`,
      }),
      OPENAPI,
    );
    expect([...missing.locales.keys()]).toEqual(['en', 'pt-BR']);
  });
});

describe('runChecks and formatProblems', () => {
  const broken = (): ReturnType<typeof makeInput> => {
    const en = clone(EN_TREE);
    setPath(en, 'app.zzz', 'Extra');
    setPath(en, 'errors.zzz', 'x');
    const pt = clone(PT_TREE);
    setPath(pt, 'app.title', undefined);
    return makeInput({ en, pt });
  };

  it('sorts by rule, locale and key, and prints one line per problem and the total', () => {
    const problems = runChecks(broken());
    const order = problems.map((p) => `${p.rule}\u0000${p.locale}\u0000${p.key}`);
    expect(order).toEqual([...order].sort());
    const text = formatProblems(problems).split('\n');
    expect(text.at(-1)).toBe(`i18n check: ${problems.length} problems`);
    expect(text[0]).toBe('I18N-03 [pt-BR] app.title: key missing (en: "ShipCheck")');
    expect(text[1]).toBe('I18N-03 [pt-BR] app.zzz: key missing (en: "Extra")');
    expect(new Set(problems.map((p) => p.rule)).size).toBeGreaterThan(2);
  });

  it('runs only the requested rules, and every rule when none is requested', () => {
    expect(new Set(runChecks(broken(), ['I18N-06']).map((p) => p.rule))).toEqual(
      new Set(['I18N-06']),
    );
    expect(runChecks(makeInput())).toEqual([]);
    expect(RULES.map((rule) => rule.id)).toEqual([
      'I18N-01',
      'I18N-02',
      'I18N-03',
      'I18N-04',
      'I18N-05',
      'I18N-06',
      'I18N-07',
      'I18N-08',
      'I18N-10',
      'I18N-11',
    ]);
  });

  it('prints the documented failure output', () => {
    const lines = formatProblems([
      { rule: 'I18N-03', locale: 'pt-BR', key: 'settings.old_label', message: 'key not in en' },
      {
        rule: 'I18N-06',
        locale: '-',
        key: 'violations.validation.too_long',
        message: 'no key for ViolationCode in docs/api.openapi.yaml',
      },
    ]);
    expect(lines).toBe(
      'I18N-03 [pt-BR] settings.old_label: key not in en\nI18N-06 [-] violations.validation.too_long: no key for ViolationCode in docs/api.openapi.yaml\ni18n check: 2 problems',
    );
    expect(formatProblems([])).toBe('i18n check: 0 problems');
    expect(formatProblems([{ rule: 'I18N-01', locale: '-', key: 'k', message: 'm' }])).toBe(
      'I18N-01 [-] k: m\ni18n check: 1 problem',
    );
  });
});
