import { DOCUMENT } from '@angular/common';
import { InjectionToken, inject, isDevMode } from '@angular/core';

/** The `fetch` used for locale files and API calls; tests and the mocked API replace it. */
export const FETCH = new InjectionToken<typeof fetch>('FETCH', {
  providedIn: 'root',
  factory: () => globalThis.fetch.bind(globalThis),
});

/**
 * Strict i18n (docs/i18n.md, "From API params to arguments"): a missing key or a message argument
 * with no value throws. On in development and test builds, off in production, which then shows
 * the fallback text of the kind.
 */
export const STRICT_I18N = new InjectionToken<boolean>('STRICT_I18N', {
  providedIn: 'root',
  factory: () => isDevMode(),
});

/** Storage of the language hint (`localStorage`). `null` when the browser denies access to it. */
export const HINT_STORAGE = new InjectionToken<Pick<Storage, 'getItem' | 'setItem'> | null>(
  'HINT_STORAGE',
  {
    providedIn: 'root',
    factory: () => {
      try {
        return inject(DOCUMENT).defaultView?.localStorage ?? null;
      } catch {
        return null;
      }
    },
  },
);

/** Base URL of the API when there is no desktop shell (the dev-server proxy serves it from the page origin). */
export const DEV_API_BASE_URL = new InjectionToken<string>('DEV_API_BASE_URL', {
  providedIn: 'root',
  factory: () => new URL('api/v1', inject(DOCUMENT).baseURI).href,
});

/** Time after which an API call fails with `client_errors.timeout`. */
export const API_TIMEOUT_MS = new InjectionToken<number>('API_TIMEOUT_MS', {
  providedIn: 'root',
  factory: () => 10_000,
});

/** Reduced-motion preference, read through a function so that tests and AOS can ask again. */
export const PREFERS_REDUCED_MOTION = new InjectionToken<() => boolean>('PREFERS_REDUCED_MOTION', {
  providedIn: 'root',
  factory: () => {
    const view = inject(DOCUMENT).defaultView;
    return () => view?.matchMedia?.('(prefers-reduced-motion: reduce)').matches ?? false;
  },
});

/** Time between two reads of a run that is `queued` or `running` (docs/api.md: about one request per second). */
export const POLL_INTERVAL_MS = new InjectionToken<number>('POLL_INTERVAL_MS', {
  providedIn: 'root',
  factory: () => 1000,
});
