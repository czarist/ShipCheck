import type { LayoutStressItem } from '../api/models';

/** The sum of 1 `offscreen` ... 128 `textOverflow` of `issueBits` (docs/layout-stress.md 5.2), in bit order. */
export const ISSUE_RULES = [
  { bit: 1, rule: 'offscreen', key: 'offscreen' },
  { bit: 2, rule: 'outside_viewport', key: 'outsideViewport' },
  { bit: 4, rule: 'outside_safe_area', key: 'outsideSafeArea' },
  { bit: 8, rule: 'clipped', key: 'clipped' },
  { bit: 16, rule: 'overlap', key: 'overlap' },
  { bit: 32, rule: 'covered', key: 'covered' },
  { bit: 64, rule: 'too_small', key: 'tooSmall' },
  { bit: 128, rule: 'text_overflow', key: 'textOverflow' },
] as const;

export type IssueRule = (typeof ISSUE_RULES)[number]['rule'];

/** The rules named by the bits of `issueBits`, in the order of the table; bits that are not set are not listed. */
export function issueRules(issueBits: number): IssueRule[] {
  return ISSUE_RULES.filter(({ bit }) => (issueBits & bit) !== 0).map(({ rule }) => rule);
}

/** How far outside the viewport the picture reaches, as a part of each side, so a box that is off screen is seen. */
const MARGIN = 0.25;

export interface FigureBox {
  /** 1-based number, the same as the row of the table. */
  readonly n: number;
  readonly x: number;
  readonly y: number;
  readonly w: number;
  readonly h: number;
  readonly interactive: boolean;
  readonly labelX: number;
  readonly labelY: number;
}

export interface FigureView {
  readonly viewBox: string;
  readonly fontSize: number;
  readonly boxes: readonly FigureBox[];
}

/**
 * What the figure of a layout draws, from the numbers of the result document only: the viewport is the rectangle
 * `[0, width) x [0, height)`, and the picture reaches out of it just far enough (at most a quarter of each side)
 * to show the failing boxes that are partly or wholly outside. Nothing is judged here.
 */
export function figureView(
  width: number,
  height: number,
  items: readonly LayoutStressItem[],
): FigureView {
  const padX = width * MARGIN;
  const padY = height * MARGIN;
  const minX = Math.max(-padX, Math.min(0, ...items.map((item) => item.x)));
  const minY = Math.max(-padY, Math.min(0, ...items.map((item) => item.y)));
  const maxX = Math.min(width + padX, Math.max(width, ...items.map((item) => item.x + item.w)));
  const maxY = Math.min(height + padY, Math.max(height, ...items.map((item) => item.y + item.h)));
  const fontSize = Math.max(maxX - minX, maxY - minY) / 22;
  return {
    viewBox: `${minX} ${minY} ${maxX - minX} ${maxY - minY}`,
    fontSize,
    boxes: items.map((item, index) => ({
      n: index + 1,
      x: item.x,
      y: item.y,
      w: item.w,
      h: item.h,
      interactive: item.interactive,
      labelX: Math.max(item.x, minX) + fontSize * 0.25,
      labelY: Math.max(item.y, minY) + fontSize,
    })),
  };
}
