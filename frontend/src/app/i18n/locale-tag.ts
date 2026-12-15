/** The language the app starts in and falls back to; always shipped (docs/i18n.md, "Tags"). */
export const DEFAULT_TAG = 'en';

/**
 * Resolves a tag against the shipped tags (docs/i18n.md, "Resolving a tag"), first match wins:
 * 1. case-insensitive exact match (the result is the manifest's spelling);
 * 2. drop subtags from the right, one at a time, and retry step 1;
 * 3. the first shipped tag, in manifest order, with the same primary language subtag;
 * 4. `en`.
 */
export function resolveTag(tag: string, shipped: readonly string[]): string {
  const find = (candidate: string): string | undefined =>
    shipped.find((entry) => entry.toLowerCase() === candidate.toLowerCase());

  const parts = tag.split('-');
  for (let length = parts.length; length > 0; length--) {
    const match = find(parts.slice(0, length).join('-'));
    if (match !== undefined) return match;
  }
  const primary = (parts[0] ?? '').toLowerCase();
  const sameLanguage = shipped.find((entry) => entry.split('-')[0]?.toLowerCase() === primary);
  return sameLanguage ?? DEFAULT_TAG;
}
