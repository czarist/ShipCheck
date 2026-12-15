// The i18n check of docs/i18n.md (rules I18N-01 to I18N-08, I18N-10 and I18N-11) on the sources: `npm run i18n:check`.
// I18N-09 (the built locales/ equals src/locales) runs after the build, in scripts/check-build.ts.
import { resolve } from 'node:path';
import { formatProblems, loadInput, runChecks } from '../tools/i18n-check/check.ts';

const root = resolve(import.meta.dirname, '..');
const openapi = process.env['SHIPCHECK_OPENAPI'] ?? resolve(root, '../docs/api.openapi.yaml');
const problems = runChecks(loadInput(root, openapi));
console.log(formatProblems(problems));
process.exitCode = problems.length === 0 ? 0 : 1;
