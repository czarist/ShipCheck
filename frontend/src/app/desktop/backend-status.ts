import { ChangeDetectionStrategy, Component, computed, inject } from '@angular/core';
import { CodeMessages } from '../i18n/code-messages';
import { TranslatePipe } from '../i18n/translate.pipe';
import { DesktopBridge } from './desktop-bridge';

/** Codes of docs/desktop.md section 3 whose failure offers "Try again" (`restartBackend()`). */
const NOT_RETRYABLE = new Set([
  'backend.not_found',
  'backend.config_invalid',
  'backend.contract_mismatch',
]);

type View =
  | { readonly kind: 'starting' }
  | { readonly kind: 'restarting'; readonly attempt: number }
  | {
      readonly kind: 'failed';
      readonly title: string;
      readonly description: string;
      readonly retry: boolean;
    };

/**
 * Start and failure screen of the desktop (docs/desktop.md section 3 and Appendix A.2): driven by
 * `onBackendStatus`, with the texts of the `startup.*`, `backend.*` and `fallback.backend.*` keys.
 * Renders nothing outside Electron and while the backend is ready.
 */
@Component({
  selector: 'app-backend-status',
  imports: [TranslatePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './backend-status.html',
})
export class BackendStatusPanel {
  private readonly desktop = inject(DesktopBridge);
  private readonly codes = inject(CodeMessages);

  protected readonly view = computed<View | null>(() => {
    if (this.desktop.incompatible) {
      return { kind: 'failed', ...this.codes.desktopIncompatibleText(), retry: false };
    }
    const status = this.desktop.status();
    switch (status?.state) {
      case 'starting':
        return { kind: 'starting' };
      case 'restarting':
        return { kind: 'restarting', attempt: status.attempt };
      case 'failed':
        return {
          kind: 'failed',
          ...this.codes.backendText(status.code, status.params),
          retry: !NOT_RETRYABLE.has(status.code),
        };
      default:
        return null; // ready, stopping, or no desktop shell
    }
  });

  protected retry(): void {
    this.desktop
      .restartBackend()
      .catch((error: unknown) => console.warn('desktop: restart was refused', error));
  }
}
