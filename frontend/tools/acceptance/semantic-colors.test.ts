// F5: the semantic colours of src/styles.css are derived from the palette of logos/cores.css and must be read
// as text, as a border or as the background of a badge in both themes: WCAG 2.1 AA, 4.5:1 against the page
// and the surface (and the badge text, the page colour, against the badge colour).
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';

const STYLES = readFileSync(resolve(import.meta.dirname, '../../src/styles.css'), 'utf8');
const CORES = readFileSync(resolve(import.meta.dirname, '../../../logos/cores.css'), 'utf8');

const block = (css: string, selector: string): Record<string, string> => {
  const start = css.replaceAll("'", '"').indexOf(`${selector} {`);
  if (start < 0) throw new Error(`no ${selector} block`);
  const body = css.slice(css.indexOf('{', start) + 1, css.indexOf('}', start));
  return Object.fromEntries(
    [...body.matchAll(/(--[\w-]+):\s*(#[0-9a-fA-F]{3,6})/g)].map((m) => [m[1], m[2]]),
  ) as Record<string, string>;
};

const channel = (hex: string, at: number): number => {
  const full = hex.length === 4 ? hex.replace(/[^#]/g, (c) => c + c).slice(1) : hex.slice(1);
  const value = parseInt(full.slice(at * 2, at * 2 + 2), 16) / 255;
  return value <= 0.03928 ? value / 12.92 : ((value + 0.055) / 1.055) ** 2.4;
};
const luminance = (hex: string): number =>
  0.2126 * channel(hex, 0) + 0.7152 * channel(hex, 1) + 0.0722 * channel(hex, 2);
export const contrast = (a: string, b: string): number => {
  const [hi, lo] = [luminance(a), luminance(b)].sort((x, y) => y - x) as [number, number];
  return (hi + 0.05) / (lo + 0.05);
};

const themes = {
  dark: { brand: block(CORES, ':root'), semantic: block(STYLES, ':root') },
  light: {
    brand: block(CORES, '[data-theme="light"]'),
    semantic: block(STYLES, '[data-theme="light"]'),
  },
};

describe('F5 semantic colours (docs: styles.css, "Semantic colours")', () => {
  it('computes the contrast the way WCAG does', () => {
    expect(contrast('#000000', '#ffffff')).toBeCloseTo(21, 0);
    expect(contrast('#777777', '#777777')).toBe(1);
  });

  for (const [theme, { brand, semantic }] of Object.entries(themes)) {
    for (const name of ['--semantic-danger', '--semantic-warning', '--semantic-info']) {
      it(`${name} reaches 4.5:1 on the page, the surface and as the ground of the page text in the ${theme} theme`, () => {
        const colour = semantic[name] as string;
        expect(colour, `${name} is defined`).toBeDefined();
        expect(contrast(colour, brand['--brand-bg'] as string)).toBeGreaterThanOrEqual(4.5);
        expect(contrast(colour, brand['--brand-surface'] as string)).toBeGreaterThanOrEqual(4.5);
        // a badge that is filled with the colour writes the page colour on it
        expect(contrast(brand['--brand-bg'] as string, colour)).toBeGreaterThanOrEqual(4.5);
      });
    }
    it(`the three are different from each other and from the accent in the ${theme} theme`, () => {
      const all = [
        semantic['--semantic-danger'],
        semantic['--semantic-warning'],
        semantic['--semantic-info'],
        brand['--brand-accent'],
      ];
      expect(new Set(all).size).toBe(4);
    });
  }
});
