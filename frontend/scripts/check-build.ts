// Right after the production build: I18N-09 (the built locales/ equals src/locales) and the static checks of
// the build output against the CSP of docs/desktop.md 5.3. The browser test proves the CSP at run time.
import { resolve } from 'node:path';
import { checkBuildLocales } from '../tools/i18n-check/build.ts';
import { formatProblems } from '../tools/i18n-check/check.ts';
import { inspectBuild } from '../tools/build/build-output.ts';

const root = resolve(import.meta.dirname, '..');
const buildRoot = resolve(root, 'dist/shipcheck/browser');

const locales = checkBuildLocales(resolve(root, 'src/locales'), resolve(buildRoot, 'locales'));
const output = inspectBuild(buildRoot);
console.log(formatProblems(locales));
for (const problem of output) console.log(`build output: ${problem}`);
console.log(`build output: ${output.length} problem${output.length === 1 ? '' : 's'}`);
process.exitCode = locales.length === 0 && output.length === 0 ? 0 : 1;
