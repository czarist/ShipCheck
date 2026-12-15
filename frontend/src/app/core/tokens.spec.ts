import { DOCUMENT } from '@angular/common';
import { TestBed } from '@angular/core/testing';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  API_TIMEOUT_MS,
  DEV_API_BASE_URL,
  FETCH,
  HINT_STORAGE,
  POLL_INTERVAL_MS,
  PREFERS_REDUCED_MOTION,
  STRICT_I18N,
} from './tokens';

// The default factories, with no harness override.
describe('injection tokens (defaults)', () => {
  beforeEach(() => TestBed.configureTestingModule({}));
  afterEach(() => vi.restoreAllMocks());

  it('FETCH is the global fetch bound to globalThis', () => {
    const original = globalThis.fetch;
    const spy = vi.fn(async () => new Response('ok'));
    globalThis.fetch = spy as unknown as typeof fetch;
    try {
      TestBed.resetTestingModule();
      const fetcher = TestBed.inject(FETCH);
      void fetcher('http://127.0.0.1/x');
      expect(spy).toHaveBeenCalledTimes(1);
    } finally {
      globalThis.fetch = original;
    }
  });

  it('STRICT_I18N follows the development mode (on in tests)', () => {
    expect(TestBed.inject(STRICT_I18N)).toBe(true);
  });

  it('HINT_STORAGE is the local storage of the page, or null when the browser denies it', () => {
    expect(TestBed.inject(HINT_STORAGE)).toBe(document.defaultView?.localStorage);

    TestBed.resetTestingModule();
    vi.spyOn(window, 'localStorage', 'get').mockImplementation(() => {
      throw new DOMException('denied', 'SecurityError');
    });
    expect(TestBed.inject(HINT_STORAGE)).toBeNull();
  });

  it('HINT_STORAGE is null for a document without a window', () => {
    TestBed.resetTestingModule();
    TestBed.configureTestingModule({
      providers: [{ provide: DOCUMENT, useValue: { defaultView: null } }],
    });
    expect(TestBed.inject(HINT_STORAGE)).toBeNull();
  });

  it('DEV_API_BASE_URL is /api/v1 under the base of the page, API_TIMEOUT_MS is ten seconds', () => {
    expect(TestBed.inject(DEV_API_BASE_URL)).toBe(new URL('api/v1', document.baseURI).href);
    expect(TestBed.inject(API_TIMEOUT_MS)).toBe(10_000);
  });

  it('POLL_INTERVAL_MS is one second: about one request per second for a run in progress (docs/api.md)', () => {
    expect(TestBed.inject(POLL_INTERVAL_MS)).toBe(1000);
  });

  it('PREFERS_REDUCED_MOTION asks the browser each time, and is false when it cannot be asked', () => {
    let reduce = false;
    const matchMedia = vi.fn((query: string) => ({ matches: reduce && query.includes('reduce') }));
    Object.defineProperty(window, 'matchMedia', { value: matchMedia, configurable: true });
    const asks = TestBed.inject(PREFERS_REDUCED_MOTION);
    expect(asks()).toBe(false);
    reduce = true;
    expect(asks()).toBe(true);
    expect(matchMedia).toHaveBeenCalledWith('(prefers-reduced-motion: reduce)');

    TestBed.resetTestingModule();
    Object.defineProperty(window, 'matchMedia', { value: undefined, configurable: true });
    expect(TestBed.inject(PREFERS_REDUCED_MOTION)()).toBe(false);

    TestBed.resetTestingModule();
    TestBed.configureTestingModule({
      providers: [{ provide: DOCUMENT, useValue: { defaultView: null } }],
    });
    expect(TestBed.inject(PREFERS_REDUCED_MOTION)()).toBe(false);
    delete (window as { matchMedia?: unknown }).matchMedia;
  });
});
