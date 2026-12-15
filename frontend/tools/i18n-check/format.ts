// `npm run i18n:format`: rewrites every `<tag>.json` of the locale folder to the canonical form of
// docs/i18n.md "File format" (sorted keys, two-space indent, LF, one final newline). The manifest
// (`index.json`) is not touched: its entries are ordered on purpose (`en` first).
import { readFileSync, readdirSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { canonicalJson, parseJson } from './json.ts';

export interface FormatResult {
  /** Files whose text is not canonical (rewritten when `write` is true). */
  readonly changed: string[];
  /** Files that cannot be formatted: invalid JSON or duplicate keys (a rewrite would silently drop one). */
  readonly errors: string[];
}

export function formatLocaleFiles(localeDir: string, write: boolean): FormatResult {
  const changed: string[] = [];
  const errors: string[] = [];
  const names = readdirSync(localeDir)
    .filter((name) => name.endsWith('.json') && name !== 'index.json')
    .sort();
  for (const name of names) {
    const path = join(localeDir, name);
    const text = readFileSync(path, 'utf8')
      .replace(/^\uFEFF/, '')
      .replace(/\r\n?/g, '\n');
    let parsed;
    try {
      parsed = parseJson(text);
    } catch (error) {
      errors.push(`${name}: ${error instanceof Error ? error.message : String(error)}`);
      continue;
    }
    if (parsed.duplicates.length > 0) {
      errors.push(`${name}: duplicate keys ${parsed.duplicates.join(', ')}; remove them first`);
      continue;
    }
    const canonical = canonicalJson(parsed.value);
    if (canonical === readFileSync(path, 'utf8')) continue;
    changed.push(name);
    if (write) writeFileSync(path, canonical);
  }
  return { changed, errors };
}
