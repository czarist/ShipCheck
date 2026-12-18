import { ChangeDetectionStrategy, Component, computed, input } from '@angular/core';
import type { LayoutStressItem, LayoutStressSafeArea } from '../api/models';
import { TranslatePipe } from '../i18n/translate.pipe';
import { figureView } from './figure';

/**
 * One layout of the result drawn to scale (docs/layout-stress.md 5.2): the outline of the viewport, the dashed
 * outline of the safe area when there is one, and the failing boxes (a solid outline for an interactive element, a
 * dashed one for the others) with their number. The colour is never the only signal: the numbers and the outlines
 * differ, and the table beside the figure has every box in words. The picture is an image for assistive
 * technology with a sentence that says what it shows; the numbers come from the document and are not recomputed.
 */
@Component({
  selector: 'app-layout-figure',
  imports: [TranslatePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <figure class="flex flex-col gap-2">
      <svg
        class="max-h-64 w-full rounded border border-line bg-bg"
        role="img"
        data-chart="layout-figure"
        [attr.viewBox]="view().viewBox"
        [attr.aria-label]="alt()"
      >
        <rect
          class="stroke-fg"
          fill="none"
          stroke-width="2"
          vector-effect="non-scaling-stroke"
          data-chart-part="viewport"
          x="0"
          y="0"
          [attr.width]="width()"
          [attr.height]="height()"
        />
        @if (safeArea(); as safe) {
          <rect
            class="stroke-info"
            fill="none"
            stroke-width="2"
            stroke-dasharray="12 6"
            vector-effect="non-scaling-stroke"
            data-chart-part="safe-area"
            [attr.x]="safe.x"
            [attr.y]="safe.y"
            [attr.width]="safe.w"
            [attr.height]="safe.h"
          />
        }
        @for (box of view().boxes; track box.n) {
          <rect
            class="text-warning"
            fill="currentColor"
            fill-opacity="0.25"
            stroke="currentColor"
            stroke-width="2"
            vector-effect="non-scaling-stroke"
            data-chart-part="box"
            [attr.data-interactive]="box.interactive"
            [attr.stroke-dasharray]="box.interactive ? null : '2 3'"
            [attr.x]="box.x"
            [attr.y]="box.y"
            [attr.width]="box.w"
            [attr.height]="box.h"
          />
          <text
            class="fill-fg"
            font-weight="700"
            data-chart-part="box-number"
            [attr.x]="box.labelX"
            [attr.y]="box.labelY"
            [attr.font-size]="view().fontSize"
          >
            {{ box.n }}
          </text>
        }
      </svg>
      <figcaption class="text-sm text-muted" data-chart-part="legend">
        {{ 'layout_stress.figure.legend' | t }}
      </figcaption>
    </figure>
  `,
})
export class LayoutFigure {
  readonly width = input.required<number>();
  readonly height = input.required<number>();
  readonly safeArea = input<LayoutStressSafeArea | null>(null);
  readonly items = input.required<readonly LayoutStressItem[]>();
  /** The sentence for assistive technology, already translated by the parent. */
  readonly alt = input.required<string>();

  protected readonly view = computed(() => figureView(this.width(), this.height(), this.items()));
}
