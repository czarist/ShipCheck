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
import type { AudioCuesCue, AudioCuesSummary } from '../api/models';
import { whenBackendReady } from '../desktop/backend-ready';
import { isolate, neutralize } from '../i18n/bidi';
import { EnumLabels } from '../i18n/enum-labels';
import { TranslatePipe } from '../i18n/translate.pipe';
import { FailureAlert } from '../shared/failure-alert';
import type { Loadable } from '../shared/loadable';
import { AudioTimeline } from './audio-timeline';
import {
  MAX_CUES,
  MAX_LOGS,
  MAX_UNCOVERED_TIMES,
  secondsOfMs,
  uncoveredMarks,
  uncoveredOf,
} from './series';

/** The `schema` of the result document this panel understands (docs/api.md 0.6.0, `getModuleResult`). */
export const AUDIO_CUES_SCHEMA = 'audio_cues.summary/1';

/** `null`: the result has a `schema` that this build does not know, so nothing of it is shown. */
type Summary = AudioCuesSummary | null;

/**
 * The module `audio_cues` in a run (docs/audio-cues.md 5.2): how many logs were found and judged, the two
 * properties in force, the state of each log and a card for each essential cue with its counts, the window and the
 * direction setting beside it, plus the timeline of the session with its uncovered times highlighted. A statistic
 * that was not computed says "not judged", never 0. The text that comes from the logs (a path, a name, an engine, a
 * build label, a cue id) is plain text in a bidi isolate; the numbers and the words around them come from the keys.
 */
@Component({
  selector: 'app-audio-cues-panel',
  imports: [AudioTimeline, FailureAlert, NgTemplateOutlet, TranslatePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './audio-cues-panel.html',
})
export class AudioCuesPanel {
  private readonly api = inject(ApiClient);

  readonly runId = input.required<string>();
  /** The module's row in the run: the result is read when `hasResult`. */
  readonly row = input.required<{ readonly moduleId: string; readonly hasResult: boolean }>();
  /** The user asked to see the findings of this module. */
  readonly showFindings = output<void>();

  protected readonly labels = inject(EnumLabels);
  protected readonly neutral = neutralize;
  protected readonly isolate = isolate;
  protected readonly secondsOfMs = secondsOfMs;
  protected readonly uncoveredOf = uncoveredOf;
  protected readonly limits = {
    maxLogs: MAX_LOGS,
    maxCues: MAX_CUES,
    maxTimes: MAX_UNCOVERED_TIMES,
  };

  protected readonly result = signal<Loadable<Summary>>({ kind: 'loading' });
  /** A result of a `schema` that is not known leaves the section empty. */
  protected readonly visible = computed(() => {
    const state = this.result();
    return state.kind !== 'ready' || state.data !== null;
  });

  /** The uncovered times of each log, in the order of `logs` (computed once per result, not at every check). */
  protected readonly marksByLog = computed(() => {
    const state = this.result();
    return state.kind === 'ready' && state.data !== null
      ? state.data.logs.map((entry) => uncoveredMarks(entry.cues, entry.durationMs))
      : [];
  });

  /** A cue is judged when the rules wrote its statistics (B21); before that every statistic is `null`. */
  protected judged(cue: AudioCuesCue): boolean {
    return cue.missed !== null && cue.covered !== null && cue.directionLost !== null;
  }

  /** The times that the cue lists are fewer than its uncovered occurrences when more than eight are uncovered. */
  protected moreTimes(cue: AudioCuesCue): number {
    const total = uncoveredOf(cue);
    return total === null ? 0 : Math.max(0, total - (cue.uncoveredMs?.length ?? 0));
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
      data: result.data.schema === AUDIO_CUES_SCHEMA ? result.data.document : null,
    });
  }
}
