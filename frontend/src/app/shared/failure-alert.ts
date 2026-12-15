import { ChangeDetectionStrategy, Component, computed, inject, input, output } from '@angular/core';
import type { ApiFailure } from '../api/api-result';
import { CodeMessages } from '../i18n/code-messages';
import { TranslatePipe } from '../i18n/translate.pipe';

/**
 * A failed call, as text: the main message of its code (`errors.<code>` or `client_errors.<code>`), then the
 * message of each violation when the call was `validation.failed`, all translated from codes and params
 * (docs/i18n.md). An alert, so assistive technology reads it when it appears.
 */
@Component({
  selector: 'app-failure-alert',
  imports: [TranslatePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './failure-alert.html',
})
export class FailureAlert {
  private readonly codes = inject(CodeMessages);

  readonly failure = input.required<ApiFailure>();
  /** A heading that says what failed, already translated by the caller. */
  readonly heading = input<string>();
  readonly retryable = input(false);
  /** Forms that put each violation next to its field turn this off. */
  readonly showViolations = input(true);
  /** JSON Pointers of the fields that show their own violation next to them: the alert does not list those again. */
  readonly placedFields = input<readonly string[]>([]);
  readonly retry = output<void>();

  protected readonly text = computed(() => this.codes.failureText(this.failure()));
  protected readonly violations = computed(() => {
    if (!this.showViolations()) return [];
    const placed = this.placedFields();
    return this.codes
      .violationTexts(this.failure())
      .filter((violation) => !placed.includes(violation.field))
      .map((violation) => violation.text);
  });
}
