import { ChangeDetectionStrategy, Component, computed, inject, input } from '@angular/core';
import { I18nService } from '../i18n/i18n.service';
import { TranslatePipe } from '../i18n/translate.pipe';
import { heatSegments, secondsOfMs } from './series';

/**
 * Where the low-FPS stretches of one scene fall in the session (docs/performance-budget.md 5.2, `lowFps.spans`):
 * a bar for the whole capture and a mark for each stretch (the backend keeps the first four in time order, `runs`
 * is the full count). A mark is a tall block over the bar, never the colour alone: the table has the start and
 * the length of each. Hand-written SVG; nothing moves.
 */
@Component({
  selector: 'app-low-fps-heatmap',
  imports: [TranslatePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <figure class="flex flex-col gap-2">
      <svg
        class="h-8 w-full text-warning"
        role="img"
        preserveAspectRatio="none"
        viewBox="0 0 100 12"
        [attr.aria-label]="alt()"
        data-chart="low-fps-heatmap"
      >
        <rect class="fill-line" x="0" y="4" width="100" height="4" />
        @for (segment of segments(); track segment.index) {
          <rect
            fill="currentColor"
            [attr.x]="segment.left"
            y="0"
            [attr.width]="segment.width"
            height="12"
          />
        }
      </svg>
      <figcaption class="flex justify-between text-sm text-muted">
        <span>{{ 'performance_budget.duration.seconds' | t: { seconds: 0 } }}</span>
        <span>{{ 'performance_budget.duration.seconds' | t: { seconds: seconds() } }}</span>
      </figcaption>
      @if (runs() > segments().length) {
        <p class="text-sm text-muted" data-chart-part="more">
          {{ 'performance_budget.heatmap.more' | t: { shown: segments().length, runs: runs() } }}
        </p>
      }
      <details class="text-sm">
        <summary class="cursor-pointer font-medium">
          {{ 'performance_budget.chart.show_table' | t }}
        </summary>
        <div
          class="mt-2 max-h-64 overflow-auto"
          role="region"
          tabindex="0"
          [attr.aria-label]="'performance_budget.heatmap.title' | t"
        >
          <table class="w-full text-left">
            <caption class="sr-only">
              {{
                'performance_budget.heatmap.title' | t
              }}
            </caption>
            <thead>
              <tr class="border-b border-line text-muted">
                <th scope="col" class="py-1 pr-3 font-medium">
                  {{ 'performance_budget.heatmap.col_start' | t }}
                </th>
                <th scope="col" class="py-1 font-medium">
                  {{ 'performance_budget.heatmap.col_length' | t }}
                </th>
              </tr>
            </thead>
            <tbody>
              @for (segment of segments(); track segment.index) {
                <tr class="border-b border-line">
                  <th scope="row" class="py-1 pr-3 font-normal">
                    {{ 'performance_budget.number' | t: { value: segment.startMs } }}
                  </th>
                  <td class="py-1">
                    {{ 'performance_budget.number' | t: { value: segment.durationMs } }}
                  </td>
                </tr>
              }
            </tbody>
          </table>
        </div>
      </details>
    </figure>
  `,
})
export class LowFpsHeatmap {
  private readonly i18n = inject(I18nService);

  /** `lowFps.spans`: pairs of `[startMs, durationMs]`. */
  readonly spans = input.required<readonly (readonly number[])[]>();
  /** The stretches counted in all (`lowFps.runs`), which may be more than `spans` has. */
  readonly runs = input.required<number>();
  /** The span of the capture in milliseconds: the bar is as long as the session. */
  readonly spanMs = input.required<number>();

  protected readonly segments = computed(() => heatSegments(this.spans(), this.spanMs()));
  protected readonly seconds = computed(() => secondsOfMs(this.spanMs()));

  protected readonly alt = computed(() => {
    const segments = this.segments();
    const first = segments[0];
    if (first === undefined) return this.i18n.t('performance_budget.heatmap.alt_none');
    return this.i18n.t('performance_budget.heatmap.alt', {
      runs: this.runs(),
      shown: segments.length,
      from: secondsOfMs(first.startMs),
      length: secondsOfMs(first.durationMs),
    });
  });
}
