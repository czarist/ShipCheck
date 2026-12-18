// Helpers of the end-to-end run (task X8): the environment, the locale files of the frontend build (the texts the page must show come
// from the same files the page reads, never copied here), the plan written next to the sample generator (infra/scripts/samples.py,
// `samples.json` of the samples volume), the screenshots and the pauses of the recording.
import * as fs from 'node:fs';
import * as path from 'node:path';
import type { Page } from '@playwright/test';

export interface Finding {
  code: string;
  severity: string;
  path: string | null;
  /** Only the Performance Budget runs carry the params (the numbers the page shows for a scene). */
  params?: Record<string, number | string>;
}
export interface BiResult {
  state: string;
  expected: number;
  unexpected: number;
  broken: number;
  hashedBytes: number;
  statuses: Record<string, number>;
  groups: Record<string, Record<string, number>>;
}
export interface IsRecording {
  path: string;
  state: string;
  name: string | null;
  profile: string | null;
  events: number;
  applied: number;
  curves: number;
}
export interface IsResult {
  found: number;
  analyzed: number;
  recordings: IsRecording[];
}
export interface PbCapture {
  path: string;
  state: string;
  name: string | null;
  frames: number;
  markers: number;
  durationMs: number;
  /** The scene ids in the order the page lists them (the scenes with findings first). */
  scenes: string[];
  /** The capture is a whole session of 8.2: the frame-time timeline of every scene is pinned (the tiny captures of 8.1 are not). */
  charts: boolean;
}
export interface PbResult {
  capturesTotal: number;
  capturesAnalyzed: number;
  captures: PbCapture[];
}
export interface AcCue {
  id: string;
  directional: boolean;
  /** The window in force, in ms. */
  windowMs: number;
  alternatives: number;
  occurrences: number;
  covered: number;
  directionLost: number;
  missed: number;
  /** The first uncovered times in ms, in time order (at most eight). */
  uncoveredMs: number[];
}
export interface AcLog {
  path: string;
  state: string;
  name: string | null;
  declaredCues: number;
  declaredVisuals: number;
  audioEvents: number;
  visualEvents: number;
  flavorOccurrences: number;
  durationMs: number;
  /** The essential cues in the order the page lists them. */
  cues: AcCue[];
  /** The log has a timeline chart (state ok). */
  timeline: boolean;
  /** The distinct uncovered times of the cards: the ticks under the timeline. */
  marks: number;
  /** The slices of the timeline that hold an uncovered occurrence: the highlighted bands. */
  gapSlots: number;
}
export interface AcResult {
  logsTotal: number;
  logsAnalyzed: number;
  logs: AcLog[];
}
export interface UcPair {
  fg: string;
  bg: string;
  ratioHundredths: number;
  collapses: boolean;
}
export interface UcItem {
  screenId: string;
  id: string;
  kind: 'text' | 'component';
  sizeClass: 'normal' | 'large' | null;
  fg: string;
  bg: string;
  ratioHundredths: number;
  requiredHundredths: number;
  passes: boolean;
  /** The pair under each colour-vision mode (the module's own simulation). */
  simulated: Record<'protanopia' | 'deuteranopia' | 'tritanopia', UcPair>;
}
export interface UcExport {
  path: string;
  state: string;
  /** `null` for an invalid export. */
  export: { name: string | null; engine: string | null; build: string | null } | null;
  screens: number;
  textElements: number;
  componentElements: number;
  exemptElements: number;
  failingText: number;
  failingComponent: number;
  collapsing: Record<'protanopia' | 'deuteranopia' | 'tritanopia', number>;
  worstRatioHundredths: number | null;
  screenList: { id: string; judged: number; failing: number; collapsing: number }[];
  screensOmitted: number;
  items: UcItem[];
  itemsOmitted: number;
}
/** The `document` of the module result (docs/ui-contrast.md 5.2): what the page draws from. */
export interface UcResult {
  exportsTotal: number;
  exportsAnalyzed: number;
  thresholds: { level: string; textHundredths: number; largeTextHundredths: number; componentHundredths: number };
  exports: UcExport[];
}
export interface LsBox {
  id: string;
  kind: 'button' | 'text' | 'image' | 'container' | 'decor';
  interactive: boolean;
  x: number;
  y: number;
  w: number;
  h: number;
  /** The sum of 1 offscreen, 2 outsideViewport, 4 outsideSafeArea, 8 clipped, 16 overlap, 32 covered, 64 tooSmall, 128 textOverflow. */
  issueBits: number;
}
export interface LsLayout {
  screenId: string;
  width: number;
  height: number;
  safeArea: { x: number; y: number; w: number; h: number } | null;
  judged: number;
  failing: number;
  items: LsBox[];
  itemsOmitted: number;
}
export interface LsExport {
  path: string;
  state: string;
  /** `null` for an invalid export. */
  export: { name: string | null; engine: string | null; build: string | null } | null;
  layoutsTotal: number;
  elementsTotal: number;
  judgedElements: number;
  interactiveElements: number;
  decorElements: number;
  failingElements: number;
  byRule: Record<'offscreen' | 'outsideViewport' | 'outsideSafeArea' | 'clipped' | 'overlap' | 'covered' | 'tooSmall' | 'textOverflow', number>;
  layouts: LsLayout[];
  layoutsOmitted: number;
}
/** The `document` of the module result (docs/layout-stress.md 5.2): what the page draws from. */
export interface LsResult {
  exportsTotal: number;
  exportsAnalyzed: number;
  thresholds: { level: string; minTargetPx: number; overlapMinPercent: number };
  exports: LsExport[];
}
export interface SsResource {
  id: string;
  kind: string;
  unit: 'bytes' | 'count';
  samples: number;
  windowSamples: number;
  analyzedMs: number;
  binsFilled: number;
  gaps: number;
  longestGapMs: number;
  maxGrowthPerMinute: number;
  /** `not_judged` when the window had too little evidence; the statistics below are then `null`. */
  trend: 'growing' | 'step' | 'recovered' | 'plateau' | 'stable' | 'not_judged';
  startLevel: number | null;
  endLevel: number | null;
  peakLevel: number | null;
  ratePerMinute: number | null;
  tailRatePerMinute: number | null;
  stepSize: number | null;
  stepMs: number | null;
  /** The 32 slots of the analysed window, `null` for a slot without samples; `null` when not judged. */
  series: (number | null)[] | null;
}
export interface SsLog {
  path: string;
  state: 'ok' | 'empty' | 'invalid';
  /** `null` for an invalid log. */
  session: { name: string | null; engine: string | null; build: string | null } | null;
  declaredResources: number;
  samples: number;
  durationMs: number;
  warmupMs: number;
  resources: SsResource[];
  resourcesOmitted: number;
}
/** The `document` of the module result (docs/session-stability.md 5.2): what the page draws from. */
export interface SsResult {
  logsTotal: number;
  logsAnalyzed: number;
  thresholds: { maxGrowthBytesPerMinute: number; maxGrowthItemsPerMinute: number };
  logs: SsLog[];
}
export interface PlannedRun {
  sample: string;
  kind: 'folder' | 'zip';
  modules: string[];
  findings: Finding[];
  bi: BiResult | null;
  is: IsResult | null;
  /** Absent in the runs of the other two modules. */
  pb?: PbResult | null;
  /** Absent in the runs of the older modules. */
  ac?: AcResult | null;
  /** Absent in the runs of the older modules. */
  uc?: UcResult | null;
  /** Absent in the runs of the older modules. */
  ls?: LsResult | null;
  /** Absent in the runs of the older modules. */
  ss?: SsResult | null;
  moduleStatus: Record<string, string>;
}
export interface SampleIndex {
  samples: { name: string; folder: string | null; zip: string | null; module: string }[];
  e2e: PlannedRun[];
}

export const MODULES = ['audio_cues', 'build_integrity', 'input_sequence', 'layout_stress', 'performance_budget', 'session_stability', 'ui_contrast'] as const;
export const SEVERITIES = ['critical', 'high', 'medium', 'low', 'info'] as const;

function required(name: string): string {
  const value = process.env[name];
  if (value === undefined || value === '') throw new Error(`${name} is not set`);
  return value;
}

export const config = {
  backend: required('SHIPCHECK_DESKTOP_BACKEND_URL'),
  appDir: process.env.E2E_APP_DIR ?? '/work/app',
  reports: process.env.E2E_REPORTS_DIR ?? '/reports',
  samplesDir: process.env.E2E_SAMPLES_DIR ?? '/samples',
  backendSamples: process.env.E2E_BACKEND_SAMPLES ?? '/samples',
  localesDir: process.env.E2E_LOCALES_DIR ?? '/frontend-build/locales',
  // Milliseconds to wait after each step so a person can follow the recording; 0 for CI.
  slowMo: Number(process.env.E2E_SLOWMO ?? '0') || 0,
};

/** The token is only ever read here, to call the API from the test process; it is never printed or put in an error. */
export async function api(method: string, route: string, body?: unknown): Promise<{ status: number; json: any }> {
  const headers: Record<string, string> = { authorization: `Bearer ${required('SHIPCHECK_SESSION_TOKEN')}` };
  if (body !== undefined) headers['content-type'] = 'application/json';
  const response = await fetch(`${config.backend}/api/v1${route}`, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) });
  const text = await response.text();
  let json: any = null;
  try {
    json = text === '' ? null : JSON.parse(text);
  } catch {
    json = null;
  }
  return { status: response.status, json };
}

// ---- texts ------------------------------------------------------------------------------------------------------------

type Flat = Record<string, string>;
const locales = new Map<string, Flat>();

function flatten(tree: unknown, prefix: string, into: Flat): Flat {
  for (const [key, value] of Object.entries(tree as Record<string, unknown>)) {
    const name = prefix === '' ? key : `${prefix}.${key}`;
    if (typeof value === 'string') into[name] = value;
    else if (value !== null && typeof value === 'object') flatten(value, name, into);
  }
  return into;
}

/** The language tags the frontend build ships, in manifest order (`locales/index.json` of the build the page runs). */
export function localeTags(): string[] {
  const manifest = JSON.parse(fs.readFileSync(path.join(config.localesDir, 'index.json'), 'utf8')) as { locales: { tag: string }[] };
  const tags = manifest.locales.map((entry) => entry.tag);
  if (!tags.includes('en') || !tags.includes('pt-BR')) throw new Error('the locale manifest must list en and pt-BR');
  return tags;
}

/** A message of the frontend build in a language, as the locale file has it; only for messages without arguments. */
export function t(tag: string, key: string): string {
  let table = locales.get(tag);
  if (table === undefined) {
    table = flatten(JSON.parse(fs.readFileSync(path.join(config.localesDir, `${tag}.json`), 'utf8')), '', {});
    locales.set(tag, table);
  }
  const text = table[key];
  if (text === undefined) throw new Error(`the ${tag} locale has no message ${key}`);
  if (/[{}]/.test(text)) throw new Error(`the ${tag} message ${key} has arguments; read the number from the page instead`);
  return text;
}

/** The first whole number in a text ("7 of 7", "182 B"), or NaN. */
export function firstNumber(text: string | null): number {
  const match = /\d+/.exec(text ?? '');
  return match === null ? Number.NaN : Number(match[0]);
}

/** The first whole number of a text that groups thousands with commas ("3,250 frames"), or NaN. */
export function groupedNumber(text: string | null): number {
  const match = /\d[\d,]*/.exec(text ?? '');
  return match === null ? Number.NaN : Number(match[0].replace(/,/g, ''));
}

/** A whole number as the English page writes it ("3,400"). */
export function english(value: number | string): string {
  return Number(value).toLocaleString('en-US');
}

export function readIndex(): SampleIndex {
  return JSON.parse(fs.readFileSync(path.join(config.samplesDir, 'samples.json'), 'utf8')) as SampleIndex;
}

/** The path the backend sees for a planned run (the same volume is mounted at the same place there). */
export function samplePath(index: SampleIndex, run: PlannedRun): string {
  const sample = index.samples.find((entry) => entry.name === run.sample);
  const relative = sample === undefined ? null : run.kind === 'folder' ? sample.folder : sample.zip;
  if (relative === null || relative === undefined) throw new Error(`the sample ${run.sample} has no ${run.kind}`);
  return `${config.backendSamples}/${relative}`;
}

// ---- screenshots and the pace of the recording ------------------------------------------------------------------------

let shots = 0;
export const screenshots: string[] = [];

export function slug(...parts: string[]): string {
  return parts.join('-').toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-|-$/g, '');
}

export async function beat(page: Page, factor = 1): Promise<void> {
  if (config.slowMo > 0) await page.waitForTimeout(config.slowMo * factor);
}

/** One screenshot per screen and state, numbered in the order of the run, then a pause for whoever watches the video. */
export async function snap(page: Page, name: string): Promise<void> {
  shots += 1;
  const file = `${String(shots).padStart(2, '0')}-${name}.png`;
  // AOS reveals a block when it scrolls into view; a full-page shot would show the blocks not yet reached as empty space.
  await page.evaluate(async () => {
    for (let y = 0; y < document.documentElement.scrollHeight; y += 500) {
      window.scrollTo(0, y);
      await new Promise((done) => setTimeout(done, 60));
    }
    window.scrollTo(0, 0);
    await new Promise((done) => setTimeout(done, 700));
  });
  await page.screenshot({ path: path.join(config.reports, file), fullPage: true });
  screenshots.push(file);
  await beat(page);
}
