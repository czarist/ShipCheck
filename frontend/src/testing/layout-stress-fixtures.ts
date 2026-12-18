import type {
  LayoutStressEntry,
  LayoutStressItem,
  LayoutStressLayout,
  LayoutStressSummary,
} from '../app/api/models';
import { API_EXAMPLES } from './generated/api-examples';

const NO_RULES = {
  offscreen: 0,
  outsideViewport: 0,
  outsideSafeArea: 0,
  clipped: 0,
  overlap: 0,
  covered: 0,
  tooSmall: 0,
  textOverflow: 0,
} as const;

/** The broken sample of `docs/layout-stress.md` 8.4, as the contract example writes it (the rules' statistics). */
export function brokenExports(): LayoutStressSummary {
  return structuredClone(
    API_EXAMPLES.getModuleResult['200'].recordedLayoutExports.document,
  ) as unknown as LayoutStressSummary;
}

/** What the first task writes (docs/layout-stress.md 5.2): the structure, every statistic and `thresholds` `null`. */
export function structureOnly(): LayoutStressSummary {
  const document = brokenExports();
  return {
    ...document,
    thresholds: null,
    exports: document.exports.map((entry) => ({
      ...entry,
      failingElements: null,
      byRule: null,
      layouts: null,
      layoutsOmitted: null,
    })),
  };
}

/** A failing element with the bits of the rules it broke. */
export function failing(
  id: string,
  issueBits: number,
  over: Partial<LayoutStressItem> = {},
): LayoutStressItem {
  return { id, kind: 'button', interactive: true, x: 10, y: 10, w: 100, h: 50, issueBits, ...over };
}

/** A valid export that has nothing wrong: every statistic is a number, no element fails. */
export function completeExports(): LayoutStressSummary {
  const layout: LayoutStressLayout = {
    screenId: 'hud',
    width: 1920,
    height: 1080,
    safeArea: { x: 96, y: 54, w: 1728, h: 972 },
    judged: 5,
    failing: 0,
    items: [],
    itemsOmitted: 0,
  };
  return {
    exportsTotal: 1,
    exportsAnalyzed: 1,
    thresholds: { level: 'AAA', minTargetPx: 44, overlapMinPercent: 10 },
    exports: [
      {
        path: 'hud.layout-stress.json',
        state: 'ok',
        export: { name: 'HUD', engine: 'Godot', build: '1.0.2' },
        layoutsTotal: 1,
        elementsTotal: 6,
        judgedElements: 5,
        interactiveElements: 3,
        decorElements: 1,
        failingElements: 0,
        byRule: { ...NO_RULES },
        layouts: [layout],
        layoutsOmitted: 0,
      },
    ],
  };
}

const emptyEntry = (path: string): LayoutStressEntry => ({
  path,
  state: 'empty',
  export: { name: null, engine: null, build: null },
  layoutsTotal: 2,
  elementsTotal: 3,
  judgedElements: 0,
  interactiveElements: 0,
  decorElements: 3,
  failingElements: 0,
  byRule: { ...NO_RULES },
  layouts: [],
  layoutsOmitted: 0,
});

const invalidEntry = (path: string): LayoutStressEntry => ({
  path,
  state: 'invalid',
  export: null,
  layoutsTotal: 0,
  elementsTotal: 0,
  judgedElements: 0,
  interactiveElements: 0,
  decorElements: 0,
  failingElements: 0,
  byRule: { ...NO_RULES },
  layouts: [],
  layoutsOmitted: 0,
});

/** Every state, hostile text, layouts and elements that the lists leave out, and exports left out of the run. */
export function mixedExports(): LayoutStressSummary {
  const broken = brokenExports().exports[0] as LayoutStressEntry;
  const hostile: LayoutStressEntry = {
    ...broken,
    path: 'a‮b/hostile.layout-stress.json',
    export: { name: '‮evil⁩ name', engine: '<b>x</b>', build: 'x'.repeat(120) },
    layoutsOmitted: 3,
    layouts: (broken.layouts ?? []).map((layout) => ({
      ...layout,
      screenId: 's⁦',
      items: layout.items.map((one) => ({ ...one, id: 'e‮1' })),
    })),
  };
  return {
    exportsTotal: 6,
    exportsAnalyzed: 4,
    thresholds: { level: 'AA', minTargetPx: 24, overlapMinPercent: 10 },
    exports: [
      hostile,
      emptyEntry('empty.layout-stress.json'),
      invalidEntry('invalid.layout-stress.json'),
      structureOnly().exports[0] as LayoutStressEntry,
    ],
  };
}
