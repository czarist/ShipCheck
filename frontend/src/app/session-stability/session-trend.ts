import { ChangeDetectionStrategy, Component, computed, inject, input } from '@angular/core';
import { I18nService } from '../i18n/i18n.service';
import { TranslatePipe } from '../i18n/translate.pipe';
import { formatLevel, minutesOf } from './format';
import { trendView } from './trend';

/**
 * The 32-slot trend of one resource (docs/session-stability.md 5.2, `series`): the level of each slot over the
 * analysed window as a line, a cross on the baseline under each slot without samples (the line breaks there) and a
 * dashed vertical line, with a triangle on top, at the slot of the step when there is one. The colour is never the
 * only signal: the cross, the dashes and the triangle have their own shapes, and a table with the 32 values (open on
 * request) says the same in words. The numbers come from the document and are not recomputed.
 */
@Component({
  selector: 'app-session-trend',
  imports: [TranslatePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <figure class="flex flex-col gap-2">
      <svg
        class="h-32 w-full rounded border border-line bg-bg text-accent"
        role="img"
        data-chart="session-trend"
        [attr.viewBox]="'0 0 ' + view().width + ' ' + view().height"
        [attr.aria-label]="alt()"
      >
        <line
          class="stroke-line"
          x1="0"
          [attr.x2]="view().width"
          [attr.y1]="view().baseline - 4"
          [attr.y2]="view().baseline - 4"
          stroke-width="1"
          vector-effect="non-scaling-stroke"
        />
        @if (view().step; as step) {
          <line
            class="stroke-warning"
            data-chart-part="step"
            [attr.data-slot]="step.slot"
            [attr.x1]="step.x"
            [attr.x2]="step.x"
            y1="6"
            [attr.y2]="view().baseline - 4"
            stroke-width="2"
            stroke-dasharray="4 3"
            vector-effect="non-scaling-stroke"
          />
          <polygon
            class="fill-warning"
            data-chart-part="step-mark"
            [attr.points]="step.x - 4 + ',2 ' + (step.x + 4) + ',2 ' + step.x + ',9'"
          />
        }
        @for (line of view().lines; track $index) {
          <polyline
            data-chart-part="line"
            fill="none"
            stroke="currentColor"
            stroke-width="2"
            vector-effect="non-scaling-stroke"
            [attr.points]="line"
          />
        }
        @for (point of view().points; track point.slot) {
          @if (point.y === null) {
            <path
              class="stroke-muted"
              data-chart-part="empty-slot"
              fill="none"
              stroke-width="2"
              vector-effect="non-scaling-stroke"
              [attr.d]="
                'M' +
                (point.x - 3) +
                ',' +
                (view().baseline - 8) +
                ' l6,6 M' +
                (point.x + 3) +
                ',' +
                (view().baseline - 8) +
                ' l-6,6'
              "
            />
          } @else {
            <circle
              data-chart-part="point"
              fill="currentColor"
              r="2"
              [attr.cx]="point.x"
              [attr.cy]="point.y"
            />
          }
        }
      </svg>
      <figcaption class="text-sm text-muted" data-chart-part="legend">
        {{ 'session_stability.trend_chart.legend' | t }}
        @if (range(); as r) {
          <span data-chart-part="range">
            {{ 'session_stability.trend_chart.range' | t: r }}
          </span>
        }
      </figcaption>
      <details data-part="trend-table">
        <summary class="cursor-pointer text-sm font-semibold">
          {{ 'session_stability.trend_chart.show_values' | t }}
        </summary>
        <div class="overflow-x-auto">
          <table class="w-full text-left text-sm">
            <caption class="sr-only">
              {{
                'session_stability.trend_chart.caption' | t
              }}
            </caption>
            <thead>
              <tr class="border-b border-line">
                <th scope="col" class="py-1 pr-4">
                  {{ 'session_stability.trend_chart.col_slot' | t }}
                </th>
                <th scope="col" class="py-1 pr-4">
                  {{ 'session_stability.trend_chart.col_time' | t }}
                </th>
                <th scope="col" class="py-1">
                  {{ 'session_stability.trend_chart.col_level' | t }}
                </th>
              </tr>
            </thead>
            <tbody>
              @for (point of view().points; track point.slot) {
                <tr class="border-b border-line" [attr.data-slot]="point.slot">
                  <th scope="row" class="py-1 pr-4 font-normal">
                    {{ 'session_stability.number' | t: { value: point.slot + 1 } }}
                  </th>
                  <td class="py-1 pr-4" data-part="slot-time">
                    {{ 'session_stability.minutes' | t: { value: minutes(point.timeMs) } }}
                  </td>
                  <td class="py-1" data-part="slot-level">
                    @if (point.value === null) {
                      <span class="text-muted">{{
                        'session_stability.trend_chart.no_samples' | t
                      }}</span>
                    } @else {
                      {{ level(point.value) }}
                    }
                    @if (view().step?.slot === point.slot) {
                      <span data-part="slot-step">
                        ({{ 'session_stability.trend_chart.step_here' | t }})
                      </span>
                    }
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
export class SessionTrend {
  private readonly i18n = inject(I18nService);

  readonly series = input.required<readonly (number | null)[]>();
  readonly warmupMs = input.required<number>();
  readonly analyzedMs = input.required<number>();
  readonly stepMs = input<number | null>(null);
  /** `bytes` or `count`: the unit the document gives the resource. */
  readonly unit = input.required<string>();
  /** The sentence for assistive technology, already translated by the parent. */
  readonly alt = input.required<string>();

  protected readonly view = computed(() =>
    trendView(this.series(), this.warmupMs(), this.analyzedMs(), this.stepMs()),
  );

  protected readonly range = computed(() => {
    const { min, max } = this.view();
    return min === null || max === null ? null : { min: this.level(min), max: this.level(max) };
  });

  protected minutes(ms: number): number {
    return minutesOf(ms);
  }

  protected level(value: number): string {
    return formatLevel(value, this.unit(), this.i18n.active());
  }
}
