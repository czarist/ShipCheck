import * as fs from 'node:fs';
import * as path from 'node:path';
import type { Logger } from '../log/logger';
import { describeError } from '../log/logger';
import { flatten, missingKeys, translate, type Catalog, type MessageArgs } from './catalog';
import { REFERENCED_KEYS } from './keys';
import { parseManifest, resolveTag, type LocaleEntry, type LocaleManifest } from './tags';

/** The frontend build cannot be used: the app shows `renderer_missing` and exits (section 8.1). */
export class RendererUnusableError extends Error {}

function readJson(file: string): unknown {
  return JSON.parse(fs.readFileSync(file, 'utf8')) as unknown;
}

/**
 * Menu and dialog text from the frontend locale files in `<renderer>/locales` (section 8.1).
 * Loading validates what the lookup later relies on, so a damaged build is caught at start.
 */
export class Localizer {
  private readonly catalogs = new Map<string, Catalog>();
  private activeTag = 'en';

  private constructor(
    private readonly localesDir: string,
    private readonly manifest: LocaleManifest,
    private readonly en: Catalog,
    private readonly logger: Logger,
  ) {
    this.catalogs.set('en', en);
  }

  /**
   * Reads `locales/index.json` (version 1) and `locales/en.json`, which must contain every key
   * that main references. Anything else is a RendererUnusableError.
   */
  static load(rendererDir: string, logger: Logger): Localizer {
    const localesDir = path.join(rendererDir, 'locales');
    try {
      const manifest = parseManifest(readJson(path.join(localesDir, 'index.json')));
      const en = flatten(readJson(path.join(localesDir, 'en.json')));
      const missing = missingKeys(en, REFERENCED_KEYS);
      if (missing.length > 0) throw new Error(`en.json lacks keys: ${missing.join(', ')}`);
      return new Localizer(localesDir, manifest, en, logger);
    } catch (error) {
      throw new RendererUnusableError(error instanceof Error ? error.message : String(error));
    }
  }

  /** The tag last resolved from `setLanguage`; `en` before any call. */
  get tag(): string {
    return this.activeTag;
  }

  get locales(): readonly LocaleEntry[] {
    return this.manifest.locales;
  }

  /**
   * Resolves any well-formed tag with the i18n rule and makes it active; returns the resolved tag.
   * A non-`en` file that cannot be read is logged and the text stays in `en` (section 8.1).
   */
  setLanguage(input: string): string {
    const tag = resolveTag(input, this.manifest);
    this.activeTag = tag;
    if (!this.catalogs.has(tag)) {
      try {
        const catalog = flatten(readJson(path.join(this.localesDir, `${tag}.json`)));
        this.catalogs.set(tag, catalog);
      } catch (error) {
        this.logger.warn('menu', 'locale file unreadable, text stays in en', {
          tag,
          error: describeError(error),
        });
        this.catalogs.set(tag, this.en);
      }
    }
    return tag;
  }

  t(key: string, args?: MessageArgs): string {
    return translate(this.catalogs.get(this.activeTag) ?? this.en, this.en, key, args);
  }
}
