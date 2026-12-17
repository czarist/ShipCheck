// Locale tags and the manifest (docs/i18n.md "Locales", "Manifest", "Resolving a tag").

export interface LocaleEntry {
  tag: string;
  name: string;
  dir: string;
}

export interface LocaleManifest {
  version: 1;
  locales: LocaleEntry[];
}

export class ManifestError extends Error {}

const TAG_SHAPE = /^[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8})*$/;

/** Validates the parsed JSON of `locales/index.json`; an unusable manifest is `renderer_missing`. */
export function parseManifest(json: unknown): LocaleManifest {
  if (typeof json !== 'object' || json === null) throw new ManifestError('manifest is not an object');
  const { version, locales } = json as { version?: unknown; locales?: unknown };
  if (version !== 1) throw new ManifestError(`unsupported manifest version: ${String(version)}`);
  if (!Array.isArray(locales) || locales.length === 0) {
    throw new ManifestError('manifest has no locales');
  }
  const entries: LocaleEntry[] = locales.map((item: unknown) => {
    const entry = item as { tag?: unknown; name?: unknown; dir?: unknown };
    if (typeof entry?.tag !== 'string' || !TAG_SHAPE.test(entry.tag)) {
      throw new ManifestError('manifest entry has an invalid tag');
    }
    if (typeof entry.name !== 'string' || entry.name === '') {
      throw new ManifestError(`manifest entry ${entry.tag} has no name`);
    }
    return { tag: entry.tag, name: entry.name, dir: typeof entry.dir === 'string' ? entry.dir : 'ltr' };
  });
  if (!entries.some((entry) => entry.tag === 'en')) throw new ManifestError('manifest has no en');
  return { version: 1, locales: entries };
}

const HANT_REGIONS = new Set(['tw', 'hk', 'mo']);

const primaryOf = (tag: string): string => (tag.split('-')[0] ?? '').toLowerCase();

/** Script of a `zh` tag (docs/i18n.md step 2): explicit `Hant`/`Hans`, else by region, else Hans. */
function chineseScript(tag: string): 'Hant' | 'Hans' {
  const subtags = tag
    .split('-')
    .slice(1)
    .map((part) => part.toLowerCase());
  if (subtags.includes('hant')) return 'Hant';
  if (subtags.includes('hans')) return 'Hans';
  return subtags.some((part) => HANT_REGIONS.has(part)) ? 'Hant' : 'Hans';
}

/**
 * "Resolving a tag" of docs/i18n.md, first match wins: case-insensitive exact match; for `zh`, the
 * first manifest `zh` entry with the same script; then the tag with subtags dropped from the
 * right; then the first manifest entry with the same primary language; then `en`. The result is
 * the manifest's spelling.
 */
export function resolveTag(input: string, manifest: LocaleManifest): string {
  const find = (candidate: string): string | undefined =>
    manifest.locales.find((entry) => entry.tag.toLowerCase() === candidate.toLowerCase())?.tag;

  const exact = find(input);
  if (exact !== undefined) return exact;

  const primary = primaryOf(input);
  if (primary === 'zh') {
    const script = chineseScript(input);
    const sameScript = manifest.locales.find(
      (entry) => primaryOf(entry.tag) === 'zh' && chineseScript(entry.tag) === script,
    );
    if (sameScript !== undefined) return sameScript.tag;
  }

  const parts = input.split('-');
  for (let length = parts.length - 1; length >= 1; length -= 1) {
    const match = find(parts.slice(0, length).join('-'));
    if (match !== undefined) return match;
  }
  return manifest.locales.find((entry) => primaryOf(entry.tag) === primary)?.tag ?? 'en';
}
