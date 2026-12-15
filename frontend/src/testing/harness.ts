// Test harness of the unit and component tests: the real locale files and the mocked API behind one `fetch`,
// a memory hint storage, a fake `window.shipcheckDesktop` and the providers that wire them into TestBed.
import type { EnvironmentProviders, Provider, Type } from '@angular/core';
import { type ComponentFixture, TestBed } from '@angular/core/testing';
import { type Mock, vi } from 'vitest';
import {
  API_TIMEOUT_MS,
  FETCH,
  HINT_STORAGE,
  PREFERS_REDUCED_MOTION,
  STRICT_I18N,
} from '../app/core/tokens';
import { DESKTOP_API } from '../app/desktop/desktop-bridge';
import type {
  BackendConnection,
  BackendStatus,
  ShipCheckDesktop,
} from '../app/desktop/desktop.types';
import { I18nService } from '../app/i18n/i18n.service';
import en from '../locales/en.json';
import index from '../locales/index.json';
import ptBR from '../locales/pt-BR.json';
import { MockApi, createMockFetch } from './mock-api';

export const SESSION_TOKEN = 'abcdefghijklmnopqrstuvwxyz0123456789ABCDEFG';
export const DESKTOP_BASE_URL = 'http://127.0.0.1:18080/api/v1';

const LOCALE_FILES: Readonly<Record<string, unknown>> = { index, en, 'pt-BR': ptBR };

export interface FakeDesktop extends ShipCheckDesktop {
  readonly pickFolder: Mock<() => Promise<string | null>>;
  readonly pickFile: Mock<() => Promise<string | null>>;
  readonly getBackendConnection: Mock<() => Promise<BackendConnection>>;
  readonly restartBackend: Mock<() => Promise<void>>;
  readonly setLanguage: Mock<(locale: string) => Promise<void>>;
  /** Delivers a status to every listener, as the shell does. */
  emitStatus(status: BackendStatus): void;
  /** The user picked a language in the Electron menu. */
  requestLanguage(locale: string): void;
  readonly statusListeners: Set<(status: BackendStatus) => void>;
  readonly languageListeners: Set<(locale: string) => void>;
}

export function createFakeDesktop(
  options: { apiVersion?: number; connection?: BackendConnection } = {},
): FakeDesktop {
  const statusListeners = new Set<(status: BackendStatus) => void>();
  const languageListeners = new Set<(locale: string) => void>();
  const connection = options.connection ?? { baseUrl: DESKTOP_BASE_URL, token: SESSION_TOKEN };
  return {
    apiVersion: (options.apiVersion ?? 1) as 1,
    onBackendStatus: (listener) => {
      statusListeners.add(listener);
      return () => statusListeners.delete(listener);
    },
    getBackendConnection: vi.fn(() => Promise.resolve(connection)),
    restartBackend: vi.fn(() => Promise.resolve()),
    setLanguage: vi.fn(() => Promise.resolve()),
    pickFolder: vi.fn(() => Promise.resolve<string | null>('/home/dev/builds/chosen')),
    pickFile: vi.fn(() => Promise.resolve<string | null>('/home/dev/builds/chosen.zip')),
    onLanguageRequested: (listener) => {
      languageListeners.add(listener);
      return () => languageListeners.delete(listener);
    },
    emitStatus: (status) => statusListeners.forEach((listener) => listener(status)),
    requestLanguage: (locale) => languageListeners.forEach((listener) => listener(locale)),
    statusListeners,
    languageListeners,
  };
}

export interface MemoryStorage {
  readonly data: Map<string, string>;
  getItem(key: string): string | null;
  setItem(key: string, value: string): void;
}

export function createMemoryStorage(initial: Record<string, string> = {}): MemoryStorage {
  const data = new Map(Object.entries(initial));
  return {
    data,
    getItem: (key) => data.get(key) ?? null,
    setItem: (key, value) => void data.set(key, value),
  };
}

export interface SeenRequest {
  readonly method: string;
  readonly url: string;
  readonly authorization: string | undefined;
}

export interface HarnessOptions {
  /** A fake desktop shell; none means a plain browser (`ng serve`). */
  desktop?: FakeDesktop;
  /** The language hint already in storage. */
  hint?: string;
  /** `STRICT_I18N`; true by default, as in development and tests. */
  strict?: boolean;
  /** Locale files that answer 404, by tag (`index` for the manifest). */
  failLocales?: readonly string[];
  /** Replacement or extra locale files by tag (`index` for the manifest); the real files otherwise. */
  locales?: Readonly<Record<string, unknown>>;
  api?: MockApi;
  /** Answers the API calls instead of the mocked API; the locale files are still served. */
  apiFetch?: (request: Request) => Promise<Response>;
  /** Replaces the whole `fetch`. */
  fetch?: typeof fetch;
  timeoutMs?: number;
  reducedMotion?: boolean | (() => boolean);
  storage?: MemoryStorage | null;
  providers?: (Provider | EnvironmentProviders)[];
}

export interface Harness {
  readonly api: MockApi;
  readonly fetch: Mock<typeof fetch>;
  readonly storage: MemoryStorage | null;
  readonly desktop: FakeDesktop | undefined;
  /** API requests that went out, with the URL they used and the Authorization header they carried. */
  readonly seen: SeenRequest[];
}

/** Configures TestBed; call before the first `TestBed.inject` or `createComponent`. */
export function configureHarness(options: HarnessOptions = {}): Harness {
  const api = options.api ?? new MockApi();
  const storage =
    options.storage === undefined
      ? createMemoryStorage(
          options.hint === undefined ? {} : { 'shipcheck.language': options.hint },
        )
      : options.storage;
  const seen: SeenRequest[] = [];

  const dispatch: typeof fetch = async (input, init) => {
    const request = input instanceof Request ? input : new Request(input, init);
    const url = new URL(request.url);
    const locale = /\/locales\/([^/]+)\.json$/.exec(url.pathname)?.[1];
    if (locale !== undefined) {
      const file = options.locales?.[locale] ?? LOCALE_FILES[locale];
      if (file === undefined || options.failLocales?.includes(locale)) {
        return new Response('not found', { status: 404 });
      }
      return new Response(JSON.stringify(file), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      });
    }
    if (url.pathname.startsWith('/api/v1')) {
      seen.push({
        method: request.method,
        url: request.url,
        authorization: request.headers.get('authorization') ?? undefined,
      });
      return options.apiFetch
        ? options.apiFetch(request)
        : createMockFetch(api, `${url.origin}/api/v1`)(request);
    }
    return new Response('not found', { status: 404 });
  };
  const fetchSpy = vi.fn(options.fetch ?? dispatch);

  const providers: (Provider | EnvironmentProviders)[] = [
    { provide: FETCH, useValue: fetchSpy },
    { provide: DESKTOP_API, useValue: options.desktop },
    { provide: HINT_STORAGE, useValue: storage },
    { provide: STRICT_I18N, useValue: options.strict ?? true },
    { provide: API_TIMEOUT_MS, useValue: options.timeoutMs ?? 5000 },
    ...(options.reducedMotion === undefined
      ? []
      : [
          {
            provide: PREFERS_REDUCED_MOTION,
            useValue:
              typeof options.reducedMotion === 'function'
                ? options.reducedMotion
                : () => options.reducedMotion as boolean,
          },
        ]),
    ...(options.providers ?? []),
  ];
  TestBed.configureTestingModule({ providers });
  return { api, fetch: fetchSpy, storage, desktop: options.desktop, seen };
}

/** Configures TestBed and loads the manifest, `en` and the hinted language, as the app initializer does. */
export async function startI18n(options: HarnessOptions = {}): Promise<Harness> {
  const harness = configureHarness(options);
  await TestBed.inject(I18nService).init();
  return harness;
}

export interface RenderOptions extends HarnessOptions {
  /** Inputs set before the first render, as the router does for the route params of a page. */
  inputs?: Readonly<Record<string, unknown>>;
}

/** Starts i18n, creates the component, renders it and waits until it is stable. */
export async function renderComponent<T>(
  component: Type<T>,
  options: RenderOptions = {},
): Promise<{ fixture: ComponentFixture<T>; el: HTMLElement; harness: Harness }> {
  const { inputs, ...harnessOptions } = options;
  const harness = await startI18n(harnessOptions);
  const fixture = TestBed.createComponent(component);
  for (const [name, value] of Object.entries(inputs ?? {}))
    fixture.componentRef.setInput(name, value);
  document.body.appendChild(fixture.nativeElement as HTMLElement);
  fixture.detectChanges();
  await fixture.whenStable();
  return { fixture, el: fixture.nativeElement as HTMLElement, harness };
}

/** Renders again after something outside Angular's knowledge changed (a signal in a service, a timer). */
export async function settle(fixture: ComponentFixture<unknown>): Promise<void> {
  await flush();
  fixture.detectChanges();
  await fixture.whenStable();
  await flush();
  fixture.detectChanges();
}

/** Lets promises and microtasks queued by the code under test settle. */
export const flush = async (times = 5): Promise<void> => {
  for (let i = 0; i < times; i++) await Promise.resolve();
  await new Promise<void>((resolve) => setTimeout(resolve, 0));
};
