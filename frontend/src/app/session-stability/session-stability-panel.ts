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
import type { SessionStabilityResource, SessionStabilitySummary } from '../api/models';
import { whenBackendReady } from '../desktop/backend-ready';
import { isolate, neutralize } from '../i18n/bidi';
import { EnumLabels } from '../i18n/enum-labels';
import { I18nService } from '../i18n/i18n.service';
import { TranslatePipe } from '../i18n/translate.pipe';
import { FailureAlert } from '../shared/failure-alert';
import type { Loadable } from '../shared/loadable';
import { formatLevel, minutesOf, secondsOf } from './format';
import { SessionTrend } from './session-trend';
import { SLOTS } from './trend';

/** The `schema` of the result document this panel understands (docs/api.md 0.9.0, `getModuleResult`). */
export const SESSION_STABILITY_SCHEMA = 'session_stability.summary/1';

/** What a run judges at most, constants of the module version (docs/session-stability.md 5.2), told in the note. */
export const MAX_LOGS = 3;
export const MAX_RESOURCES = 12;

/** `null`: the result has a `schema` that this build does not know, so nothing of it is shown. */
type Summary = SessionStabilitySummary | null;

/**
 * The module `session_stability` in a run (docs/session-stability.md 5.2): the logs found and judged, the two limits
 * in force, the state of each log and a card for each described resource with its growth rate beside its limit, its
 * levels, the step and the gaps, and the 32-slot trend with a table that says the same in words. Nothing is
 * recomputed here: a member the rules did not write is shown as "not judged", never 0. The text that comes from the
 * logs (a path, a name, an engine, a build label, a resource id) is plain text in a bidi isolate.
 */
@Component({
  selector: 'app-session-stability-panel',
  imports: [FailureAlert, NgTemplateOutlet, SessionTrend, TranslatePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './session-stability-panel.html',
})
export class SessionStabilityPanel {
  private readonly api = inject(ApiClient);
  private readonly i18n = inject(I18nService);

  readonly runId = input.required<string>();
  /** The module's row in the run: the result is read when `hasResult`. */
  readonly row = input.required<{ readonly moduleId: string; readonly hasResult: boolean }>();
  /** The user asked to see the findings of this module. */
  readonly showFindings = output<void>();

  protected readonly labels = inject(EnumLabels);
  protected readonly neutral = neutralize;
  protected readonly isolate = isolate;
  protected readonly minutes = minutesOf;
  protected readonly seconds = secondsOf;
  protected readonly slots = SLOTS;
  protected readonly limits = { maxLogs: MAX_LOGS, maxResources: MAX_RESOURCES };

  protected readonly result = signal<Loadable<Summary>>({ kind: 'loading' });
  /** A result of a `schema` that is not known leaves the section empty. */
  protected readonly visible = computed(() => {
    const state = this.result();
    return state.kind !== 'ready' || state.data !== null;
  });

  /** A level or a rate in the unit of the resource: bytes as a size, units as a number. */
  protected level(resource: SessionStabilityResource, value: number): string {
    return formatLevel(value, resource.unit, this.i18n.active());
  }

  /** A limit of the thresholds, in bytes (`bytes`) or units (`count`) per minute. */
  protected limit(unit: 'bytes' | 'count', value: number): string {
    return this.perMinute(formatLevel(value, unit, this.i18n.active()));
  }

  /** A rate of a resource: the level per minute. */
  protected rate(resource: SessionStabilityResource, value: number): string {
    return this.perMinute(this.level(resource, value));
  }

  private perMinute(value: string): string {
    return this.i18n.t('session_stability.per_minute', { value });
  }

  /** The sentence that stands for the trend chart of a resource for assistive technology. */
  protected trendAlt(resource: SessionStabilityResource, trend: string): string {
    const args = {
      resource: isolate(resource.id),
      trend,
      count: resource.series?.filter((value) => value !== null).length ?? 0,
    };
    return resource.stepMs === null
      ? this.i18n.t('session_stability.trend_chart.label', args)
      : this.i18n.t('session_stability.trend_chart.label_step', {
          ...args,
          minutes: minutesOf(resource.stepMs),
        });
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
      data: result.data.schema === SESSION_STABILITY_SCHEMA ? result.data.document : null,
    });
  }
}
