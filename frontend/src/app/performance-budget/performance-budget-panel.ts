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
import type { PerformanceBudgetScene, PerformanceBudgetSummary } from '../api/models';
import { whenBackendReady } from '../desktop/backend-ready';
import { isolate, neutralize } from '../i18n/bidi';
import { EnumLabels } from '../i18n/enum-labels';
import { I18nService } from '../i18n/i18n.service';
import { TranslatePipe } from '../i18n/translate.pipe';
import { BytesPipe } from '../shared/bytes.pipe';
import { FailureAlert } from '../shared/failure-alert';
import type { Loadable } from '../shared/loadable';
import { FrameTimeline } from './frame-timeline';
import { LowFpsHeatmap } from './low-fps-heatmap';
import { MAX_CAPTURES, MAX_SCENES, fpsOfUs, msOfUs, secondsOfMs } from './series';

/** The `schema` of the result document this panel understands (docs/api.md 0.5.0, `getModuleResult`). */
export const PERFORMANCE_BUDGET_SCHEMA = 'performance_budget.summary/1';

/** `null`: the result has a `schema` that this build does not know, so nothing of it is shown. */
type Summary = PerformanceBudgetSummary | null;

/**
 * The module `performance_budget` in a run (docs/performance-budget.md 5.2): how many captures were found and
 * judged, the budget in force, the state of each capture and a card for each scene with its statistics, each beside
 * the budget it is judged by, the low-FPS stretches and the frame-time timeline. A statistic that was not computed
 * says so ("not judged"), never 0. The text that comes from the captures (a path, a name, an engine, a hardware
 * label, a scene id) is plain text in a bidi isolate; the numbers and the words around them come from the keys.
 */
@Component({
  selector: 'app-performance-budget-panel',
  imports: [BytesPipe, FailureAlert, FrameTimeline, LowFpsHeatmap, NgTemplateOutlet, TranslatePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './performance-budget-panel.html',
})
export class PerformanceBudgetPanel {
  private readonly api = inject(ApiClient);

  readonly runId = input.required<string>();
  /** The module's row in the run: the result is read when `hasResult`. */
  readonly row = input.required<{ readonly moduleId: string; readonly hasResult: boolean }>();
  /** The user asked to see the findings of this module. */
  readonly showFindings = output<void>();

  private readonly i18n = inject(I18nService);
  protected readonly labels = inject(EnumLabels);
  protected readonly neutral = neutralize;
  protected readonly isolate = isolate;
  protected readonly msOfUs = msOfUs;
  protected readonly fpsOfUs = fpsOfUs;
  protected readonly secondsOfMs = secondsOfMs;
  protected readonly limits = { maxCaptures: MAX_CAPTURES, maxScenes: MAX_SCENES };

  protected readonly result = signal<Loadable<Summary>>({ kind: 'loading' });
  /** A result of a `schema` that is not known leaves the section empty. */
  protected readonly visible = computed(() => {
    const state = this.result();
    return state.kind !== 'ready' || state.data !== null;
  });

  /**
   * A scene is judged when the rules wrote its budget (B15). Before that (what P1 writes) the budget and every
   * statistic are `null`, and the card says "not judged" instead of showing zeros.
   */
  /** The declared metrics of a capture as words, joined as a list of the active language. */
  protected metricsText(metrics: readonly string[]): string {
    return new Intl.ListFormat(this.i18n.active(), { type: 'conjunction', style: 'long' }).format(
      metrics.map((metric) => this.labels.captureMetric(metric)),
    );
  }

  protected judged(scene: PerformanceBudgetScene): boolean {
    return scene.budget !== null;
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
      data: result.data.schema === PERFORMANCE_BUDGET_SCHEMA ? result.data.document : null,
    });
  }
}
