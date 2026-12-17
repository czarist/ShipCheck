import { ChangeDetectionStrategy, Component, computed, inject, input } from '@angular/core';
import type { PerformanceBudgetScene } from '../api/models';
import { I18nService } from '../i18n/i18n.service';
import { TranslatePipe } from '../i18n/translate.pipe';
import { budgetUs, fpsOfUs, msOfUs, stripSlots, worstSlot } from './series';

const SLOT_WIDTH = 10;
const WIDTH = 160;
const HEIGHT = 64;
const PLOT_HEIGHT = 58;

/**
 * The frame time of one scene over its frames (docs/performance-budget.md 5.2, `strip`): 16 slices in order, the
 * bar of each is the largest frame time of the slice. The dashed line is the frame time that the FPS budget of
 * the scene allows. An empty slice has no bar (it is not 0). Hand-written SVG in the theme colours; the picture is
 * an image for assistive technology with a sentence that says what it shows, and a table has every slice.
 * Nothing moves, so there is nothing to switch off for `prefers-reduced-motion`.
 */
@Component({
  selector: 'app-frame-timeline',
  imports: [TranslatePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <figure class="flex flex-col gap-2">
      <svg
        class="h-24 w-full text-accent"
        role="img"
        preserveAspectRatio="none"
        [attr.viewBox]="'0 0 ' + width + ' ' + height"
        [attr.aria-label]="alt()"
        data-chart="frame-timeline"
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
          @if (bar.height > 0) {
            <rect
              fill="currentColor"
              [attr.x]="bar.x"
              [attr.y]="bar.y"
              [attr.width]="slotWidth - 1"
              [attr.height]="bar.height"
            />
          }
        }
        @if (limitY() !== null) {
          <line
            class="stroke-warning"
            stroke-dasharray="4 3"
            stroke-width="2"
            x1="0"
            [attr.x2]="width"
            [attr.y1]="limitY()"
            [attr.y2]="limitY()"
            vector-effect="non-scaling-stroke"
            data-chart-part="budget-line"
          />
        }
      </svg>
      <figcaption class="flex flex-wrap justify-between gap-x-4 text-sm text-muted">
        <span>{{ 'performance_budget.timeline.start' | t }}</span>
        @if (limitMs(); as ms) {
          <span data-chart-part="budget-note">
            {{ 'performance_budget.timeline.budget_line' | t: { ms: ms, fps: minFps() ?? 0 } }}
          </span>
        }
        <span>{{ 'performance_budget.timeline.end' | t }}</span>
      </figcaption>
      <details class="text-sm">
        <summary class="cursor-pointer font-medium">
          {{ 'performance_budget.chart.show_table' | t }}
        </summary>
        <div
          class="mt-2 max-h-64 overflow-auto"
          role="region"
          tabindex="0"
          [attr.aria-label]="'performance_budget.timeline.title' | t"
        >
          <table class="w-full text-left">
            <caption class="sr-only">
              {{
                'performance_budget.timeline.title' | t
              }}
            </caption>
            <thead>
              <tr class="border-b border-line text-muted">
                <th scope="col" class="py-1 pr-3 font-medium">
                  {{ 'performance_budget.timeline.col_slice' | t }}
                </th>
                <th scope="col" class="py-1 pr-3 font-medium">
                  {{ 'performance_budget.timeline.col_mean' | t }}
                </th>
                <th scope="col" class="py-1 pr-3 font-medium">
                  {{ 'performance_budget.timeline.col_worst' | t }}
                </th>
                <th scope="col" class="py-1 font-medium">
                  {{ 'performance_budget.timeline.col_fps' | t }}
                </th>
              </tr>
            </thead>
            <tbody>
              @for (row of rows(); track row.slot) {
                <tr class="border-b border-line">
                  <th scope="row" class="py-1 pr-3 font-normal">
                    {{ 'performance_budget.timeline.slice' | t: { n: row.slot + 1, total: total } }}
                  </th>
                  @if (row.maxMs === null) {
                    <td class="py-1 text-muted" colspan="3">
                      {{ 'performance_budget.timeline.empty_slice' | t }}
                    </td>
                  } @else {
                    <td class="py-1 pr-3">
                      {{ 'performance_budget.number' | t: { value: row.avgMs ?? 0 } }}
                    </td>
                    <td class="py-1 pr-3">
                      {{ 'performance_budget.number' | t: { value: row.maxMs } }}
                    </td>
                    <td class="py-1">
                      @if (row.fps === null) {
                        <span class="text-muted">{{ 'performance_budget.not_measured' | t }}</span>
                      } @else {
                        {{ 'performance_budget.number' | t: { value: row.fps } }}
                      }
                    </td>
                  }
                </tr>
              }
            </tbody>
          </table>
        </div>
      </details>
    </figure>
  `,
})
export class FrameTimeline {
  private readonly i18n = inject(I18nService);

  readonly scene = input.required<Pick<PerformanceBudgetScene, 'strip' | 'budget'>>();

  protected readonly width = WIDTH;
  protected readonly height = HEIGHT;
  protected readonly slotWidth = SLOT_WIDTH;
  protected readonly baseline = PLOT_HEIGHT + 3;
  protected readonly total = 16;

  protected readonly minFps = computed(() => this.scene().budget?.minFps ?? null);
  private readonly limit = computed(() => budgetUs(this.minFps()));
  private readonly series = computed(() => stripSlots(this.scene().strip, this.limit()));
  protected readonly limitMs = computed(() => {
    const limit = this.limit();
    return limit === null ? null : msOfUs(limit);
  });
  protected readonly limitY = computed(() => {
    const limit = this.limit();
    const { scaleUs } = this.series();
    return limit === null || scaleUs === 0
      ? null
      : PLOT_HEIGHT + 2 - Math.round((limit / scaleUs) * PLOT_HEIGHT);
  });

  protected readonly shapes = computed(() =>
    this.series().slots.map((slot) => {
      // A slice with a frame is always visible, however small its share.
      const height = slot.maxUs === null ? 0 : Math.max(2, Math.round(slot.share * PLOT_HEIGHT));
      return { slot: slot.slot, x: slot.slot * SLOT_WIDTH, y: PLOT_HEIGHT + 2 - height, height };
    }),
  );

  protected readonly rows = computed(() =>
    this.series().slots.map((slot) => ({
      slot: slot.slot,
      avgMs: slot.avgUs === null ? null : msOfUs(slot.avgUs),
      maxMs: slot.maxUs === null ? null : msOfUs(slot.maxUs),
      fps: slot.maxUs === null ? null : fpsOfUs(slot.maxUs),
    })),
  );

  /** The text alternative of the picture: where the frame time is worst, or that no slice has a frame. */
  protected readonly alt = computed(() => {
    const worst = worstSlot(this.series().slots);
    if (worst === null || worst.maxUs === null)
      return this.i18n.t('performance_budget.timeline.alt_none');
    return this.i18n.t('performance_budget.timeline.alt', {
      slice: worst.slot + 1,
      total: 16,
      ms: msOfUs(worst.maxUs),
      fps: fpsOfUs(worst.maxUs) ?? 0,
    });
  });
}
