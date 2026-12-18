import type { UiContrastEntry, UiContrastItem, UiContrastSummary } from '../app/api/models';
import { API_EXAMPLES } from './generated/api-examples';

/** The broken sample of `docs/ui-contrast.md` 8.4, as the contract example writes it (the rules' statistics). */
export function brokenExports(): UiContrastSummary {
  return structuredClone(
    API_EXAMPLES.getModuleResult['200'].recordedUiExports.document,
  ) as unknown as UiContrastSummary;
}

/** What the first task writes (docs/ui-contrast.md 5.2): the structure, every statistic and `thresholds` `null`. */
export function structureOnly(): UiContrastSummary {
  const document = brokenExports();
  return {
    ...document,
    thresholds: null,
    exports: document.exports.map((entry) => ({
      ...entry,
      failingText: null,
      failingComponent: null,
      collapsing: null,
      worstRatioHundredths: null,
      screenList: null,
      screensOmitted: null,
      items: null,
      itemsOmitted: null,
    })),
  };
}

const pair = (fg: string, bg: string, ratioHundredths: number, collapses = false) => ({
  fg,
  bg,
  ratioHundredths,
  collapses,
});

/** One element that passes everywhere. */
export function passingItem(id = 'title'): UiContrastItem {
  return {
    screenId: 'main_menu',
    id,
    kind: 'text',
    sizeClass: 'large',
    fg: '#ffffff',
    bg: '#000000',
    ratioHundredths: 2100,
    requiredHundredths: 300,
    passes: true,
    simulated: {
      protanopia: pair('#ffffff', '#000000', 2100),
      deuteranopia: pair('#ffffff', '#000000', 2100),
      tritanopia: pair('#ffffff', '#000000', 2100),
    },
  };
}

/** A valid export that has nothing wrong: every statistic is a number, no screen and no element fails. */
export function completeExports(): UiContrastSummary {
  return {
    exportsTotal: 1,
    exportsAnalyzed: 1,
    thresholds: {
      level: 'AAA',
      textHundredths: 700,
      largeTextHundredths: 450,
      componentHundredths: 300,
    },
    exports: [
      {
        path: 'menu.ui-contrast.json',
        state: 'ok',
        export: { name: 'Menu', engine: 'Godot', build: '1.0.2' },
        screens: 1,
        textElements: 1,
        componentElements: 0,
        exemptElements: 0,
        failingText: 0,
        failingComponent: 0,
        collapsing: { protanopia: 0, deuteranopia: 0, tritanopia: 0 },
        worstRatioHundredths: 2100,
        screenList: [{ id: 'main_menu', judged: 1, failing: 0, collapsing: 0 }],
        screensOmitted: 0,
        items: [passingItem()],
        itemsOmitted: 0,
      },
    ],
  };
}

const emptyEntry = (path: string): UiContrastEntry => ({
  path,
  state: 'empty',
  export: { name: null, engine: null, build: null },
  screens: 2,
  textElements: 0,
  componentElements: 0,
  exemptElements: 3,
  failingText: 0,
  failingComponent: 0,
  collapsing: { protanopia: 0, deuteranopia: 0, tritanopia: 0 },
  worstRatioHundredths: null,
  screenList: [],
  screensOmitted: 0,
  items: [],
  itemsOmitted: 0,
});

const invalidEntry = (path: string): UiContrastEntry => ({
  path,
  state: 'invalid',
  export: null,
  screens: 0,
  textElements: 0,
  componentElements: 0,
  exemptElements: 0,
  failingText: 0,
  failingComponent: 0,
  collapsing: { protanopia: 0, deuteranopia: 0, tritanopia: 0 },
  worstRatioHundredths: null,
  screenList: [],
  screensOmitted: 0,
  items: [],
  itemsOmitted: 0,
});

/** Every state, hostile text, screens and elements that the lists leave out, and exports left out of the run. */
export function mixedExports(): UiContrastSummary {
  const broken = brokenExports().exports[0] as UiContrastEntry;
  const hostile: UiContrastEntry = {
    ...broken,
    path: 'a\u202Eb/hostile.ui-contrast.json',
    export: { name: '\u202Eevil\u2069 name', engine: '<b>x</b>', build: 'x'.repeat(120) },
    screensOmitted: 2,
    itemsOmitted: 8,
    items: (broken.items ?? []).map((item) => ({ ...item, id: 'e\u202E1', screenId: 's\u2066' })),
  };
  return {
    exportsTotal: 6,
    exportsAnalyzed: 4,
    thresholds: {
      level: 'AA',
      textHundredths: 450,
      largeTextHundredths: 300,
      componentHundredths: 300,
    },
    exports: [
      hostile,
      emptyEntry('empty.ui-contrast.json'),
      invalidEntry('invalid.ui-contrast.json'),
      structureOnly().exports[0] as UiContrastEntry,
    ],
  };
}
