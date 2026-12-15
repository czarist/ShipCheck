import { DestroyRef, Injectable, inject, signal } from '@angular/core';
import { ApiClient } from '../api/api-client';
import type { ApiFailure } from '../api/api-result';
import { DesktopBridge } from '../desktop/desktop-bridge';
import { I18nService, LocaleLoadError } from './i18n.service';

/** What went wrong with the last language change; the shell shows it translated, in the active language. */
export type LanguageFailure =
  | { readonly kind: 'api'; readonly failure: ApiFailure }
  | { readonly kind: 'locale'; readonly tag: string };

/**
 * The language flow of docs/i18n.md, "Where the choice lives": the backend's `settings.language` is the
 * source of truth, `localStorage` is a hint, a pick applies at once and is then sent with
 * `PATCH /settings`, and a failure reverts to the language the backend holds. The Electron menu goes
 * through the same `pick`. The renderer calls `setLanguage` (inside `I18nService`) on every change.
 */
@Injectable({ providedIn: 'root' })
export class LanguageService {
  private readonly i18n = inject(I18nService);
  private readonly api = inject(ApiClient);

  private readonly failureSignal = signal<LanguageFailure | null>(null);
  readonly failure = this.failureSignal.asReadonly();

  /** The language the backend is known to hold; where a failed pick reverts to. */
  private confirmed = this.i18n.active();
  private latestPick = 0;
  private inFlight = 0;
  /** Requests go out in order, one at a time. */
  private queue: Promise<void> = Promise.resolve();

  constructor() {
    const stop = inject(DesktopBridge).onLanguageRequested((tag) => void this.pick(tag));
    inject(DestroyRef).onDestroy(stop);
  }

  /** `GET /settings`: the backend value replaces the active language when it differs (no `PATCH`). */
  async syncFromBackend(): Promise<void> {
    const result = await this.api.getSettings();
    if (!result.ok) return; // the active language stays; the next successful read applies the rule
    this.confirmed = this.i18n.resolve(result.data.language);
    if (this.inFlight === 0 && this.confirmed !== this.i18n.active())
      await this.show(this.confirmed);
  }

  /** The user picked a language (picker or Electron menu). Two picks in a row: the last one wins. */
  async pick(requested: string): Promise<void> {
    const tag = this.i18n.resolve(requested);
    if (this.inFlight === 0 && tag === this.i18n.active() && tag === this.confirmed) return;

    const pick = ++this.latestPick;
    this.inFlight++;
    this.failureSignal.set(null);
    try {
      await this.i18n.load(tag);
    } catch (error) {
      this.inFlight--;
      if (pick === this.latestPick) this.failureSignal.set(this.localeFailure(error, tag));
      return;
    }
    if (pick !== this.latestPick) {
      // A later pick came in while this locale was loading: it decides, this one is dropped.
      this.inFlight--;
      return;
    }
    // Loaded, so `activate` applies synchronously; the request is queued in the same turn, which keeps the
    // order of requests equal to the order of changes.
    void this.i18n.activate(tag, true);
    const send = async (): Promise<void> => {
      const result = await this.api.updateSettings({ language: tag });
      this.inFlight--;
      if (result.ok) {
        this.confirmed = this.i18n.resolve(result.data.language);
        if (pick === this.latestPick && this.confirmed !== this.i18n.active())
          await this.show(this.confirmed);
      } else if (pick === this.latestPick) {
        // Revert first, then show the failure, so that its text is in the restored language.
        await this.show(this.confirmed);
        this.failureSignal.set({ kind: 'api', failure: result.failure });
      }
      // The answer to an earlier pick that is not the last one is ignored.
    };
    this.queue = this.queue.then(send, send);
    await this.queue;
  }

  private async show(tag: string): Promise<void> {
    try {
      await this.i18n.activate(tag, false);
    } catch (error) {
      this.failureSignal.set(this.localeFailure(error, tag));
    }
  }

  private localeFailure(error: unknown, tag: string): LanguageFailure {
    return { kind: 'locale', tag: error instanceof LocaleLoadError ? error.tag : tag };
  }
}
