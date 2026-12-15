// Loads the locale files, the OpenAPI document and the sources, runs the rules of docs/i18n.md and formats
// the result. The suite `i18n check` (i18n-check.test.ts) runs this against the real files; the rules'
// own tests feed it small inputs.
import { existsSync, readFileSync, readdirSync } from 'node:fs';
import { join } from 'node:path';
import { parseJson } from './json.ts';
import { readOpenApi } from './openapi.ts';
import {
  type AllowEntry,
  type CheckInput,
  EN,
  type LocaleFile,
  type Problem,
  RULES,
} from './rules.ts';
import { scanSources } from './sources.ts';

function readLocale(path: string, tag: string): LocaleFile {
  const text = readFileSync(path, 'utf8');
  try {
    const { value, duplicates } = parseJson(text);
    return { tag, text, parsed: value, parseError: undefined, duplicates };
  } catch (error) {
    return {
      tag,
      text,
      parsed: undefined,
      parseError: error instanceof Error ? error.message : String(error),
      duplicates: [],
    };
  }
}

function readAllowList(path: string): AllowEntry[] {
  if (!existsSync(path)) return [];
  const parsed = JSON.parse(readFileSync(path, 'utf8')) as {
    unused?: { key?: unknown; reason?: unknown }[];
  };
  return (parsed.unused ?? []).map((entry) => ({
    key: String(entry.key ?? ''),
    reason: typeof entry.reason === 'string' ? entry.reason : '',
  }));
}

/** Everything the rules need, read from the frontend folder and the OpenAPI document. */
export function loadInput(frontendRoot: string, openapiPath: string): CheckInput {
  const localeDir = join(frontendRoot, 'src/locales');
  const manifestPath = join(localeDir, 'index.json');
  let manifestText = '';
  let manifest: unknown;
  let manifestError: string | undefined;
  try {
    manifestText = readFileSync(manifestPath, 'utf8');
    manifest = parseJson(manifestText).value;
  } catch (error) {
    manifestError = error instanceof Error ? error.message : String(error);
  }

  const filesOnDisk = readdirSync(localeDir)
    .filter((name) => name.endsWith('.json') && name !== 'index.json')
    .map((name) => name.slice(0, -'.json'.length))
    .sort();
  const listed = ((manifest as { locales?: { tag?: unknown }[] } | undefined)?.locales ?? [])
    .map((entry) => (typeof entry?.tag === 'string' ? entry.tag : ''))
    .filter((tag) => tag !== '');
  const locales = new Map<string, LocaleFile>();
  for (const tag of new Set([EN, ...listed])) {
    if (filesOnDisk.includes(tag))
      locales.set(tag, readLocale(join(localeDir, `${tag}.json`), tag));
  }
  return {
    manifestText,
    manifest,
    manifestError,
    filesOnDisk,
    locales,
    openapi: readOpenApi(readFileSync(openapiPath, 'utf8')),
    scan: scanSources(frontendRoot),
    allowed: readAllowList(join(frontendRoot, 'i18n.check.json')),
  };
}

const compare = (a: string, b: string): number => (a < b ? -1 : a > b ? 1 : 0);

/** All problems of the given rules (default: all), sorted by rule, locale and key. */
export function runChecks(input: CheckInput, ruleIds?: readonly string[]): Problem[] {
  const problems = RULES.filter(
    (rule) => ruleIds === undefined || ruleIds.includes(rule.id),
  ).flatMap((rule) => rule.run(input));
  return problems.sort(
    (a, b) => compare(a.rule, b.rule) || compare(a.locale, b.locale) || compare(a.key, b.key),
  );
}

/** One line per problem, then the total (docs/i18n.md, "Failure output"). */
export function formatProblems(problems: readonly Problem[]): string {
  const lines = problems.map((p) => `${p.rule} [${p.locale}] ${p.key}: ${p.message}`);
  lines.push(`i18n check: ${problems.length} problem${problems.length === 1 ? '' : 's'}`);
  return lines.join('\n');
}
