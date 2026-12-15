import { ApplicationRef } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { afterEach, describe, expect, it } from 'vitest';
import { configureHarness } from '../../testing/harness';
import { PageFocus } from './page-focus';

afterEach(() => {
  document.body.innerHTML = '';
});

describe('PageFocus', () => {
  it('focuses the main region, which can take the focus without being a tab stop', () => {
    configureHarness();
    document.body.innerHTML = '<a href="#x">x</a><main id="main" tabindex="-1">Hi</main>';
    TestBed.inject(PageFocus).main();
    expect(document.activeElement?.id).toBe('main');
  });

  it('does nothing when the page has no main region', () => {
    configureHarness();
    document.body.innerHTML = '<a href="#x">x</a>';
    expect(() => TestBed.inject(PageFocus).main()).not.toThrow();
  });

  it('mainAfterRender waits for the next render, so a modal dialog that is going away cannot refuse the focus', () => {
    configureHarness();
    document.body.innerHTML = '<a href="#x">x</a><main id="main" tabindex="-1">Hi</main>';
    TestBed.inject(PageFocus).mainAfterRender();
    expect(document.activeElement?.id).not.toBe('main');
    TestBed.inject(ApplicationRef).tick();
    expect(document.activeElement?.id).toBe('main');
  });

  it('focuses any element of the page by its id, and does nothing for an id that is not there', () => {
    configureHarness();
    document.body.innerHTML = '<a href="#x">x</a><h2 id="list" tabindex="-1">List</h2>';
    TestBed.inject(PageFocus).byId('list');
    expect(document.activeElement?.id).toBe('list');
    expect(() => TestBed.inject(PageFocus).byId('missing')).not.toThrow();
    expect(document.activeElement?.id).toBe('list');
  });
});

describe('PageFocus for an element that the next render brings (F3 review)', () => {
  it('byIdAfterRender focuses an element that is not on the page yet, once the page has rendered', () => {
    configureHarness();
    document.body.innerHTML = '<a href="#x">x</a>';
    const focus = TestBed.inject(PageFocus);
    focus.byIdAfterRender('late');
    document.body.insertAdjacentHTML('beforeend', '<h2 id="late" tabindex="-1">Late</h2>');
    expect(document.activeElement?.id).not.toBe('late');
    TestBed.inject(ApplicationRef).tick();
    expect(document.activeElement?.id).toBe('late');
  });

  it('isOn tells whether an element has the focus now', () => {
    configureHarness();
    document.body.innerHTML = '<h2 id="a" tabindex="-1">A</h2><h2 id="b" tabindex="-1">B</h2>';
    const focus = TestBed.inject(PageFocus);
    focus.byId('a');
    expect(focus.isOn('a')).toBe(true);
    expect(focus.isOn('b')).toBe(false);
    expect(focus.isOn('missing')).toBe(false);
  });
});
