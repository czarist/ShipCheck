import { describe, expect, it } from 'vitest';
import type { LayoutStressItem } from '../api/models';
import { ISSUE_RULES, figureView, issueRules } from './figure';

const item = (over: Partial<LayoutStressItem>): LayoutStressItem => ({
  id: 'a',
  kind: 'button',
  interactive: true,
  x: 0,
  y: 0,
  w: 10,
  h: 10,
  issueBits: 1,
  ...over,
});

describe('issueRules', () => {
  it('names the rules of the bits that are set, in the order of the table', () => {
    expect(issueRules(10)).toEqual(['outside_viewport', 'clipped']);
    expect(issueRules(255)).toHaveLength(ISSUE_RULES.length);
    expect(issueRules(0)).toEqual([]);
    expect(issueRules(128 + 1)).toEqual(['offscreen', 'text_overflow']);
  });
});

describe('figureView', () => {
  it('draws the viewport alone when every box is inside it', () => {
    const view = figureView(1280, 720, [item({ x: 10, y: 20, w: 100, h: 40 })]);
    expect(view.viewBox).toBe('0 0 1280 720');
    expect(view.boxes).toHaveLength(1);
    expect(view.boxes[0]).toMatchObject({ n: 1, x: 10, y: 20, w: 100, h: 40, interactive: true });
  });

  it('reaches out of the viewport just far enough to show a box that is partly outside', () => {
    const view = figureView(1000, 500, [item({ x: 950, y: -30, w: 200, h: 60 })]);
    expect(view.viewBox).toBe('0 -30 1150 530');
  });

  it('never reaches out further than a quarter of each side, however far the box is', () => {
    const view = figureView(1000, 500, [item({ x: -900000, y: 900000, w: 10, h: 10 })]);
    expect(view.viewBox).toBe('-250 0 1250 625');
  });

  it('numbers the boxes from 1 in the order of the document and keeps the label in view', () => {
    const view = figureView(1000, 500, [
      item({ x: -100, y: 20 }),
      item({ x: 300, y: 300, interactive: false }),
    ]);
    expect(view.boxes.map((box) => box.n)).toEqual([1, 2]);
    expect(view.boxes[0]?.labelX).toBeGreaterThan(-100);
    expect(view.boxes[1]?.interactive).toBe(false);
    expect(view.fontSize).toBeGreaterThan(0);
  });
});
