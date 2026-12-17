/** The language the app starts in and falls back to; always shipped (docs/i18n.md, "Tags"). */
export const DEFAULT_TAG = 'en';

const HANT_REGIONS = new Set(['TW', 'HK', 'MO']);

/**
 * Script of a `zh` tag (docs/i18n.md, "Resolving a tag", step 2): the explicit `Hant`/`Hans`
 * subtag, else from the region (`TW`, `HK`, `MO` are Hant), else Hans.
 */
function chineseScript(tag: string): 'Hant' | 'Hans' {
  const subtags = tag
    .split('-')
    .slice(1)
    .map((part) => part.toLowerCase());
  if (subtags.includes('hant')) return 'Hant';
  if (subtags.includes('hans')) return 'Hans';
  return subtags.some((part) => HANT_REGIONS.has(part.toUpperCase())) ? 'Hant' : 'Hans';
}

/**
 * Resolves a tag against the shipped tags (docs/i18n.md, "Resolving a tag"), first match wins:
 * 1. case-insensitive exact match (the result is the manifest's spelling);
 * 2. for primary `zh`: the first shipped `zh*` tag with the same derived script;
 * 3. drop subtags from the right, one at a time, and retry step 1;
 * 4. the first shipped tag, in manifest order, with the same primary language subtag;
 * 5. `en`.
 */
export function resolveTag(tag: string, shipped: readonly string[]): string {
  const find = (candidate: string): string | undefined =>
    shipped.find((entry) => entry.toLowerCase() === candidate.toLowerCase());
  const primaryOf = (value: string): string => (value.split('-')[0] ?? '').toLowerCase();

  const exact = find(tag);
  if (exact !== undefined) return exact;

  const primary = primaryOf(tag);
  if (primary === 'zh') {
    const script = chineseScript(tag);
    const sameScript = shipped.find(
      (entry) => primaryOf(entry) === 'zh' && chineseScript(entry) === script,
    );
    if (sameScript !== undefined) return sameScript;
  }

  const parts = tag.split('-');
  for (let length = parts.length - 1; length > 0; length--) {
    const match = find(parts.slice(0, length).join('-'));
    if (match !== undefined) return match;
  }
  return shipped.find((entry) => primaryOf(entry) === primary) ?? DEFAULT_TAG;
}
