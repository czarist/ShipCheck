// The suite `i18n check` of docs/i18n.md: rules I18N-01 to I18N-08, I18N-10 and I18N-11 against the real locale files,
// the real OpenAPI document and the real sources. I18N-09 needs the production build and runs in
// scripts/check-build.ts right after `ng build`.
import { resolve } from 'node:path';
import { beforeAll, describe, expect, it } from 'vitest';
import { formatProblems, loadInput, runChecks } from './check.ts';
import { RULES, type CheckInput } from './rules.ts';

const FRONTEND = resolve(import.meta.dirname, '../..');
const OPENAPI = resolve(FRONTEND, '../docs/api.openapi.yaml');

describe('i18n check', () => {
  let input: CheckInput;
  beforeAll(() => {
    input = loadInput(FRONTEND, OPENAPI);
  });

  it('reads at least en and one more locale, and the API catalogues', () => {
    expect(input.locales.has('en')).toBe(true);
    expect(input.locales.size).toBeGreaterThanOrEqual(2);
    expect(input.openapi.errorCodes.length).toBeGreaterThan(0);
    expect(input.openapi.violationCodes.length).toBeGreaterThan(0);
    expect(input.scan.templates.length).toBeGreaterThan(0);
  });

  for (const rule of RULES) {
    it(`${rule.id}: ${rule.title}`, () => {
      const problems = runChecks(input, [rule.id]);
      expect(formatProblems(problems)).toBe('i18n check: 0 problems');
    });
  }
});
