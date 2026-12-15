import { DOCUMENT } from '@angular/common';
import { Injectable, computed, inject, signal } from '@angular/core';
import { Announcer } from '../core/announcer';
import { FETCH, HINT_STORAGE, STRICT_I18N } from '../core/tokens';
import { DesktopBridge } from '../desktop/desktop-bridge';
import { DEFAULT_TAG, resolveTag } from './locale-tag';
import { type LocaleEntry, type LocaleManifest, parseManifest } from './manifest';
import {
  type MessageArgs,
  type MessageAst,
  MissingArgumentError,
  formatMessage,
  parseMessage,
} from './message';

/** `localStorage` key of the language hint (docs/i18n.md, "Where the choice lives"). */
export const LANGUAGE_HINT_KEY = 'shipcheck.language';

/** A locale file could not be loaded; the UI stays on the previous language. */
export class LocaleLoadError extends Error {
  constructor(
    readonly tag: string,
    cause?: unknown,
  ) {
    super(`Could not load locale "${tag}"`, { cause });
    this.name = 'LocaleLoadError';
  }
}

/** A key is in no catalogue (the active locale or `en`). */
export class MissingKeyError extends Error {
  constructor(readonly key: string) {
    super(`Missing translation key "${key}"`);
    this.name = 'MissingKeyError';
  }
}

type Catalog = ReadonlyMap<string, string>;

function flatten(node: unknown, prefix: string, out: Map<string, string>): void {
  if (typeof node === 'string') {
    out.set(prefix, node);
  } else if (typeof node === 'object' && node !== null) {
    for (const [name, child] of Object.entries(node))
      flatten(child, prefix === '' ? name : `${prefix}.${name}`, out);
  }
}

/**
 * Runtime i18n (docs/i18n.md, "Mechanism"): the active language is one signal, messages are ICU
 * strings loaded from `locales/<tag>.json` of the build, formatted with `Intl`. Reading
 * `t()` inside a template or `computed` tracks the language, so a switch re-renders in place.
 */
@Injectable({ providedIn: 'root' })
export class I18nService {
  private readonly fetchFn = inject(FETCH);
  private readonly strict = inject(STRICT_I18N);
  private readonly document = inject(DOCUMENT);
  private readonly storage = inject(HINT_STORAGE);
  private readonly desktop = inject(DesktopBridge);
  private readonly announcer = inject(Announcer);

  private readonly manifestSignal = signal<LocaleManifest | null>(null);
  private readonly activeSignal = signal(DEFAULT_TAG);
  private readonly catalogs = signal<ReadonlyMap<string, Catalog>>(new Map());
  private readonly parsed = new Map<string, MessageAst>();
  private readonly warned = new Set<string>();

  readonly manifest = this.manifestSignal.asReadonly();
  /** The resolved tag of the active language, as spelled in the manifest. */
  readonly active = this.activeSignal.asReadonly();
  readonly locales = computed<readonly LocaleEntry[]>(() => this.manifestSignal()?.locales ?? []);
  readonly activeEntry = computed(() =>
    this.locales().find((entry) => entry.tag === this.activeSignal()),
  );

  /**
   * Loads the manifest, `en` and the hinted language, then makes it active: the first render waits for this.
   * If only the hinted language cannot be loaded the UI starts in `en`; the language read from the backend
   * is then tried again by `LanguageService`, which reports a failure to load it.
   */
  async init(): Promise<void> {
    const manifest = parseManifest(await this.fetchJson('locales/index.json', DEFAULT_TAG));
    this.manifestSignal.set(manifest);
    const hint = this.readHint();
    const initial = hint === null ? DEFAULT_TAG : this.resolve(hint);
    const english = this.ensureLoaded(DEFAULT_TAG);
    const hinted =
      initial === DEFAULT_TAG
        ? Promise.resolve(true)
        : this.ensureLoaded(initial).then(
            () => true,
            () => false,
          );
    await english;
    const usable = await hinted;
    if (!usable)
      console.warn(`i18n: the hinted language "${initial}" could not be loaded; using en`);
    this.apply(usable ? initial : DEFAULT_TAG, false);
  }

  /** The shipped tag a stored or requested tag resolves to. */
  resolve(tag: string): string {
    return resolveTag(
      tag,
      this.locales().map((entry) => entry.tag),
    );
  }

  /** Loads the locale file of a manifest tag without making it active. Rejects with `LocaleLoadError`. */
  load(tag: string): Promise<void> {
    return this.ensureLoaded(tag);
  }

  /**
   * Makes `tag` (a manifest tag) the active language. Rejects with `LocaleLoadError`; the language is then
   * unchanged. When the locale is already loaded the language changes synchronously, before the returned
   * promise settles, so a caller that has just checked a condition can rely on it.
   */
  async activate(tag: string, announce: boolean): Promise<void> {
    if (!this.catalogs().has(tag)) await this.ensureLoaded(tag);
    this.apply(tag, announce);
  }

  /** Whether the key has a message in the active locale or in `en`. */
  has(key: string): boolean {
    return this.lookup(key) !== undefined;
  }

  /**
   * The message for a key, formatted with the active locale. Throws `MissingKeyError` and
   * `MissingArgumentError`; callers that need a fallback text (the code mapping) use this.
   */
  format(key: string, args: MessageArgs = {}): string {
    const tag = this.activeSignal();
    const found = this.lookup(key);
    if (found === undefined) throw new MissingKeyError(key);
    let ast = this.parsed.get(found);
    if (ast === undefined) {
      ast = parseMessage(found);
      this.parsed.set(found, ast);
    }
    return formatMessage(ast, args, tag, found);
  }

  /**
   * The text of a key for templates and code. Strict builds (development, tests) throw on a
   * missing key or argument; production logs one warning and shows the key path.
   */
  t(key: string, args: MessageArgs = {}): string {
    try {
      return this.format(key, args);
    } catch (error) {
      if (
        this.strict ||
        !(error instanceof MissingKeyError || error instanceof MissingArgumentError)
      )
        throw error;
      if (!this.warned.has(key)) {
        this.warned.add(key);
        console.warn(`i18n: ${error.message}`);
      }
      return key;
    }
  }

  private lookup(key: string): string | undefined {
    const catalogs = this.catalogs();
    return catalogs.get(this.activeSignal())?.get(key) ?? catalogs.get(DEFAULT_TAG)?.get(key);
  }

  private async ensureLoaded(tag: string): Promise<void> {
    if (this.catalogs().has(tag)) return;
    const json = await this.fetchJson(`locales/${tag}.json`, tag);
    const catalog = new Map<string, string>();
    flatten(json, '', catalog);
    this.catalogs.update((current) => new Map(current).set(tag, catalog));
  }

  private async fetchJson(path: string, tag: string): Promise<unknown> {
    try {
      const response = await this.fetchFn(new URL(path, this.document.baseURI).href, {
        headers: { Accept: 'application/json' },
      });
      if (!response.ok) throw new Error(`HTTP ${response.status}`);
      return await response.json();
    } catch (error) {
      throw new LocaleLoadError(tag, error);
    }
  }

  /** In order: hint, `lang` and `dir`, title, re-render (the signal), announcement, desktop menus. */
  private apply(tag: string, announce: boolean): void {
    this.writeHint(tag);
    const entry = this.locales().find((candidate) => candidate.tag === tag);
    this.document.documentElement.lang = tag;
    this.document.documentElement.dir = entry?.dir ?? 'ltr';
    this.activeSignal.set(tag);
    this.document.title = this.t('app.title');
    if (announce)
      this.announcer.announce(this.t('app.language.changed', { name: entry?.name ?? tag }));
    this.desktop.setLanguage(tag).catch((error: unknown) => {
      console.warn('i18n: the desktop shell did not accept the language', error);
    });
  }

  private readHint(): string | null {
    try {
      return this.storage?.getItem(LANGUAGE_HINT_KEY) ?? null;
    } catch {
      return null;
    }
  }

  private writeHint(tag: string): void {
    try {
      this.storage?.setItem(LANGUAGE_HINT_KEY, tag);
    } catch {
      // The hint only avoids a flash of English; losing it is harmless.
    }
  }
}
