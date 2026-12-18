import { ChangeDetectionStrategy, Component, input } from '@angular/core';

/** The glyphs of the specimen: not words, so they are the same in every language. */
const SPECIMEN = 'Aa';

/**
 * One colour pair of the result, painted from the two `#rrggbb` strings the module wrote (never recomputed here).
 * A text element is drawn as a sample glyph in its foreground colour, a component as an outline in it. It is
 * decoration: the colours and the ratio are always written in text beside it, so colour is never the only signal.
 */
@Component({
  selector: 'app-colour-swatch',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <svg
      class="h-8 w-16 shrink-0 rounded border border-line"
      viewBox="0 0 64 32"
      width="64"
      height="32"
      aria-hidden="true"
      focusable="false"
      data-part="swatch"
      [attr.data-fg]="fg()"
      [attr.data-bg]="bg()"
    >
      <rect x="0" y="0" width="64" height="32" [attr.fill]="bg()" />
      @if (kind() === 'component') {
        <rect
          x="8"
          y="8"
          width="48"
          height="16"
          rx="3"
          fill="none"
          stroke-width="3"
          [attr.stroke]="fg()"
        />
      } @else {
        <text
          x="32"
          y="23"
          text-anchor="middle"
          font-size="20"
          font-weight="700"
          [attr.fill]="fg()"
        >
          {{ specimen }}
        </text>
      }
    </svg>
  `,
})
export class ColourSwatch {
  readonly fg = input.required<string>();
  readonly bg = input.required<string>();
  readonly kind = input<string>('text');
  protected readonly specimen = SPECIMEN;
}
