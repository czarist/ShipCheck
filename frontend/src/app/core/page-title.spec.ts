import { ApplicationRef } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';
import { afterEach, describe, expect, it } from 'vitest';
import en from '../../locales/en.json';
import ptBR from '../../locales/pt-BR.json';
import { createFakeDesktop, startI18n } from '../../testing/harness';
import { MockApi } from '../../testing/mock-api';
import { routes } from '../app.routes';
import { I18nService } from '../i18n/i18n.service';
import { PageTitle } from './page-title';

afterEach(() => {
  document.title = '';
});

async function boot(desktop = createFakeDesktop(), hint?: string) {
  await startI18n({
    api: new MockApi(),
    desktop,
    ...(hint ? { hint } : {}),
    providers: [provideRouter(routes)],
  });
  TestBed.inject(PageTitle);
  return { desktop, router: TestBed.inject(Router) };
}
const flush = async () => {
  TestBed.tick();
  await TestBed.inject(ApplicationRef).whenStable();
  TestBed.tick();
};
const go = async (router: Router, url: string) => {
  await router.navigateByUrl(url);
  await flush();
};

describe('PageTitle (docs/i18n.md, "Document title")', () => {
  it('names each page, then the product, in the language of the interface', async () => {
    const { router } = await boot();
    const expected: [string, string][] = [
      ['/projects', en.page_title.projects],
      ['/projects/0198f3a0-11c4-7e22-a0b3-91d4c7e5f2a6', en.page_title.project],
      ['/runs/0198f3a0-11c4-7e22-a0b3-91d4c7e5f2a7', en.page_title.run],
      ['/settings', en.page_title.settings],
    ];
    for (const [url, name] of expected) {
      await go(router, url);
      expect(document.title).toBe(`${name} - ShipCheck`);
    }
  });

  it('changes with the language at once, and has no text of the backend in it', async () => {
    const { router } = await boot();
    await go(router, '/settings');
    await TestBed.inject(I18nService).activate('pt-BR', false);
    await flush();
    expect(document.title).toBe(`${ptBR.page_title.settings} - ShipCheck`);
  });

  it('is the title of the application before any page is known', async () => {
    await boot();
    await flush();
    expect(document.title).toBe(en.app.title);
  });

  it('names the screen of the desktop while the backend starts, restarts or has failed, and the page again when it is ready', async () => {
    const { desktop, router } = await boot();
    await go(router, '/projects');
    desktop.emitStatus({ state: 'starting' } as never);
    await flush();
    expect(document.title).toBe(`${en.page_title.starting} - ShipCheck`);
    desktop.emitStatus({ state: 'restarting', attempt: 1 } as never);
    await flush();
    expect(document.title).toBe(`${en.page_title.restarting} - ShipCheck`);
    desktop.emitStatus({ state: 'failed' } as never);
    await flush();
    expect(document.title).toBe(`${en.page_title.failed} - ShipCheck`);
    desktop.emitStatus({ state: 'ready' } as never);
    await flush();
    expect(document.title).toBe(`${en.page_title.projects} - ShipCheck`);
  });
});
