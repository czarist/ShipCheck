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
import type { LayoutStressEntry, LayoutStressSummary } from '../api/models';
import { whenBackendReady } from '../desktop/backend-ready';
import { isolate, neutralize } from '../i18n/bidi';
import { EnumLabels } from '../i18n/enum-labels';
import { I18nService } from '../i18n/i18n.service';
import { TranslatePipe } from '../i18n/translate.pipe';
import { FailureAlert } from '../shared/failure-alert';
import type { Loadable } from '../shared/loadable';
import { ISSUE_RULES, type IssueRule, issueRules } from './figure';
import { LayoutFigure } from './layout-figure';

/** The `schema` of the result document this panel understands (docs/api.md 0.8.0, `getModuleResult`). */
export const LAYOUT_STRESS_SCHEMA = 'layout_stress.summary/1';

/** What a run judges at most, constants of the module version (docs/layout-stress.md 5.2), told in the note. */
export const MAX_EXPORTS = 4;
export const MAX_LAYOUTS = 8;
export const MAX_ITEMS = 4;

/** `null`: the result has a `schema` that this build does not know, so nothing of it is shown. */
type Summary = LayoutStressSummary | null;

/**
 * The module `layout_stress` in a run (docs/layout-stress.md 5.2): the exports found and judged, the level in
 * force, the state of each export, its counts, the findings per rule, and a card for each described layout with
 * its viewport and safe area and its failing elements drawn to scale beside a table that says the same in words.
 * Nothing is recomputed here: a statistic the rules did not compute says "not judged", never 0. The text that
 * comes from the exports (a path, a name, an engine, a build label, a screen or element id) is plain text in a
 * bidi isolate.
 */
@Component({
  selector: 'app-layout-stress-panel',
  imports: [FailureAlert, LayoutFigure, NgTemplateOutlet, TranslatePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './layout-stress-panel.html',
})
export class LayoutStressPanel {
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
  protected readonly issueRules = issueRules;
  protected readonly ruleList = ISSUE_RULES;
  protected readonly limits = {
    maxExports: MAX_EXPORTS,
    maxLayouts: MAX_LAYOUTS,
    maxItems: MAX_ITEMS,
  };

  protected readonly result = signal<Loadable<Summary>>({ kind: 'loading' });
  /** A result of a `schema` that is not known leaves the section empty. */
  protected readonly visible = computed(() => {
    const state = this.result();
    return state.kind !== 'ready' || state.data !== null;
  });

  /** The rules wrote this export's statistics (B28); for an `ok` export they are `null` until then. */
  protected judged(entry: LayoutStressEntry): boolean {
    return entry.state !== 'ok' || entry.failingElements !== null;
  }

  /** The sentence that stands for the figure of a layout for assistive technology. */
  protected figureAlt(layout: {
    readonly screenId: string;
    readonly width: number;
    readonly height: number;
    readonly items: readonly unknown[];
  }): string {
    return this.i18n.t('layout_stress.figure.label', {
      screen: isolate(layout.screenId),
      width: layout.width,
      height: layout.height,
      count: layout.items.length,
    });
  }

  /** The label of a rule of `issueBits`, for the table of a layout. */
  protected issueLabel(rule: IssueRule): string {
    return this.labels.layoutIssue(rule);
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
      data: result.data.schema === LAYOUT_STRESS_SCHEMA ? result.data.document : null,
    });
  }
}
