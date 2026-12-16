import type { DestroyRef } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import AOS from 'aos';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { configureHarness, flush } from '../../testing/harness';
import { Announcer } from './announcer';
import { AosService } from './aos.service';

afterEach(() => {
  vi.restoreAllMocks();
  document.body.innerHTML = '';
});

describe('Announcer', () => {
  it('clears the region first and then sets the text, so the same text is announced again', async () => {
    configureHarness();
    const announcer = TestBed.inject(Announcer);
    expect(announcer.message()).toBe('');
    announcer.announce('Hello');
    expect(announcer.message()).toBe('');
    await flush();
    expect(announcer.message()).toBe('Hello');
    announcer.announce('Hello');
    expect(announcer.message()).toBe('');
    await flush();
    expect(announcer.message()).toBe('Hello');
  });

  it('F7 clears a message when its owner is destroyed, but not a newer message or an unowned one', async () => {
    configureHarness();
    const announcer = TestBed.inject(Announcer);
    const first = new DestroyRef2();
    announcer.announce('Owned', first.ref);
    await flush();
    first.destroy();
    expect(announcer.message()).toBe('');

    const second = new DestroyRef2();
    announcer.announce('Owned', second.ref);
    announcer.announce('Newer');
    await flush();
    second.destroy();
    expect(announcer.message()).toBe('Newer');

    const third = new DestroyRef2();
    announcer.announce('Again', third.ref);
    announcer.announce('Replaced', third.ref);
    await flush();
    third.destroy();
    expect(announcer.message()).toBe('');
  });

  it('F7 an owner destroyed before the microtask runs leaves no text, and a destroyed owner announces nothing', async () => {
    configureHarness();
    const announcer = TestBed.inject(Announcer);
    announcer.announce('Before');
    await flush();
    const pending = new DestroyRef2();
    announcer.announce('Never', pending.ref);
    pending.destroy();
    await flush();
    expect(announcer.message()).toBe('');

    const gone = {
      onDestroy: () => {
        throw new Error('NG0911');
      },
    } as unknown as DestroyRef;
    announcer.announce('Kept', undefined);
    await flush();
    expect(() => announcer.announce('Lost', gone)).not.toThrow();
    await flush();
    expect(announcer.message()).toBe('Kept');
  });
});

/** A destroy reference that a test destroys by hand. */
class DestroyRef2 {
  private readonly callbacks = new Set<() => void>();
  readonly ref = {
    onDestroy: (callback: () => void) => {
      this.callbacks.add(callback);
      return () => this.callbacks.delete(callback);
    },
  } as unknown as DestroyRef;
  destroy(): void {
    for (const callback of [...this.callbacks]) callback();
  }
}

describe('AosService', () => {
  beforeEach(() => {
    document.body.innerHTML = '<section data-aos="fade-up"></section><p data-aos="fade-up"></p>';
  });

  it('starts AOS once with a disable function that follows the reduced-motion preference', () => {
    let reduced = false;
    configureHarness({ reducedMotion: () => reduced });
    const init = vi.spyOn(AOS, 'init').mockImplementation(() => []);
    const aos = TestBed.inject(AosService);
    aos.start();
    aos.start();
    expect(init).toHaveBeenCalledTimes(1);
    const options = init.mock.calls[0]?.[0];
    expect(options).toMatchObject({ once: true });
    const disable = options?.disable as () => boolean;
    expect(disable()).toBe(false);
    reduced = true;
    expect(disable()).toBe(true);
  });

  it('removes the animation attributes under prefers-reduced-motion (AOS disabled)', () => {
    configureHarness({ reducedMotion: true });
    TestBed.inject(AosService).start();
    expect(document.querySelectorAll('[data-aos]')).toHaveLength(0);
  });

  it('keeps the attributes, and so animates, when motion is allowed', () => {
    configureHarness({ reducedMotion: false });
    TestBed.inject(AosService).start();
    expect(document.querySelectorAll('[data-aos]')).toHaveLength(2);
  });

  it('refresh starts AOS when it was not started yet, and refreshes hard afterwards', () => {
    configureHarness({ reducedMotion: false });
    const init = vi.spyOn(AOS, 'init').mockImplementation(() => []);
    const refresh = vi.spyOn(AOS, 'refreshHard').mockImplementation(() => undefined);
    const aos = TestBed.inject(AosService);
    aos.refresh();
    expect(init).toHaveBeenCalledTimes(1);
    expect(refresh).not.toHaveBeenCalled();
    aos.refresh();
    expect(refresh).toHaveBeenCalledTimes(1);
  });

  it('regression: under prefers-reduced-motion a page rendered after the first start loses its data-aos attributes on refresh', () => {
    configureHarness({ reducedMotion: true });
    const aos = TestBed.inject(AosService);
    document.body.innerHTML = '';
    aos.start();
    document.body.innerHTML = '<section data-aos="fade-up"></section>';
    expect(document.querySelectorAll('[data-aos]')).toHaveLength(1);
    aos.refresh();
    expect(document.querySelectorAll('[data-aos]')).toHaveLength(0);
  });

  it('shows the content without animation when AOS cannot start', () => {
    configureHarness();
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => undefined);
    vi.spyOn(AOS, 'init').mockImplementation(() => {
      throw new Error('boom');
    });
    TestBed.inject(AosService).start();
    expect(document.querySelectorAll('[data-aos]')).toHaveLength(0);
    expect(warn).toHaveBeenCalledWith(
      'aos: could not start; showing the content without animation',
      expect.any(Error),
    );
  });

  it('shows the content without animation when AOS cannot refresh, and keeps doing so', () => {
    configureHarness();
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => undefined);
    vi.spyOn(AOS, 'init').mockImplementation(() => []);
    vi.spyOn(AOS, 'refreshHard').mockImplementation(() => {
      throw new Error('boom');
    });
    const aos = TestBed.inject(AosService);
    aos.start();
    aos.refresh();
    expect(document.querySelectorAll('[data-aos]')).toHaveLength(0);
    expect(warn).toHaveBeenCalledWith(
      'aos: could not refresh; showing the content without animation',
      expect.any(Error),
    );

    document.body.insertAdjacentHTML('beforeend', '<div data-aos="fade-up"></div>');
    aos.refresh();
    expect(document.querySelectorAll('[data-aos]')).toHaveLength(0);
    expect(warn).toHaveBeenCalledTimes(1);
  });
});
