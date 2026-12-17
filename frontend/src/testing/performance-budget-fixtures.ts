import type {
  PerformanceBudgetEntry,
  PerformanceBudgetScene,
  PerformanceBudgetSummary,
} from '../app/api/models';
import { API_EXAMPLES } from './generated/api-examples';

/** What B14 writes (docs/performance-budget.md 5.2): the structure of the document, every statistic `null`. */
export function structureOnly(): PerformanceBudgetSummary {
  const document = structuredClone(
    API_EXAMPLES.getModuleResult['200'].recordedPlaytest.document,
  ) as unknown as PerformanceBudgetSummary;
  return {
    ...document,
    thresholds: null,
    captures: document.captures.map((entry) => ({
      ...entry,
      scenes: entry.scenes.map((scene) => ({
        id: scene.id,
        visits: scene.visits,
        frames: scene.frames,
        durationMs: scene.durationMs,
        budget: null,
        frameTimeUs: null,
        lowFps: null,
        spikes: null,
        drawCalls: null,
        memory: null,
        gaps: null,
        strip: null,
      })),
    })),
  };
}

const slots = (from: number, to: number, value: number, base: number): (number | null)[] =>
  Array.from({ length: 16 }, (_, slot) => (slot >= from && slot <= to ? value : base));

/** The boss scene of `perf-broken` (docs/performance-budget.md 8.4 and 5.2). */
export function bossScene(): PerformanceBudgetScene {
  return {
    id: 'boss_arena',
    visits: 1,
    frames: 1000,
    durationMs: 23000,
    budget: {
      minFps: 45,
      sustainMs: 2000,
      spikeMs: 100,
      maxSpikes: 0,
      maxDrawCalls: 3000,
      maxMemoryBytes: 2147483648,
      maxGrowthBytesPerMinute: null,
    },
    frameTimeUs: { p50: 20000, p95: 40000, p99: 40000, max: 40000 },
    lowFps: {
      runs: 1,
      longestMs: 6320,
      lowestFps: 25,
      firstFrameIndex: 2652,
      startMs: 53340,
      spans: [[53340, 6320]],
    },
    spikes: { frames: 0, worstMs: null },
    drawCalls: { p50: 1800, p95: 3400, peak: 3400 },
    memory: { peakBytes: 943718400, startBytes: null, endBytes: null, growthBytesPerMinute: null },
    gaps: { count: 1, longestMs: 1000 },
    strip: { avgUs: slots(6, 8, 36000, 20000), maxUs: slots(6, 8, 40000, 20000) },
  };
}

/** The forest scene of `perf-broken`: two spikes and a memory that grows. */
export function forestScene(): PerformanceBudgetScene {
  return {
    id: 'forest',
    visits: 1,
    frames: 2000,
    durationMs: 40260,
    budget: {
      minFps: 30,
      sustainMs: 1000,
      spikeMs: 100,
      maxSpikes: 0,
      maxDrawCalls: null,
      maxMemoryBytes: null,
      maxGrowthBytesPerMinute: 62914560,
    },
    frameTimeUs: { p50: 20000, p95: 20000, p99: 20000, max: 150000 },
    lowFps: null,
    spikes: { frames: 2, worstMs: 150 },
    drawCalls: { p50: 1200, p95: 1400, peak: 1500 },
    memory: {
      peakBytes: 732954624,
      startBytes: 633339904,
      endBytes: 727711744,
      growthBytesPerMinute: 157286400,
    },
    gaps: null,
    strip: { avgUs: slots(0, 15, 20100, 20000), maxUs: slots(0, 0, 150000, 20000) },
  };
}

/** The menu scene of `perf-broken`: clean, with no memory metric. */
export function menuScene(): PerformanceBudgetScene {
  return {
    id: 'menu',
    visits: 2,
    frames: 250,
    durationMs: 5000,
    budget: {
      minFps: 30,
      sustainMs: 1000,
      spikeMs: 100,
      maxSpikes: 0,
      maxDrawCalls: null,
      maxMemoryBytes: null,
      maxGrowthBytesPerMinute: null,
    },
    frameTimeUs: { p50: 20000, p95: 20000, p99: 20000, max: 20000 },
    lowFps: null,
    spikes: { frames: 0, worstMs: null },
    drawCalls: null,
    memory: null,
    gaps: null,
    strip: { avgUs: slots(0, 15, 20000, 20000), maxUs: slots(0, 15, 20000, 20000) },
  };
}

const entryOk = (scenes: PerformanceBudgetScene[]): PerformanceBudgetEntry => ({
  path: 'playtest.perf-capture.json',
  state: 'ok',
  capture: { name: 'Racer playtest', engine: 'godot 4.4', hardware: 'Steam Deck' },
  metrics: ['drawCalls', 'memoryBytes'],
  frames: 3250,
  markers: 3,
  unscopedFrames: 0,
  durationMs: 69260,
  scenes,
  scenesOmitted: 0,
});

/** The result of `perf-broken` (docs/performance-budget.md 8.4): three scenes, the two with findings first. */
export function brokenPlaytest(): PerformanceBudgetSummary {
  return {
    capturesTotal: 1,
    capturesAnalyzed: 1,
    thresholds: { minFps: 30, sustainMs: 1000, spikeMs: 100, maxSpikes: 0 },
    captures: [entryOk([forestScene(), bossScene(), menuScene()])],
  };
}

/** The result of `perf-complete` (8.3): every scene inside its budget. */
export function completePlaytest(): PerformanceBudgetSummary {
  const clean = (scene: PerformanceBudgetScene): PerformanceBudgetScene => ({
    ...scene,
    frameTimeUs: { p50: 20000, p95: 20000, p99: 20000, max: 20000 },
    lowFps: null,
    spikes: { frames: 0, worstMs: null },
    drawCalls: scene.drawCalls === null ? null : { p50: 1800, p95: 1800, peak: 1800 },
    memory:
      scene.memory === null
        ? null
        : { peakBytes: 700000000, startBytes: null, endBytes: null, growthBytesPerMinute: null },
    gaps: null,
    strip: { avgUs: slots(0, 15, 20000, 20000), maxUs: slots(0, 15, 20000, 20000) },
  });
  return {
    ...brokenPlaytest(),
    captures: [
      {
        ...entryOk([clean(forestScene()), clean(bossScene()), clean(menuScene())]),
        durationMs: 65000,
        frames: 3250,
      },
    ],
  };
}

/**
 * Every state at once: a capture with text that is hostile on purpose, an empty one, an invalid one, a scene with
 * empty slices and more stretches than spans, and more captures found than judged.
 */
export function mixedPlaytest(): PerformanceBudgetSummary {
  const base = bossScene();
  const sparse: PerformanceBudgetScene = {
    ...base,
    id: 'long_session',
    lowFps: {
      runs: 7,
      longestMs: 9000,
      lowestFps: 12,
      firstFrameIndex: 10,
      startMs: 1000,
      spans: [
        [1000, 9000],
        [20000, 3000],
        [40000, 100],
        [60000, 2500],
      ],
    },
    strip: {
      avgUs: [
        20000,
        20000,
        null,
        null,
        20000,
        20000,
        20000,
        20000,
        20000,
        20000,
        20000,
        20000,
        20000,
        20000,
        20000,
        20000,
      ],
      maxUs: [
        20000,
        30000,
        null,
        null,
        20000,
        20000,
        20000,
        20000,
        20000,
        20000,
        20000,
        20000,
        20000,
        20000,
        20000,
        20000,
      ],
    },
  };
  return {
    capturesTotal: 8,
    capturesAnalyzed: 3,
    thresholds: { minFps: 30, sustainMs: 1000, spikeMs: 100, maxSpikes: 0 },
    captures: [
      {
        ...entryOk([sparse, forestScene(), menuScene()]),
        path: 'takes/\u{202E}gnp.perf-capture.json',
        capture: {
          name: '<b>Boss fight</b>',
          engine: '<img src=x onerror=alert(1)>',
          hardware: null,
        },
        scenesOmitted: 2,
        unscopedFrames: 14,
      },
      {
        path: 'takes/silence.perf-capture.json',
        state: 'empty',
        capture: { name: null, engine: null, hardware: null },
        metrics: [],
        frames: 0,
        markers: 0,
        unscopedFrames: 0,
        durationMs: 0,
        scenes: [],
        scenesOmitted: 0,
      },
      {
        path: 'takes/broken.perf-capture.json',
        state: 'invalid',
        capture: null,
        metrics: [],
        frames: 0,
        markers: 0,
        unscopedFrames: 0,
        durationMs: 0,
        scenes: [],
        scenesOmitted: 0,
      },
    ],
  };
}
