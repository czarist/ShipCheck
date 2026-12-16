import { ChangeDetectionStrategy, Component, computed, inject, input } from '@angular/core';
import type { InputSequenceEntry } from '../api/models';
import { I18nService } from '../i18n/i18n.service';
import { TranslatePipe } from '../i18n/translate.pipe';
import { activityBars, busiestBar } from './series';

/** The drawing is 48 bars of 10 units: the width of the viewBox follows the slots of the contract. */
const BAR_WIDTH = 10;
const HEIGHT = 64;
const PLOT_HEIGHT = 58;

/**
 * The timeline of one recording (docs/input-sequence.md 5.2, `activity`): how many rows of raw input fell in each
 * of the 48 slices of its span. Hand-written SVG with the theme colour; the picture is an image for assistive
 * technology, with a sentence that says what it shows and a table with every slice for who cannot see it.
 * Nothing moves, so there is nothing to switch off for `prefers-reduced-motion`.
 */
@Component({
  selector: 'app-activity-timeline',
  imports: [TranslatePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <figure class="flex flex-col gap-2">
      <svg
        class="h-20 w-full text-accent"
        role="img"
        preserveAspectRatio="none"
        [attr.viewBox]="'0 0 ' + width() + ' ' + height"
        [attr.aria-label]="alt()"
        data-chart="timeline"
      >
        <line
          class="stroke-line"
          x1="0"
          [attr.x2]="width()"
          [attr.y1]="baseline"
          [attr.y2]="baseline"
          stroke-width="1"
          vector-effect="non-scaling-stroke"
        />
        @for (bar of shapes(); track bar.slot) {
          <rect
            fill="currentColor"
            [attr.x]="bar.x"
            [attr.y]="bar.y"
            [attr.width]="barWidth - 1"
            [attr.height]="bar.height"
          />
        }
      </svg>
      <figcaption class="flex justify-between text-sm text-muted">
        <span>{{ 'input_sequence.duration.seconds' | t: { seconds: 0 } }}</span>
        <span>{{ 'input_sequence.duration.seconds' | t: { seconds: seconds() } }}</span>
      </figcaption>
      <details class="text-sm">
        <summary class="cursor-pointer font-medium">
          {{ 'input_sequence.chart.show_table' | t }}
        </summary>
        <div
          class="mt-2 max-h-64 overflow-auto"
          role="region"
          tabindex="0"
          [attr.aria-label]="'input_sequence.timeline.title' | t"
        >
          <table class="w-full text-left">
            <caption class="sr-only">
              {{
                'input_sequence.timeline.title' | t
              }}
            </caption>
            <thead>
              <tr class="border-b border-line text-muted">
                <th scope="col" class="py-1 pr-3 font-medium">
                  {{ 'input_sequence.timeline.col_slice' | t }}
                </th>
                <th scope="col" class="py-1 font-medium">
                  {{ 'input_sequence.timeline.col_rows' | t }}
                </th>
              </tr>
            </thead>
            <tbody>
              @for (bar of bars(); track bar.slot) {
                <tr class="border-b border-line">
                  <th scope="row" class="py-1 pr-3 font-normal">
                    {{
                      'input_sequence.timeline.slice'
                        | t: { from: bar.startMs / 1000, to: bar.endMs / 1000 }
                    }}
                  </th>
                  <td class="py-1">{{ 'input_sequence.number' | t: { value: bar.count } }}</td>
                </tr>
              }
            </tbody>
          </table>
        </div>
      </details>
    </figure>
  `,
})
export class ActivityTimeline {
  private readonly i18n = inject(I18nService);

  readonly entry = input.required<Pick<InputSequenceEntry, 'activity' | 'durationMs'>>();

  protected readonly barWidth = BAR_WIDTH;
  protected readonly height = HEIGHT;
  protected readonly baseline = PLOT_HEIGHT + 3;

  protected readonly bars = computed(() => activityBars(this.entry()));
  protected readonly width = computed(() => Math.max(1, this.bars().length) * BAR_WIDTH);
  protected readonly seconds = computed(() => Math.round(this.entry().durationMs / 100) / 10);
  protected readonly shapes = computed(() =>
    this.bars().map((bar) => {
      // A slice with rows is always visible, however small its share.
      const height = bar.count > 0 ? Math.max(2, Math.round(bar.share * PLOT_HEIGHT)) : 0;
      return { slot: bar.slot, x: bar.slot * BAR_WIDTH, y: PLOT_HEIGHT + 2 - height, height };
    }),
  );

  /** The text alternative of the picture: where the input is busiest, or that there is none. */
  protected readonly alt = computed(() => {
    const busiest = busiestBar(this.bars());
    if (busiest === null) return this.i18n.t('input_sequence.timeline.alt_none');
    return this.i18n.t('input_sequence.timeline.alt', {
      from: busiest.startMs / 1000,
      to: busiest.endMs / 1000,
      count: busiest.count,
    });
  });
}
