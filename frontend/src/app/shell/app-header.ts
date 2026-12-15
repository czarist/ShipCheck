import { toSignal } from '@angular/core/rxjs-interop';
import {
  ChangeDetectionStrategy,
  Component,
  computed,
  effect,
  inject,
  signal,
  untracked,
} from '@angular/core';
import { NavigationEnd, Router, RouterLink, RouterLinkActive } from '@angular/router';
import { filter, map } from 'rxjs';
import { ApiClient } from '../api/api-client';
import type { ApiFailure } from '../api/api-result';
import { DesktopBridge } from '../desktop/desktop-bridge';
import { CodeMessages } from '../i18n/code-messages';
import { LanguagePicker } from '../i18n/language-picker';
import { TranslatePipe } from '../i18n/translate.pipe';

type HealthView =
  | { readonly kind: 'checking' }
  | { readonly kind: 'up' }
  | { readonly kind: 'down' }
  | { readonly kind: 'unknown' }
  | { readonly kind: 'failed'; readonly failure: ApiFailure };

/**
 * The top of every page: the brand, the main navigation, the state of the local engine (one health call)
 * and the language picker. The settings page has its own language control, so the picker is not shown twice.
 */
@Component({
  selector: 'app-header',
  imports: [LanguagePicker, RouterLink, RouterLinkActive, TranslatePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './app-header.html',
})
export class AppHeader {
  private readonly api = inject(ApiClient);
  private readonly codes = inject(CodeMessages);
  private readonly router = inject(Router);

  private readonly healthState = signal<HealthView>({ kind: 'checking' });
  protected readonly health = this.healthState.asReadonly();
  /** The failure text follows the active language, so it is computed from the failure, not stored. */
  protected readonly healthFailure = computed(() => {
    const state = this.healthState();
    return state.kind === 'failed' ? this.codes.failureText(state.failure) : null;
  });

  private readonly url = toSignal(
    this.router.events.pipe(
      filter((event): event is NavigationEnd => event instanceof NavigationEnd),
      map(() => this.router.url),
    ),
    { initialValue: this.router.url },
  );
  protected readonly onSettings = computed(() => this.url().split(/[?#]/)[0] === '/settings');

  /** Counts the checks; an answer that arrives after a newer check or after the engine left `ready` is dropped. */
  private latestCheck = 0;

  constructor() {
    const desktop = inject(DesktopBridge);
    // Outside Electron the backend is always "ready"; in Electron the call waits for the `ready` status
    // and runs again after every restart. While the engine is not ready the old answer is dropped, so
    // "the engine is ready" never stays next to the start and failure screen.
    effect(() => {
      if (desktop.ready()) untracked(() => void this.checkHealth());
      else untracked(() => this.forgetHealth());
    });
  }

  private forgetHealth(): void {
    this.latestCheck += 1;
    this.healthState.set({ kind: 'checking' });
  }

  private async checkHealth(): Promise<void> {
    const check = (this.latestCheck += 1);
    this.healthState.set({ kind: 'checking' });
    const result = await this.api.getHealth();
    if (check !== this.latestCheck) return;
    if (!result.ok) {
      this.healthState.set({ kind: 'failed', failure: result.failure });
      return;
    }
    // An unknown status (the contract may add values) is shown as unknown, never as an error.
    const status: string = result.data.status;
    this.healthState.set({ kind: status === 'UP' ? 'up' : status === 'DOWN' ? 'down' : 'unknown' });
  }
}
