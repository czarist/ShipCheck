import { ChangeDetectionStrategy, Component, computed, inject, input } from '@angular/core';
import { I18nService } from '../i18n/i18n.service';
import { TranslatePipe } from '../i18n/translate.pipe';
import { curvePoints, curveRuns } from './series';

const WIDTH = 260;
const HEIGHT = 170;
const LEFT = 34;
const TOP = 8;
const PLOT_W = 216;
const PLOT_H = 136;
const TICKS = [0, 500, 1000] as const;

const px = (rawPermille: number): number => LEFT + (rawPermille / 1000) * PLOT_W;
const py = (appliedPermille: number): number => TOP + PLOT_H - (appliedPermille / 1000) * PLOT_H;
const round = (value: number): number => Math.round(value * 10) / 10;

/**
 * The transfer curve of one control (docs/input-sequence.md 4.4): the applied value against the raw one, in
 * 16 steps. A step without a pair is a hole: the line stops before it and starts again after it, it never
 * crosses it and it is never drawn as 0. The dashed diagonal is "applied equals raw". Hand-written SVG in the
 * theme colours; the picture is an image with a text alternative, and the table has every step.
 */
@Component({
  selector: 'app-curve-chart',
  imports: [TranslatePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <figure class="flex flex-col gap-2">
      <svg
        class="h-44 w-full max-w-xs text-accent"
        role="img"
        [attr.viewBox]="'0 0 ' + w + ' ' + h"
        [attr.aria-label]="alt()"
        data-chart="curve"
      >
        @for (tick of ticks; track tick) {
          <line
            class="stroke-line"
            [attr.x1]="left"
            [attr.x2]="left + plotW"
            [attr.y1]="y(tick)"
            [attr.y2]="y(tick)"
            stroke-width="1"
          />
          <text
            class="fill-muted"
            font-size="9"
            text-anchor="end"
            [attr.x]="left - 4"
            [attr.y]="y(tick) + 3"
          >
            {{ 'input_sequence.number' | t: { value: tick } }}
          </text>
          <text
            class="fill-muted"
            font-size="9"
            text-anchor="middle"
            [attr.x]="x(tick)"
            [attr.y]="h - 4"
          >
            {{ 'input_sequence.number' | t: { value: tick } }}
          </text>
        }
        <line
          class="stroke-muted"
          stroke-dasharray="4 3"
          stroke-width="1"
          [attr.x1]="x(0)"
          [attr.y1]="y(0)"
          [attr.x2]="x(1000)"
          [attr.y2]="y(1000)"
        />
        @for (line of lines(); track $index) {
          <polyline
            fill="none"
            stroke="currentColor"
            stroke-width="2"
            stroke-linejoin="round"
            [attr.points]="line"
          />
        }
        @for (dot of dots(); track dot.bucket) {
          <circle fill="currentColor" r="2.5" [attr.cx]="dot.cx" [attr.cy]="dot.cy" />
        }
      </svg>
      <figcaption class="text-sm text-muted">
        {{ 'input_sequence.curve.legend' | t }}
      </figcaption>
      <details class="text-sm">
        <summary class="cursor-pointer font-medium">
          {{ 'input_sequence.chart.show_table' | t }}
        </summary>
        <div
          class="mt-2 max-h-64 overflow-auto"
          role="region"
          tabindex="0"
          [attr.aria-label]="'input_sequence.curve.title' | t"
        >
          <table class="w-full text-left">
            <caption class="sr-only">
              {{
                'input_sequence.curve.title' | t
              }}
            </caption>
            <thead>
              <tr class="border-b border-line text-muted">
                <th scope="col" class="py-1 pr-3 font-medium">
                  {{ 'input_sequence.curve.col_raw' | t }}
                </th>
                <th scope="col" class="py-1 font-medium">
                  {{ 'input_sequence.curve.col_applied' | t }}
                </th>
              </tr>
            </thead>
            <tbody>
              @for (point of points(); track point.bucket) {
                <tr class="border-b border-line">
                  <th scope="row" class="py-1 pr-3 font-normal">
                    {{
                      'input_sequence.curve.step'
                        | t: { from: point.fromPermille, to: point.toPermille }
                    }}
                  </th>
                  <td class="py-1">
                    @if (point.appliedPermille === null) {
                      <span class="text-muted">{{ 'input_sequence.curve.no_samples' | t }}</span>
                    } @else {
                      {{ 'input_sequence.number' | t: { value: point.appliedPermille } }}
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
export class CurveChart {
  private readonly i18n = inject(I18nService);

  /** The 16 buckets of `InputSequenceControl.curve`, each a mean applied permille or `null`. */
  readonly curve = input.required<readonly (number | null)[]>();

  protected readonly w = WIDTH;
  protected readonly h = HEIGHT;
  protected readonly left = LEFT;
  protected readonly plotW = PLOT_W;
  protected readonly ticks = TICKS;
  protected readonly x = px;
  protected readonly y = py;

  protected readonly points = computed(() => curvePoints(this.curve()));
  /** One polyline per run of buckets that have a value; a run of one is only its dot. */
  protected readonly lines = computed((): readonly string[] =>
    curveRuns(this.points())
      .filter((run) => run.length > 1)
      .map((run) =>
        run
          .map(
            (point) =>
              `${round(px(point.rawPermille))},${round(py(point.appliedPermille as number))}`,
          )
          .join(' '),
      ),
  );
  protected readonly dots = computed(() =>
    this.points()
      .filter((point) => point.appliedPermille !== null)
      .map((point) => ({
        bucket: point.bucket,
        cx: round(px(point.rawPermille)),
        cy: round(py(point.appliedPermille as number)),
      })),
  );

  protected readonly alt = computed(() =>
    this.i18n.t('input_sequence.curve.alt', {
      measured: this.dots().length,
      steps: this.points().length,
    }),
  );
}
