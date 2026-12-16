import { NgTemplateOutlet } from '@angular/common';
import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  computed,
  inject,
  input,
  output,
  signal,
} from '@angular/core';
import { ApiClient } from '../api/api-client';
import type { InputSequenceEntry, InputSequenceSummary } from '../api/models';
import { whenBackendReady } from '../desktop/backend-ready';
import { isolate, neutralize } from '../i18n/bidi';
import { EnumLabels } from '../i18n/enum-labels';
import { TranslatePipe } from '../i18n/translate.pipe';
import { FailureAlert } from '../shared/failure-alert';
import type { Loadable } from '../shared/loadable';
import { ActivityTimeline } from './activity-timeline';
import { CurveChart } from './curve-chart';
import { durationParts } from './series';

/** The `schema` of the result document this panel understands (docs/api.md 0.4.0, `getModuleResult`). */
export const INPUT_SEQUENCE_SCHEMA = 'input_sequence.summary/1';

/** `null`: the result has a `schema` that this build does not know, so nothing of it is shown. */
type Summary = InputSequenceSummary | null;

/**
 * The module `input_sequence` in a run (docs/input-sequence.md 5.2): how many recordings were found and judged,
 * the state of each one with its counts and devices, the measurements of its controls (a measurement that was
 * not computed says so, never 0) and a way to the findings, which carry the reason of every problem. The text
 * that comes from the recordings (a path, a name, a profile, a device id, a control name) is plain text in a
 * bidi isolate; the numbers and the words around them come from the keys.
 */
@Component({
  selector: 'app-input-sequence-panel',
  imports: [ActivityTimeline, CurveChart, FailureAlert, NgTemplateOutlet, TranslatePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './input-sequence-panel.html',
})
export class InputSequencePanel {
  private readonly api = inject(ApiClient);

  readonly runId = input.required<string>();
  /** The module's row in the run: the result is read when `hasResult`. */
  readonly row = input.required<{ readonly moduleId: string; readonly hasResult: boolean }>();
  /** The user asked to see the findings of this module. */
  readonly showFindings = output<void>();

  protected readonly labels = inject(EnumLabels);
  protected readonly neutral = neutralize;
  protected readonly isolate = isolate;
  protected readonly durationParts = durationParts;

  protected readonly result = signal<Loadable<Summary>>({ kind: 'loading' });
  /** A result of a `schema` that is not known leaves the section empty. */
  protected readonly visible = computed(() => {
    const state = this.result();
    return state.kind !== 'ready' || state.data !== null;
  });

  /**
   * Whether a statistic exists for the type of control (docs/input-sequence.md 5.2): a button has no reach and no
   * dead zone, a trigger has no negative reach. Where it does not apply the table says so, instead of "not measured".
   */
  protected applies(
    type: string,
    statistic: 'deadZone' | 'reachPositive' | 'reachNegative',
  ): boolean {
    if (type === 'button') return false;
    return !(type === 'trigger' && statistic === 'reachNegative');
  }

  /** The controls of a recording that have a transfer curve (B11 computes it from 20 pairs on; else `null`). */
  protected curvesOf(entry: InputSequenceEntry) {
    return entry.controls.flatMap((control) =>
      control.curve !== null && control.curve.length > 0
        ? [{ device: control.device, control: control.control, curve: control.curve }]
        : [],
    );
  }

  private latest = 0;

  constructor() {
    inject(DestroyRef).onDestroy(() => (this.latest += 1));
    whenBackendReady(() => void this.load(), {
      track: () => [this.runId(), this.row().moduleId, this.row().hasResult],
      forget: () => {
        this.latest += 1;
        this.result.set({ kind: 'loading' });
      },
    });
  }

  protected reload(): void {
    this.result.set({ kind: 'loading' });
    void this.load();
  }

  private async load(): Promise<void> {
    const call = (this.latest += 1);
    if (!this.row().hasResult) {
      this.result.set({ kind: 'ready', data: null });
      return;
    }
    const result = await this.api.getModuleResult(this.runId(), this.row().moduleId);
    if (call !== this.latest) return;
    if (!result.ok) {
      this.result.set({ kind: 'failed', failure: result.failure });
      return;
    }
    this.result.set({
      kind: 'ready',
      data: result.data.schema === INPUT_SEQUENCE_SCHEMA ? result.data.document : null,
    });
  }
}
