import { ChangeDetectionStrategy, Component, computed, inject, input } from '@angular/core';
import { EnumLabels } from '../i18n/enum-labels';

const BASE = 'inline-flex items-center gap-1.5 rounded-full px-2.5 py-0.5 text-xs font-semibold';

/**
 * The severity of a finding: an icon, the translated name and a distinct look for each level, so that the
 * level never depends on color alone. A severity this build does not know is shown as it is.
 */
@Component({
  selector: 'app-severity-badge',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `<span [class]="classes()">
    <i [class]="'fas ' + icon()" aria-hidden="true"></i>
    <span>{{ label() }}</span>
  </span>`,
})
export class SeverityBadge {
  private readonly labels = inject(EnumLabels);

  readonly severity = input.required<string>();

  protected readonly label = computed(() => this.labels.severity(this.severity()));
  protected readonly icon = computed(() => {
    switch (this.severity()) {
      case 'critical':
        return 'fa-circle-xmark';
      case 'high':
        return 'fa-triangle-exclamation';
      case 'medium':
        return 'fa-circle-exclamation';
      case 'low':
        return 'fa-circle-minus';
      case 'info':
        return 'fa-circle-info';
      default:
        return 'fa-circle-question';
    }
  });
  protected readonly classes = computed(() => {
    switch (this.severity()) {
      case 'critical':
        return `${BASE} bg-danger text-bg`;
      case 'high':
        return `${BASE} bg-warning text-bg`;
      case 'medium':
        return `${BASE} border-2 border-warning text-warning`;
      case 'low':
        return `${BASE} border border-info text-info`;
      default:
        return `${BASE} border border-line text-muted`;
    }
  });
}
