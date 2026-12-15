import { DOCUMENT } from '@angular/common';
import {
  Component,
  DestroyRef,
  Injector,
  afterNextRender,
  effect,
  inject,
  untracked,
} from '@angular/core';
import { NavigationEnd, Router, RouterOutlet } from '@angular/router';
import { Announcer } from './core/announcer';
import { AosService } from './core/aos.service';
import { BackendStatusPanel } from './desktop/backend-status';
import { DesktopBridge } from './desktop/desktop-bridge';
import { LanguageService } from './i18n/language.service';
import { TranslatePipe } from './i18n/translate.pipe';

/** Root of the app: skip link, desktop status, the routed page, and the live region for announcements. */
@Component({
  selector: 'app-root',
  imports: [RouterOutlet, TranslatePipe, BackendStatusPanel],
  templateUrl: './app.html',
})
export class App {
  protected readonly announcer = inject(Announcer);
  private readonly document = inject(DOCUMENT);

  constructor() {
    const languages = inject(LanguageService);
    const desktop = inject(DesktopBridge);
    const aos = inject(AosService);
    const injector = inject(Injector);

    // The backend's language wins over the hint: read it once the backend can answer (and again after a restart).
    effect(() => {
      if (desktop.ready()) untracked(() => void languages.syncFromBackend());
    });

    afterNextRender(() => aos.start());
    const subscription = inject(Router).events.subscribe((event) => {
      if (event instanceof NavigationEnd) afterNextRender(() => aos.refresh(), { injector });
    });
    inject(DestroyRef).onDestroy(() => subscription.unsubscribe());
  }

  /** The skip link focuses the main region itself: `<base href="/">` would turn `#main` into a navigation. */
  protected skipToMain(event: Event): void {
    event.preventDefault();
    this.document.getElementById('main')?.focus();
  }
}
