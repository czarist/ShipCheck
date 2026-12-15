// `npm run i18n:format`: puts every src/locales/<tag>.json in canonical form (see tools/i18n-check/format.ts).
import { resolve } from 'node:path';
import { formatLocaleFiles } from '../tools/i18n-check/format.ts';

const { changed, errors } = formatLocaleFiles(resolve(import.meta.dirname, '../src/locales'), true);
for (const name of changed) console.log(`i18n:format rewrote ${name}`);
for (const error of errors) console.error(`i18n:format ${error}`);
if (changed.length === 0 && errors.length === 0)
  console.log('i18n:format all locale files are canonical');
process.exitCode = errors.length === 0 ? 0 : 1;
