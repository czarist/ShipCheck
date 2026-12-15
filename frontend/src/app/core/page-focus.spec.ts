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
