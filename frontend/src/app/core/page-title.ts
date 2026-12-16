import { DOCUMENT } from '@angular/common';
import { Injectable, effect, inject, signal } from '@angular/core';
import { ActivatedRouteSnapshot, NavigationEnd, Router } from '@angular/router';
import { DesktopBridge } from '../desktop/desktop-bridge';
import { I18nService } from '../i18n/i18n.service';

/** The pages of the router that have a title (`data.pageTitle` of `app.routes.ts`). */
export type PageTitleKey = 'projects' | 'project' | 'run' | 'settings';

/**
 * The title of the window and of the browser tab (`document.title`): the name of what is on screen followed by the
 * product name, in the language of the interface (docs/i18n.md, "Document title"). While the desktop shell reports
 * that the backend is starting, restarting or has failed, the screen of that state is what the user sees, so the
 * title names it. It follows the language and the route, and never contains text from the backend.
 */
@Injectable({ providedIn: 'root' })
export class PageTitle {
  private readonly document = inject(DOCUMENT);
  private readonly i18n = inject(I18nService);
  private readonly desktop = inject(DesktopBridge);
  private readonly router = inject(Router);
  private readonly page = signal<PageTitleKey | null>(null);

  constructor() {
    this.router.events.subscribe((event) => {
      if (event instanceof NavigationEnd)
        this.page.set(this.keyOf(this.router.routerState.snapshot.root));
    });
    effect(() => {
      this.document.title = this.title();
    });
  }

  private keyOf(route: ActivatedRouteSnapshot): PageTitleKey | null {
    let found: PageTitleKey | null = null;
    for (let node: ActivatedRouteSnapshot | null = route; node; node = node.firstChild) {
      const key = node.data['pageTitle'] as PageTitleKey | undefined;
      if (key) found = key;
    }
    return found;
  }

  private title(): string {
    const state = this.desktop.status()?.state;
    const page = this.name(state, this.page());
    return page === null ? this.i18n.t('app.title') : this.i18n.t('page_title.template', { page });
  }

  private name(state: string | undefined, key: PageTitleKey | null): string | null {
    if (state === 'starting') return this.i18n.t('page_title.starting');
    if (state === 'restarting') return this.i18n.t('page_title.restarting');
    if (state === 'failed') return this.i18n.t('page_title.failed');
    switch (key) {
      case 'projects':
        return this.i18n.t('page_title.projects');
      case 'project':
        return this.i18n.t('page_title.project');
      case 'run':
        return this.i18n.t('page_title.run');
      case 'settings':
        return this.i18n.t('page_title.settings');
      default:
        return null;
    }
  }
}
