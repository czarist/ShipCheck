import type {
  SessionStabilityEntry,
  SessionStabilityResource,
  SessionStabilitySummary,
} from '../app/api/models';
import { API_EXAMPLES } from './generated/api-examples';

const MIB = 1048576;

/** What the first task writes (docs/session-stability.md 5.2): the counts of the file, the rules' members and `thresholds` `null`. */
export function structureOnly(): SessionStabilitySummary {
  const document = structuredClone(
    API_EXAMPLES.getModuleResult['200'].recordedSessionLogs.document,
  ) as unknown as SessionStabilitySummary;
  return {
    ...document,
    thresholds: null,
    logs: document.logs.map((entry) => ({
      ...entry,
      resources: entry.resources.map((resource) => ({
        ...resource,
        maxGrowthPerMinute: null,
        trend: null,
        startLevel: null,
        endLevel: null,
        peakLevel: null,
        ratePerMinute: null,
        tailRatePerMinute: null,
        stepSize: null,
        stepMs: null,
        series: null,
      })),
    })),
  };
}

/** 32 values from `from` to `to` in equal steps (rounded), with the slots in `holes` empty. */
export function line(from: number, to: number, holes: readonly number[] = []): (number | null)[] {
  return Array.from({ length: 32 }, (_, slot) =>
    holes.includes(slot) ? null : Math.round(from + ((to - from) * slot) / 31),
  );
}

/** A resource the rules judged (docs/session-stability.md 5.2), with what the caller overrides. */
export function judged(
  id: string,
  over: Partial<SessionStabilityResource> = {},
): SessionStabilityResource {
  return {
    id,
    kind: 'memory',
    unit: 'bytes',
    samples: 361,
    windowSamples: 331,
    analyzedMs: 3300000,
    binsFilled: 32,
    gaps: 0,
    longestGapMs: 10000,
    maxGrowthPerMinute: 5 * MIB,
    trend: 'stable',
    startLevel: 800 * MIB,
    endLevel: 801 * MIB,
    peakLevel: 802 * MIB,
    ratePerMinute: 20000,
    tailRatePerMinute: 18000,
    stepSize: null,
    stepMs: null,
    series: line(800 * MIB, 801 * MIB),
    ...over,
  };
}

/** A valid log with one entry per trend, in the order of the trends of docs/session-stability.md 4.6. */
export function soakLogs(): SessionStabilitySummary {
  const resources: SessionStabilityResource[] = [
    judged('process_memory', {
      trend: 'growing',
      startLevel: 800 * MIB,
      endLevel: 1486 * MIB,
      peakLevel: 1538 * MIB,
      ratePerMinute: 15733657,
      tailRatePerMinute: 15963775,
      series: line(800 * MIB, 1486 * MIB),
    }),
    judged('texture_cache', {
      kind: 'gpu_memory',
      trend: 'step',
      stepSize: 120 * MIB,
      stepMs: 1800000,
      series: line(300 * MIB, 420 * MIB).map((value, slot) => (slot < 14 ? 300 * MIB : value)),
    }),
    judged('open_handles', {
      kind: 'handles',
      unit: 'count',
      maxGrowthPerMinute: 10,
      trend: 'recovered',
      startLevel: 200,
      endLevel: 205,
      peakLevel: 410,
      ratePerMinute: -3,
      tailRatePerMinute: -14,
      series: line(200, 410).map((value, slot) => (slot > 15 ? 205 : value)),
    }),
    judged('worker_threads', {
      kind: 'threads',
      unit: 'count',
      maxGrowthPerMinute: 10,
      trend: 'plateau',
      startLevel: 8,
      endLevel: 16,
      peakLevel: 16,
      ratePerMinute: 2,
      tailRatePerMinute: 0,
      series: line(8, 16).map((value, slot) => (slot > 10 ? 16 : value)),
    }),
    judged('scene_objects', {
      kind: 'objects',
      unit: 'count',
      maxGrowthPerMinute: 10,
      trend: 'stable',
      startLevel: 5000,
      endLevel: 5004,
      peakLevel: 5010,
      ratePerMinute: 1,
      tailRatePerMinute: 0,
      gaps: 2,
      longestGapMs: 90000,
      series: line(5000, 5004, [3, 4, 20]),
    }),
    judged('audio_buffers', {
      kind: 'other',
      trend: 'not_judged',
      windowSamples: 12,
      binsFilled: 5,
      analyzedMs: 600000,
      maxGrowthPerMinute: null,
      startLevel: null,
      endLevel: null,
      peakLevel: null,
      ratePerMinute: null,
      tailRatePerMinute: null,
      series: null,
    }),
  ];
  const entry: SessionStabilityEntry = {
    path: 'soak.session-stability.json',
    state: 'ok',
    session: { name: 'Soak test, 60 minutes', engine: 'Godot 4.4', build: null },
    declaredResources: 8,
    samples: 2100,
    durationMs: 3600000,
    warmupMs: 300000,
    resources,
    resourcesOmitted: 2,
  };
  return {
    logsTotal: 5,
    logsAnalyzed: 3,
    thresholds: { maxGrowthBytesPerMinute: 5 * MIB, maxGrowthItemsPerMinute: 10 },
    logs: [
      entry,
      {
        path: 'empty.session-stability.json',
        state: 'empty',
        session: { name: null, engine: null, build: null },
        declaredResources: 1,
        samples: 0,
        durationMs: 0,
        warmupMs: 300000,
        resources: [],
        resourcesOmitted: 0,
      },
      {
        path: 'broken.session-stability.json',
        state: 'invalid',
        session: null,
        declaredResources: 0,
        samples: 0,
        durationMs: 0,
        warmupMs: 0,
        resources: [],
        resourcesOmitted: 0,
      },
    ],
  };
}

/** A log with hostile text from the file: markup, a bidi override and a very long label. */
export function hostileLogs(): SessionStabilitySummary {
  const document = soakLogs();
  const first = document.logs[0]!;
  return {
    ...document,
    logs: [
      {
        ...first,
        path: 'a‮b<img src=x onerror=alert(1)>.session-stability.json',
        session: { name: '<b>x</b>‮', engine: 'E'.repeat(120), build: 'b⁦' },
        resources: [judged('r_1', { trend: 'growing' })],
        resourcesOmitted: 0,
      },
    ],
    logsTotal: 1,
    logsAnalyzed: 1,
  };
}
