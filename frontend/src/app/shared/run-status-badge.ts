import { ChangeDetectionStrategy, Component, computed, inject, input } from '@angular/core';
import { EnumLabels } from '../i18n/enum-labels';
import { I18nService } from '../i18n/i18n.service';

const BASE = 'inline-flex items-center gap-1.5 rounded-full px-2.5 py-0.5 text-xs font-semibold';

/**
 * The status of a run, with its phase while it is `running`: an icon, the translated words and a distinct
 * look per status. A status or phase this build does not know is shown as it is.
 */
@Component({
  selector: 'app-run-status-badge',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `<span [class]="classes()">
    <i [class]="'fas ' + icon()" aria-hidden="true"></i>
    <span>{{ label() }}</span>
  </span>`,
})
export class RunStatusBadge {
  private readonly labels = inject(EnumLabels);
  private readonly i18n = inject(I18nService);

  readonly status = input.required<string>();
  readonly phase = input<string | null>(null);

  protected readonly label = computed(() => {
    const status = this.labels.runStatus(this.status());
    const phase = this.phase();
    return phase === null
      ? status
      : this.i18n.t('runs.status_with_phase', { status, phase: this.labels.runPhase(phase) });
  });
  protected readonly icon = computed(() => {
    switch (this.status()) {
      case 'queued':
        return 'fa-hourglass-half';
      case 'running':
        return 'fa-spinner fa-spin';
      case 'completed':
        return 'fa-circle-check';
      case 'failed':
        return 'fa-circle-xmark';
      default:
        return 'fa-circle-question';
    }
  });
  protected readonly classes = computed(() => {
    switch (this.status()) {
      case 'running':
        return `${BASE} border-2 border-accent text-accent`;
      case 'completed':
        return `${BASE} bg-accent text-on-accent`;
      case 'failed':
        return `${BASE} bg-danger text-bg`;
      default:
        return `${BASE} border border-muted text-fg`;
    }
  });
}
