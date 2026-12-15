/** One shipped language of `locales/index.json` (docs/i18n.md, "Manifest"). */
export interface LocaleEntry {
  readonly tag: string;
  /** The language written in itself. Intentionally untranslated. */
  readonly name: string;
  readonly dir: 'ltr' | 'rtl';
}

export interface LocaleManifest {
  readonly version: 1;
  readonly locales: readonly LocaleEntry[];
}

export class ManifestError extends Error {
  constructor(detail: string) {
    super(`Invalid locales/index.json: ${detail}`);
    this.name = 'ManifestError';
  }
}

/** Validates the parsed manifest; the app and the desktop shell refuse an unknown `version`. */
export function parseManifest(json: unknown): LocaleManifest {
  if (typeof json !== 'object' || json === null) throw new ManifestError('not an object');
  const { version, locales } = json as { version?: unknown; locales?: unknown };
  if (version !== 1) throw new ManifestError(`unsupported version ${String(version)}`);
  if (!Array.isArray(locales) || locales.length === 0) throw new ManifestError('no locales');

  const entries = locales.map((raw: unknown): LocaleEntry => {
    const entry = raw as { tag?: unknown; name?: unknown; dir?: unknown } | null;
    if (typeof entry?.tag !== 'string' || typeof entry.name !== 'string' || entry.name === '') {
      throw new ManifestError('an entry has no tag or name');
    }
    return { tag: entry.tag, name: entry.name, dir: entry.dir === 'rtl' ? 'rtl' : 'ltr' };
  });
  if (entries[0]?.tag !== 'en') throw new ManifestError('"en" must be the first entry');
  return { version: 1, locales: entries };
}
