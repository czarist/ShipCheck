import { ChangeDetectionStrategy, Component, computed, inject, input } from '@angular/core';
import type { AudioCuesEntry } from '../api/models';
import { I18nService } from '../i18n/i18n.service';
import { TranslatePipe } from '../i18n/translate.pipe';
import {
  type Mark,
  TIMELINE_SLOTS,
  firstUncoveredSlot,
  secondsOfMs,
  timelineSlots,
} from './series';

const SLOT_WIDTH = 10;
const WIDTH = 160;
const HEIGHT = 76;
const PLOT_HEIGHT = 56;
const BASELINE = PLOT_HEIGHT + 2;

/**
 * The shape of one play session (docs/audio-cues.md 5.2, `timeline`): 16 equal slices of time, the bar of each is
 * the number of audio events in it. A slice that holds occurrences of essential cues without a usable visual
 * alternative has a highlighted band behind the bar and a narrower bar of its own count, and a tick under the
 * axis marks each uncovered time that the cues list (`uncoveredMs`). The highlight is never the colour alone: it
 * is a band and a bar of another width, and a table has every number. Hand-written SVG in the theme colours; the
 * picture is an image for assistive technology with a sentence that says what it shows. Nothing moves.
 */
@Component({
  selector: 'app-audio-timeline',
  imports: [TranslatePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <figure class="flex flex-col gap-2">
      <svg
        class="h-28 w-full text-accent"
        role="img"
        preserveAspectRatio="none"
        [attr.viewBox]="'0 0 ' + width + ' ' + height"
        [attr.aria-label]="alt()"
        data-chart="audio-timeline"
      >
        <line
          class="stroke-line"
          x1="0"
          [attr.x2]="width"
          [attr.y1]="baseline"
          [attr.y2]="baseline"
          stroke-width="1"
          vector-effect="non-scaling-stroke"
        />
        @for (bar of shapes(); track bar.slot) {
          @if (bar.uncoveredHeight > 0) {
            <rect
              class="text-warning"
              fill="currentColor"
              fill-opacity="0.25"
              data-chart-part="gap-band"
              [attr.x]="bar.x"
              y="0"
              [attr.width]="slotWidth"
              [attr.height]="baseline"
            />
          }
          @if (bar.audioHeight > 0) {
            <rect
              fill="currentColor"
              [attr.x]="bar.x + 1"
              [attr.y]="baseline - bar.audioHeight"
              [attr.width]="slotWidth - 2"
              [attr.height]="bar.audioHeight"
            />
          }
          @if (bar.uncoveredHeight > 0) {
            <rect
              class="text-warning"
              fill="currentColor"
              data-chart-part="gap-bar"
              [attr.x]="bar.x + 3"
              [attr.y]="baseline - bar.uncoveredHeight"
              [attr.width]="slotWidth - 6"
              [attr.height]="bar.uncoveredHeight"
            />
          }
        }
        @for (mark of marks(); track mark.ms) {
          <line
            class="stroke-warning"
            stroke-width="2"
            data-chart-part="gap-mark"
            vector-effect="non-scaling-stroke"
            [attr.x1]="(mark.left * width) / 100"
            [attr.x2]="(mark.left * width) / 100"
            [attr.y1]="baseline + 3"
            [attr.y2]="height"
          />
        }
      </svg>
      <figcaption class="flex flex-wrap justify-between gap-x-4 text-sm text-muted">
        <span>{{ 'audio_cues.timeline.start' | t }}</span>
        <span data-chart-part="legend">{{ 'audio_cues.timeline.legend' | t }}</span>
        <span>{{ 'audio_cues.timeline.end' | t: { seconds: seconds() } }}</span>
      </figcaption>
      <details class="text-sm">
        <summary class="cursor-pointer font-medium">
          {{ 'audio_cues.chart.show_table' | t }}
        </summary>
        <div
          class="mt-2 max-h-64 overflow-auto"
          role="region"
          tabindex="0"
          [attr.aria-label]="'audio_cues.timeline.title' | t"
        >
          <table class="w-full text-left">
            <caption class="sr-only">
              {{
                'audio_cues.timeline.title' | t
              }}
            </caption>
            <thead>
              <tr class="border-b border-line text-muted">
                <th scope="col" class="py-1 pr-3 font-medium">
                  {{ 'audio_cues.timeline.col_slice' | t }}
                </th>
                <th scope="col" class="py-1 pr-3 font-medium">
                  {{ 'audio_cues.timeline.col_time' | t }}
                </th>
                <th scope="col" class="py-1 pr-3 font-medium">
                  {{ 'audio_cues.timeline.col_audio' | t }}
                </th>
                <th scope="col" class="py-1 font-medium">
                  {{ 'audio_cues.timeline.col_uncovered' | t }}
                </th>
              </tr>
            </thead>
            <tbody>
              @for (row of series().slots; track row.slot) {
                <tr class="border-b border-line" [attr.data-uncovered]="row.uncovered > 0">
                  <th scope="row" class="py-1 pr-3 font-normal">
                    {{ 'audio_cues.timeline.slice' | t: { n: row.slot + 1, total: total } }}
                  </th>
                  <td class="py-1 pr-3">
                    {{
                      'audio_cues.timeline.time'
                        | t: { from: seconds1(row.fromMs), to: seconds1(row.toMs) }
                    }}
                  </td>
                  <td class="py-1 pr-3">{{ 'audio_cues.number' | t: { value: row.audio } }}</td>
                  <td class="py-1">{{ 'audio_cues.number' | t: { value: row.uncovered } }}</td>
                </tr>
              }
            </tbody>
          </table>
        </div>
      </details>
    </figure>
  `,
})
export class AudioTimeline {
  private readonly i18n = inject(I18nService);

  readonly timeline = input.required<AudioCuesEntry['timeline']>();
  /** The span of the session in milliseconds. */
  readonly durationMs = input.required<number>();
  /** The uncovered times listed by the cues, already in time order. */
  readonly marks = input.required<readonly Mark[]>();

  protected readonly width = WIDTH;
  protected readonly height = HEIGHT;
  protected readonly slotWidth = SLOT_WIDTH;
  protected readonly baseline = BASELINE;
  protected readonly total = TIMELINE_SLOTS;
  protected readonly seconds1 = secondsOfMs;

  protected readonly series = computed(() => timelineSlots(this.timeline(), this.durationMs()));
  protected readonly seconds = computed(() => secondsOfMs(this.durationMs()));

  protected readonly shapes = computed(() =>
    this.series().slots.map((slot) => ({
      x: slot.slot * SLOT_WIDTH,
      slot: slot.slot,
      // A slice with an event is always visible, however small its share.
      audioHeight: slot.audio === 0 ? 0 : Math.max(2, Math.round(slot.audioShare * PLOT_HEIGHT)),
      uncoveredHeight:
        slot.uncovered === 0 ? 0 : Math.max(2, Math.round(slot.uncoveredShare * PLOT_HEIGHT)),
    })),
  );

  /** The text alternative of the picture: how many events and gaps, and where the first gap is. */
  protected readonly alt = computed(() => {
    const slots = this.series().slots;
    const audio = slots.reduce((sum, slot) => sum + slot.audio, 0);
    const uncovered = slots.reduce((sum, slot) => sum + slot.uncovered, 0);
    const first = firstUncoveredSlot(slots);
    if (first === null) return this.i18n.t('audio_cues.timeline.alt_clear', { audio });
    return this.i18n.t('audio_cues.timeline.alt', {
      audio,
      uncovered,
      slice: first.slot + 1,
      total: TIMELINE_SLOTS,
    });
  });
}
