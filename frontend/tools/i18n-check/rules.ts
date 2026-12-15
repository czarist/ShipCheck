// The rules I18N-01 to I18N-08, I18N-10 and I18N-11 of docs/i18n.md ("The i18n check"; I18N-11 is the rule that
// decision 12 leaves to the task that introduces the labels of resource enums, F2). Each rule is a pure function
// of `CheckInput` that returns every problem it finds; I18N-09 (the build output) is in build.ts.
import { type MessageFormatElement, TYPE, parse } from '@formatjs/icu-messageformat-parser';
import { canonicalJson, flatten } from './json.ts';
import type { OpenApiInfo, ParamInfo } from './openapi.ts';
import type { SourceScan } from './sources.ts';

export interface Problem {
  readonly rule: string;
  /** A locale tag, or `-` when no locale applies. */
  readonly locale: string;
  readonly key: string;
  readonly message: string;
}

export interface LocaleFile {
  readonly tag: string;
  readonly text: string;
  readonly parsed: unknown;
  readonly parseError: string | undefined;
  readonly duplicates: readonly string[];
}

export interface AllowEntry {
  readonly key: string;
  readonly reason: string;
}

/** `i18n.check.json` "enumLabels": the enum schema of the OpenAPI document and the key prefix of its labels. */
export interface EnumLabelEntry {
  readonly schema: string;
  readonly prefix: string;
  /**
   * Key segments under the prefix that label states of the client, not values of the schema (for example
   * `checking` before the first health answer). They need a key like a value does, and are the only keys under
   * the prefix that no value explains.
   */
  readonly extra?: readonly string[];
}

/** `i18n.check.json` "enumExempt": an enum schema that is labelled elsewhere, with the reason. */
export interface EnumExemptEntry {
  readonly schema: string;
  readonly reason: string;
}

export interface CheckInput {
  readonly manifestText: string;
  /** The parsed manifest, or `undefined` when it could not be read. */
  readonly manifest: unknown;
  readonly manifestError: string | undefined;
  /** Tags that have a `<tag>.json` file in the locale folder. */
  readonly filesOnDisk: readonly string[];
  readonly locales: ReadonlyMap<string, LocaleFile>;
  readonly openapi: OpenApiInfo;
  readonly scan: SourceScan;
  readonly allowed: readonly AllowEntry[];
  readonly enumLabels: readonly EnumLabelEntry[];
  readonly enumExempt: readonly EnumExemptEntry[];
}

export const EN = 'en';
/** Namespaces whose keys are built from codes or used by the desktop, so they are exempt from "unused" (I18N-07). */
const EXEMPT_NAMESPACES: readonly string[] = [
  'menu',
  'dialog',
  'errors',
  'violations',
  'findings',
  'values',
  'backend',
  'fallback',
];
/** Namespaces in which the code-mapping service may build a key dynamically. */
const DYNAMIC_NAMESPACES: readonly string[] = [
  'errors',
  'violations',
  'findings',
  'values',
  'backend',
  'fallback',
];
const BACKEND_ARGS: ReadonlySet<string> = new Set([
  'attempt',
  'attempts',
  'exitCode',
  'restarts',
  'seconds',
  'status',
]);
const SEGMENT = /^[a-z][a-z0-9_]*$/;
const ARG_NAME = /^[a-z][A-Za-z0-9]*$/;
const HTML_TAG = /<[A-Za-z/!]/;
const CHARACTER_REFERENCE = /&(?:[A-Za-z][A-Za-z0-9]{1,31}|#[0-9]{1,7}|#[xX][0-9A-Fa-f]{1,6});/;
const DATE_STYLES: ReadonlySet<string> = new Set(['short', 'medium', 'long']);

const problem = (rule: string, locale: string, key: string, message: string): Problem => ({
  rule,
  locale,
  key,
  message,
});

/** String leaves of a locale file, `key path -> text`. */
export function stringLeaves(file: LocaleFile): Map<string, string> {
  const leaves = new Map<string, string>();
  if (file.parsed === undefined) return leaves;
  for (const [key, value] of flatten(file.parsed))
    if (typeof value === 'string') leaves.set(key, value);
  return leaves;
}

const enLeaves = (input: CheckInput): Map<string, string> => {
  const en = input.locales.get(EN);
  return en ? stringLeaves(en) : new Map();
};

const namespaceOf = (key: string): string => key.split('.')[0] ?? '';

// ---------------------------------------------------------------- ICU helpers

interface ArgumentUse {
  readonly kind: 'argument' | 'number' | 'date' | 'time' | 'select' | 'plural';
  readonly element: MessageFormatElement;
}

/** Parses with the allowed subset; throws the parser's error message otherwise. */
function parseIcu(message: string): MessageFormatElement[] {
  return parse(message, {
    ignoreTag: true,
    requiresOtherClause: true,
    shouldParseSkeletons: false,
  });
}

function walk(
  ast: readonly MessageFormatElement[],
  visit: (element: MessageFormatElement, depth: number) => void,
  depth = 1,
): void {
  for (const element of ast) {
    visit(element, depth);
    if (element.type === TYPE.select || element.type === TYPE.plural) {
      for (const option of Object.values(element.options)) walk(option.value, visit, depth + 1);
    }
  }
}

function argumentUses(ast: readonly MessageFormatElement[]): Map<string, ArgumentUse[]> {
  const uses = new Map<string, ArgumentUse[]>();
  const kinds: Partial<Record<TYPE, ArgumentUse['kind']>> = {
    [TYPE.argument]: 'argument',
    [TYPE.number]: 'number',
    [TYPE.date]: 'date',
    [TYPE.time]: 'time',
    [TYPE.select]: 'select',
    [TYPE.plural]: 'plural',
  };
  walk(ast, (element) => {
    const kind = kinds[element.type];
    if (kind !== undefined && 'value' in element) {
      uses.set(element.value, [...(uses.get(element.value) ?? []), { kind, element }]);
    }
  });
  return uses;
}

export const argumentNames = (message: string): ReadonlySet<string> | undefined => {
  try {
    return new Set(argumentUses(parseIcu(message)).keys());
  } catch {
    return undefined;
  }
};

// ---------------------------------------------------------------- I18N-01

export function checkManifest(input: CheckInput): Problem[] {
  const out: Problem[] = [];
  const add = (key: string, message: string, locale = '-'): number =>
    out.push(problem('I18N-01', locale, key, message));
  if (input.manifestError !== undefined) {
    add('locales/index.json', `manifest cannot be read: ${input.manifestError}`);
    return out;
  }
  if (
    input.manifestText.startsWith('\uFEFF') ||
    input.manifestText.includes('\r') ||
    !input.manifestText.endsWith('\n')
  ) {
    add('locales/index.json', 'manifest must be UTF-8 without BOM, LF, with a final newline');
  }
  const manifest = input.manifest as { version?: unknown; locales?: unknown } | null;
  if (manifest?.version !== 1) add('locales/index.json', 'manifest "version" must be 1');
  if (!Array.isArray(manifest?.locales) || manifest.locales.length === 0) {
    add('locales/index.json', 'manifest has no "locales"');
    return out;
  }
  const seen = new Set<string>();
  manifest.locales.forEach((raw: unknown, index: number) => {
    const entry = raw as { tag?: unknown; name?: unknown; dir?: unknown } | null;
    const tag = typeof entry?.tag === 'string' ? entry.tag : '';
    const where = tag === '' ? `locales[${index}]` : tag;
    if (!/^[a-z]{2,3}(-[A-Z][a-z]{3})?(-([A-Z]{2}|[0-9]{3}))?$/.test(tag))
      add(where, `"${tag}" is not a canonical tag (language[-Script][-REGION])`);
    else if (safe(() => Intl.getCanonicalLocales(tag)[0]) !== tag)
      add(where, `"${tag}" is not equal to its canonical form`);
    else if (safe(() => Intl.DateTimeFormat.supportedLocalesOf([tag]).length) === 0)
      add(where, `"${tag}" is not supported by Intl in this runtime`);
    if (seen.has(tag)) add(where, 'tag listed twice');
    seen.add(tag);
    if (index === 0 && tag !== EN) add(where, '"en" must be the first entry');
    if (entry?.dir !== 'ltr')
      add(where, '"dir" must be "ltr" (right-to-left is not supported in 0.1)');
    if (typeof entry?.name !== 'string' || entry.name.trim() === '')
      add(where, '"name" (the autonym) must not be empty');
    if (tag !== '' && !input.filesOnDisk.includes(tag))
      add(where, `locales/${tag}.json is missing`);
  });
  for (const tag of input.filesOnDisk)
    if (!seen.has(tag)) add(tag, `locales/${tag}.json has no entry in the manifest`);
  return out;
}

function safe<T>(run: () => T): T | undefined {
  try {
    return run();
  } catch {
    return undefined;
  }
}

// ---------------------------------------------------------------- I18N-02

export function checkFormat(input: CheckInput): Problem[] {
  const out: Problem[] = [];
  for (const [tag, file] of input.locales) {
    const add = (key: string, message: string): number =>
      out.push(problem('I18N-02', tag, key, message));
    const name = `locales/${tag}.json`;
    if (file.text.startsWith('\uFEFF')) add(name, 'file starts with a BOM');
    if (file.text.includes('\r')) add(name, 'file has CR characters (LF only)');
    if (file.parseError !== undefined) {
      add(name, `not valid JSON: ${file.parseError}`);
      continue;
    }
    for (const path of file.duplicates) add(path, 'duplicate key');
    if (typeof file.parsed !== 'object' || file.parsed === null || Array.isArray(file.parsed)) {
      add(name, 'the root must be an object');
      continue;
    }
    let structural = file.duplicates.length;
    for (const [key, value] of flatten(file.parsed)) {
      if (typeof value !== 'string') {
        add(key, 'leaves must be strings (no arrays, numbers, booleans or null; no empty objects)');
        structural++;
        continue;
      }
      const segments = key.split('.');
      if (segments.length < 2 || segments.length > 5)
        add(key, `a key has 2 to 5 segments, this one has ${segments.length}`);
      if (key.length > 100)
        add(key, `a key has at most 100 characters, this one has ${key.length}`);
      for (const segment of segments) {
        if (!SEGMENT.test(segment))
          add(key, `segment "${segment}" must be lower snake case (^[a-z][a-z0-9_]*$)`);
        else if (segment.length > 40) add(key, `segment "${segment}" has more than 40 characters`);
      }
    }
    const unsorted = findUnsorted(file.parsed);
    for (const path of unsorted) add(path, 'keys are not sorted in code unit order');
    if (
      structural === 0 &&
      unsorted.length === 0 &&
      file.text.replace(/\r/g, '') !== canonicalJson(file.parsed)
    ) {
      add(
        name,
        'not in canonical form (two-space indent, one final newline); run "npm run i18n:format"',
      );
    }
  }
  return out;
}

function findUnsorted(value: unknown, prefix = ''): string[] {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) return [];
  const keys = Object.keys(value);
  const out = keys.some((key, index) => index > 0 && (keys[index - 1] ?? '') > key)
    ? [prefix === '' ? '(root)' : prefix]
    : [];
  for (const key of keys)
    out.push(
      ...findUnsorted(
        (value as Record<string, unknown>)[key],
        prefix === '' ? key : `${prefix}.${key}`,
      ),
    );
  return out;
}

// ---------------------------------------------------------------- I18N-03

export function checkParity(input: CheckInput): Problem[] {
  const out: Problem[] = [];
  const en = enLeaves(input);
  for (const [tag, file] of input.locales) {
    if (tag === EN) continue;
    const own = stringLeaves(file);
    for (const [key, text] of en)
      if (!own.has(key)) out.push(problem('I18N-03', tag, key, `key missing (en: "${text}")`));
    for (const key of own.keys())
      if (!en.has(key)) out.push(problem('I18N-03', tag, key, 'key not in en'));
  }
  return out;
}

// ---------------------------------------------------------------- I18N-04

export function checkValues(input: CheckInput): Problem[] {
  const out: Problem[] = [];
  for (const [tag, file] of input.locales) {
    for (const [key, value] of stringLeaves(file)) {
      const add = (message: string): number => out.push(problem('I18N-04', tag, key, message));
      const namespace = namespaceOf(key);
      if (value === '') add('value is empty');
      if (value !== value.trim()) add('value has leading or trailing space');
      if (/[\u0000-\u001f\u007f\u0085\u2028\u2029]/.test(value))
        add('value has a control character or line break (single-line text only)');
      if (HTML_TAG.test(value)) add('value contains an HTML tag');
      if (CHARACTER_REFERENCE.test(value)) add('value contains a character reference (&...;)');
      if (namespace !== 'menu' && /&[\p{L}\p{N}]/u.test(value))
        add(
          '"&" before a letter or digit is a mnemonic and valid only in menu values; write "R & D"',
        );
      if (value.replace(/'[{}]'/g, '').includes("'"))
        add("ASCII apostrophe: write ’ (U+2019); ' is only for '{' and '}'");
      let ast: MessageFormatElement[];
      try {
        ast = parseIcu(value);
      } catch (error) {
        add(`invalid ICU message: ${error instanceof Error ? error.message : String(error)}`);
        continue;
      }
      let deepest = 0;
      walk(ast, (element, depth) => {
        deepest = Math.max(deepest, depth);
        if (element.type === TYPE.plural) {
          if (element.pluralType === 'ordinal') add('selectordinal is not allowed');
          if (element.offset !== 0) add('plural "offset:" is not allowed');
        }
        if (element.type === TYPE.number && element.style)
          add('number arguments take no style: use {name, number}');
        if ((element.type === TYPE.date || element.type === TYPE.time) && element.style) {
          if (typeof element.style !== 'string' || !DATE_STYLES.has(element.style))
            add('date and time styles are short, medium or long');
        }
        if (
          (namespace === 'menu' || namespace === 'dialog') &&
          element.type !== TYPE.literal &&
          element.type !== TYPE.argument
        ) {
          add('menu and dialog values are simple messages: text and {name} arguments only');
        }
      });
      if (deepest > 2) add('plural/select nesting is deeper than two levels');
    }
  }
  return out;
}

// ---------------------------------------------------------------- I18N-05

type Declared = ReadonlyMap<string, ParamInfo>;

function declaredFor(input: CheckInput, key: string): Declared | undefined {
  switch (namespaceOf(key)) {
    case 'errors':
      return input.openapi.errorParams;
    case 'violations':
      return input.openapi.violationParams;
    case 'findings':
      return input.openapi.findingParams;
    default:
      return undefined;
  }
}

export function checkArguments(input: CheckInput): Problem[] {
  const out: Problem[] = [];
  const en = enLeaves(input);
  for (const [tag, file] of input.locales) {
    const categories = safe(() => new Intl.PluralRules(tag).resolvedOptions().pluralCategories) ?? [
      'one',
      'other',
    ];
    for (const [key, value] of stringLeaves(file)) {
      const add = (message: string): number => out.push(problem('I18N-05', tag, key, message));
      let uses: Map<string, ArgumentUse[]>;
      try {
        uses = argumentUses(parseIcu(value));
      } catch {
        continue; // reported by I18N-04
      }
      const names = [...uses.keys()].sort();
      for (const name of names)
        if (!ARG_NAME.test(name)) add(`argument "${name}" must match ^[a-z][A-Za-z0-9]*$`);

      const reference = tag === EN ? undefined : en.get(key);
      const referenceNames = reference === undefined ? undefined : argumentNames(reference);
      if (referenceNames !== undefined) {
        const expected = [...referenceNames].sort().join(', ');
        if (expected !== names.join(', '))
          add(
            `arguments differ (en: ${expected || 'none'}; ${tag}: ${names.join(', ') || 'none'})`,
          );
      }
      for (const [name, list] of uses) {
        for (const use of list) {
          if (use.element.type === TYPE.plural) {
            const have = Object.keys(use.element.options);
            for (const category of categories)
              if (!have.includes(category))
                add(`plural "${name}" lacks the category "${category}" of ${tag}`);
          }
        }
      }
      const namespace = namespaceOf(key);
      if (namespace === 'fallback') {
        for (const name of names)
          if (name !== 'code') add(`fallback messages take only "code", not "${name}"`);
      } else if (namespace === 'backend') {
        for (const name of names)
          if (!BACKEND_ARGS.has(name))
            add(
              `argument "${name}" is not a backend-status param (${[...BACKEND_ARGS].join(', ')})`,
            );
      } else {
        const declared = declaredFor(input, key);
        if (declared) {
          for (const name of names) {
            const info = declared.get(name) ?? declared.get(name.replace(/Count$/, ''));
            const derived = !declared.has(name) && /Count$/.test(name) && info?.type === 'array';
            if (!declared.has(name) && !derived) {
              add(`argument "${name}" is not a param declared in docs/api.openapi.yaml`);
              continue;
            }
            const numeric =
              declared.get(name)?.type === 'integer' || declared.get(name)?.type === 'number';
            const kinds = (uses.get(name) ?? []).map((use) => use.kind);
            if (
              (numeric || derived) &&
              !kinds.every((kind) => kind === 'number' || kind === 'plural')
            ) {
              add(`numeric param "${name}" must be used with number or plural`);
            }
          }
        }
      }
    }
  }
  return out;
}

// ---------------------------------------------------------------- I18N-06

/** `apiKey` gives `api_key` (same rule as the app, tested for equality in the check's own tests). */
export const toSegment = (name: string): string =>
  name.replace(/([a-z0-9])([A-Z])/g, '$1_$2').toLowerCase();

export function expectedValueKeys(openapi: OpenApiInfo): Set<string> {
  const keys = new Set<string>();
  for (const params of [openapi.errorParams, openapi.violationParams, openapi.findingParams]) {
    for (const info of params.values()) {
      for (const value of info.enumValues ?? [])
        keys.add(`values.${toSegment(info.name)}.${toSegment(value)}`);
    }
  }
  return keys;
}

const FALLBACK_KEYS = [
  'fallback.error',
  'fallback.violation',
  'fallback.finding.title',
  'fallback.finding.description',
  'fallback.backend.title',
  'fallback.backend.description',
];

export function checkNamespaces(input: CheckInput): Problem[] {
  const out: Problem[] = [];
  const en = enLeaves(input);
  const add = (locale: string, key: string, message: string): number =>
    out.push(problem('I18N-06', locale, key, message));
  const under = (namespace: string): string[] =>
    [...en.keys()].filter((key) => key.startsWith(`${namespace}.`));

  const codeNamespace = (namespace: string, codes: readonly string[], catalogue: string): void => {
    for (const code of codes)
      if (!en.has(`${namespace}.${code}`))
        add('-', `${namespace}.${code}`, `no key for ${catalogue} in docs/api.openapi.yaml`);
    for (const key of under(namespace)) {
      if (!codes.includes(key.slice(namespace.length + 1)))
        add(EN, key, `key has no ${catalogue} in docs/api.openapi.yaml`);
    }
  };
  codeNamespace('errors', input.openapi.errorCodes, 'ErrorCode');
  codeNamespace('violations', input.openapi.violationCodes, 'ViolationCode');

  const finding = input.openapi.findingCodes;
  if (finding !== undefined) {
    for (const code of finding) {
      for (const part of ['title', 'description']) {
        if (!en.has(`findings.${code}.${part}`))
          add('-', `findings.${code}.${part}`, 'no key for FindingCode in docs/api.openapi.yaml');
      }
    }
    for (const key of under('findings')) {
      const match = /^findings\.(.+)\.(title|description|remediation)$/.exec(key);
      if (!match || !finding.includes(match[1] ?? ''))
        add(EN, key, 'key has no FindingCode in docs/api.openapi.yaml');
    }
  }

  const wantedValues = expectedValueKeys(input.openapi);
  for (const key of wantedValues)
    if (!en.has(key)) add('-', key, 'no key for an enum-typed param in docs/api.openapi.yaml');
  for (const key of under('values'))
    if (!wantedValues.has(key)) add(EN, key, 'key has no enum value in docs/api.openapi.yaml');

  const names = new Map<string, Set<string>>();
  for (const key of under('backend')) {
    const segments = key.split('.');
    if (segments.length !== 3) {
      add(EN, key, 'backend keys are backend.<name>.title and backend.<name>.description');
      continue;
    }
    names.set(
      segments[1] ?? '',
      (names.get(segments[1] ?? '') ?? new Set()).add(segments[2] ?? ''),
    );
  }
  for (const [name, parts] of names) {
    for (const part of ['title', 'description'])
      if (!parts.has(part)) add(EN, `backend.${name}.${part}`, 'missing part of a backend status');
    for (const part of parts)
      if (part !== 'title' && part !== 'description')
        add(EN, `backend.${name}.${part}`, 'only title and description are allowed');
  }
  for (const key of FALLBACK_KEYS)
    if (!en.has(key)) add(EN, key, 'required fallback key is missing');
  return out;
}

// ---------------------------------------------------------------- I18N-07

export function matchesAllowed(pattern: string, key: string): boolean {
  return pattern.endsWith('.*') ? key.startsWith(pattern.slice(0, -1)) : pattern === key;
}

export function checkKeyUse(input: CheckInput): Problem[] {
  const out: Problem[] = [];
  const add = (locale: string, key: string, message: string): number =>
    out.push(problem('I18N-07', locale, key, message));
  const en = enLeaves(input);

  for (const use of input.scan.keys)
    if (!en.has(use.key)) add('-', use.key, `key is used in ${use.where} but is not in en`);
  for (const use of input.scan.dynamic)
    add('-', use.where, `${use.detail}; only the code-mapping service may build keys`);
  for (const { head, where } of input.scan.dynamicHeads) {
    if (!DYNAMIC_NAMESPACES.some((namespace) => head.startsWith(`${namespace}.`))) {
      add('-', where, `dynamic key "${head}\${...}" is outside ${DYNAMIC_NAMESPACES.join(', ')}`);
    }
  }

  for (const entry of input.allowed) {
    if (entry.reason.trim() === '') add('-', entry.key, 'allow-list entry has no reason');
    if (entry.key.slice(0, -1).includes('*'))
      add('-', entry.key, 'allow-list: "*" is allowed only as the last segment');
    else if (![...en.keys()].some((key) => matchesAllowed(entry.key, key)))
      add('-', entry.key, 'allow-list entry matches no key');
  }

  const used = new Set(input.scan.keys.map((use) => use.key));
  for (const key of en.keys()) {
    if (used.has(key) || EXEMPT_NAMESPACES.includes(namespaceOf(key))) continue;
    if (input.allowed.some((entry) => matchesAllowed(entry.key, key))) continue;
    add(
      EN,
      key,
      'key is not used by any template or code (remove it, or list it with a reason in frontend/i18n.check.json)',
    );
  }
  return out;
}

// ---------------------------------------------------------------- I18N-08

export function checkTemplates(input: CheckInput): Problem[] {
  return input.scan.issues.map((issue) => problem('I18N-08', '-', issue.where, issue.message));
}

// ---------------------------------------------------------------- I18N-11

/** The code catalogues, labelled by the namespaces `errors`, `violations` and `findings` (rule I18N-05). */
const CATALOGUE_ENUM_SCHEMAS: ReadonlySet<string> = new Set([
  'ErrorCode',
  'ViolationCode',
  'FindingCode',
]);

/**
 * Labels of enums that are fields of a resource (docs/i18n.md decision 12): every value of a configured enum
 * schema has a key `<prefix>.<value>` in `en` (the other locales follow by I18N-03), no key under the prefix
 * lacks a value, and no enum schema of the OpenAPI document is left without labels or an exemption.
 */
export function checkEnumLabels(input: CheckInput): Problem[] {
  const out: Problem[] = [];
  const en = enLeaves(input);
  const add = (key: string, message: string, locale = '-'): number =>
    out.push(problem('I18N-11', locale, key, message));
  const covered = new Set<string>();

  for (const entry of input.enumLabels) {
    covered.add(entry.schema);
    const values = input.openapi.enums.get(entry.schema);
    if (values === undefined) {
      add(entry.schema, 'schema has no closed set of strings in docs/api.openapi.yaml');
      continue;
    }
    const valueKeys = new Set(values.map((value) => `${entry.prefix}.${toSegment(value)}`));
    const wanted = new Set([
      ...valueKeys,
      ...(entry.extra ?? []).map((segment) => `${entry.prefix}.${segment}`),
    ]);
    for (const key of wanted)
      if (!en.has(key))
        add(
          key,
          valueKeys.has(key)
            ? `no label for a value of ${entry.schema} in docs/api.openapi.yaml`
            : 'no label for the client state listed in "extra" of frontend/i18n.check.json',
        );
    for (const key of en.keys())
      if (key.startsWith(`${entry.prefix}.`) && !wanted.has(key))
        add(key, `key has no value of ${entry.schema} in docs/api.openapi.yaml`, EN);
  }

  for (const entry of input.enumExempt) {
    covered.add(entry.schema);
    if (entry.reason.trim() === '') add(entry.schema, 'enum exemption has no reason');
    if (!input.openapi.enums.has(entry.schema))
      add(entry.schema, 'exempt schema has no closed set of strings in docs/api.openapi.yaml');
  }

  for (const schema of input.openapi.enums.keys()) {
    if (
      covered.has(schema) ||
      CATALOGUE_ENUM_SCHEMAS.has(schema) ||
      input.openapi.paramEnumSchemas.has(schema)
    )
      continue;
    add(
      schema,
      'enum has no labels: list it in "enumLabels" (or "enumExempt" with a reason) in frontend/i18n.check.json',
    );
  }
  return out;
}

// ---------------------------------------------------------------- I18N-10

export function checkMenusAndDialogs(input: CheckInput): Problem[] {
  const out: Problem[] = [];
  for (const [tag, file] of input.locales) {
    const add = (key: string, message: string): number =>
      out.push(problem('I18N-10', tag, key, message));
    const leaves = stringLeaves(file);
    const menus = new Map<string, Map<string, string>>();
    const groups = new Set<string>();
    const hasTitle = new Set<string>();

    for (const [key, value] of leaves) {
      const segments = key.split('.');
      const namespace = segments[0];
      if (namespace !== 'menu' && namespace !== 'dialog') continue;
      if (segments.length !== 3) {
        add(
          key,
          `${namespace} keys have exactly three segments (${namespace}.<${namespace === 'menu' ? 'menu' : 'group'}>.<name>)`,
        );
        continue;
      }
      const group = `${namespace}.${segments[1]}`;
      groups.add(group);
      if (segments[2] === 'title') hasTitle.add(group);
      if (namespace === 'dialog' && segments[1] === 'fatal')
        add(key, 'dialog.fatal.* belongs to the desktop bootstrap catalogue, not here');
      if (namespace === 'dialog' && segments[2] === 'select' && /[_&]/.test(value))
        add(key, 'a dialog "select" value is a native button label and has no "_" or "&"');
      if (namespace === 'menu')
        menus.set(group, (menus.get(group) ?? new Map()).set(segments[2] ?? '', value));
    }
    for (const group of groups)
      if (!hasTitle.has(group)) add(`${group}.title`, `${group} has no title`);

    const mnemonicOf = (key: string, value: string): string | undefined => {
      const rest = value.replace(/&&/g, '');
      const marks = [...rest.matchAll(/&(.?)/gu)];
      for (const mark of marks)
        if (!/^[\p{L}\p{N}]$/u.test(mark[1] ?? ''))
          add(
            key,
            '"&" must be followed by a letter or digit (write "&&" for a literal ampersand)',
          );
      if (marks.length > 1) add(key, 'a value has at most one mnemonic');
      const letter = marks[0]?.[1];
      return letter === undefined ? undefined : letter.toLowerCase();
    };
    const claim = (used: Map<string, string>, key: string, value: string): void => {
      const letter = mnemonicOf(key, value);
      if (letter === undefined) return;
      const other = used.get(letter);
      if (other !== undefined)
        add(key, `mnemonic "${letter.toUpperCase()}" already used by ${other}`);
      else used.set(letter, key);
    };
    const barTitles = new Map<string, string>();
    for (const [group, items] of menus) {
      const own = new Map<string, string>();
      for (const [name, value] of items) {
        if (name === 'title') claim(barTitles, `${group}.title`, value);
        else claim(own, `${group}.${name}`, value);
      }
    }
  }
  return out;
}

export const RULES: readonly {
  readonly id: string;
  readonly title: string;
  readonly run: (input: CheckInput) => Problem[];
}[] = [
  { id: 'I18N-01', title: 'manifest and files', run: checkManifest },
  { id: 'I18N-02', title: 'file format', run: checkFormat },
  { id: 'I18N-03', title: 'key parity', run: checkParity },
  { id: 'I18N-04', title: 'values', run: checkValues },
  { id: 'I18N-05', title: 'arguments', run: checkArguments },
  { id: 'I18N-06', title: 'code namespaces', run: checkNamespaces },
  { id: 'I18N-07', title: 'key use', run: checkKeyUse },
  { id: 'I18N-08', title: 'templates', run: checkTemplates },
  { id: 'I18N-10', title: 'menus and dialogs', run: checkMenusAndDialogs },
  { id: 'I18N-11', title: 'enum labels', run: checkEnumLabels },
];
