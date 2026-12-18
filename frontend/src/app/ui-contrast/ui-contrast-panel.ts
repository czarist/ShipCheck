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
import type { UiContrastEntry, UiContrastSummary } from '../api/models';
import { whenBackendReady } from '../desktop/backend-ready';
import { isolate, neutralize } from '../i18n/bidi';
import { EnumLabels } from '../i18n/enum-labels';
import { TranslatePipe } from '../i18n/translate.pipe';
import { FailureAlert } from '../shared/failure-alert';
import type { Loadable } from '../shared/loadable';
import { ColourSwatch } from './colour-swatch';

/** The `schema` of the result document this panel understands (docs/api.md 0.7.0, `getModuleResult`). */
export const UI_CONTRAST_SCHEMA = 'ui_contrast.summary/1';

/** What a run judges at most, constants of the module version (docs/ui-contrast.md 5.2), told in the note. */
export const MAX_EXPORTS = 4;
export const MAX_SCREENS = 8;
export const MAX_ITEMS = 12;

/** The modes of the simulation, in the order of the document (docs/ui-contrast.md 4.5). */
export const VISION_MODES = ['protanopia', 'deuteranopia', 'tritanopia'] as const;

/** `null`: the result has a `schema` that this build does not know, so nothing of it is shown. */
type Summary = UiContrastSummary | null;

/**
 * The module `ui_contrast` in a run (docs/ui-contrast.md 5.2): the exports found and judged, the level in force, the
 * state of each export, its counts, its screens and a card for each judged element with the two colours, the ratio
 * beside the requirement and the three colour-vision simulations painted from the colours of the document. Nothing is
 * recomputed here: a statistic the rules did not compute says "not judged", never 0. The text that comes from the
 * exports (a path, a name, an engine, a build label, a screen or element id) is plain text in a bidi isolate.
 */
@Component({
  selector: 'app-ui-contrast-panel',
  imports: [ColourSwatch, FailureAlert, NgTemplateOutlet, TranslatePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './ui-contrast-panel.html',
})
export class UiContrastPanel {
  private readonly api = inject(ApiClient);

  readonly runId = input.required<string>();
  /** The module's row in the run: the result is read when `hasResult`. */
  readonly row = input.required<{ readonly moduleId: string; readonly hasResult: boolean }>();
  /** The user asked to see the findings of this module. */
  readonly showFindings = output<void>();

  protected readonly labels = inject(EnumLabels);
  protected readonly neutral = neutralize;
  protected readonly isolate = isolate;
  protected readonly modes = VISION_MODES;
  protected readonly limits = {
    maxExports: MAX_EXPORTS,
    maxScreens: MAX_SCREENS,
    maxItems: MAX_ITEMS,
  };

  protected readonly result = signal<Loadable<Summary>>({ kind: 'loading' });
  /** A result of a `schema` that is not known leaves the section empty. */
  protected readonly visible = computed(() => {
    const state = this.result();
    return state.kind !== 'ready' || state.data !== null;
  });

  /** A ratio of the document (hundredths) as the number the text shows: 447 reads 4.47. */
  protected ratio(hundredths: number): number {
    return hundredths / 100;
  }

  /** The rules wrote this export's statistics (B26); for an `ok` export they are `null` until then. */
  protected judged(entry: UiContrastEntry): boolean {
    return entry.state !== 'ok' || entry.failingText !== null;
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
      data: result.data.schema === UI_CONTRAST_SCHEMA ? result.data.document : null,
    });
  }
}
