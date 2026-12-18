// The end-to-end run of task X8 (`make e2e`): the real Electron app (the production build of the frontend served as
// app://shipcheck, exactly as D2b's `external` run opens it) against the real backend of the integrated stack, through every
// screen. Everything the run page must show comes from the plan next to the sample generator (infra/scripts/samples.py, written to
// `samples.json` of the samples volume): the findings (code, severity, path), the Build Integrity panel, the Input Sequence panel and the
// Performance Budget panel (X14), the Audio Cues panel (X15), the UI Contrast panel (X16), the Layout Stress panel (X17) and the Session Stability
// panel (X18).
// The texts that are compared come from the locale files of the build the page runs; nothing is copied here.
import { _electron, expect, test, type ConsoleMessage, type ElectronApplication, type Locator, type Page } from '@playwright/test';
import * as fs from 'node:fs';
import * as os from 'node:os';
import * as path from 'node:path';
import {
  api, beat, config, english, firstNumber, groupedNumber, MODULES, readIndex, samplePath, screenshots, SEVERITIES, slug, snap, t, localeTags,
  type PlannedRun, type SampleIndex,
} from './support';

const RUN_TIMEOUT_MS = 150_000;
const STATUS_ORDER = ['ok', 'missing', 'optional_missing', 'size_mismatch', 'hash_mismatch', 'case_mismatch', 'skipped', 'unverified'];
const BIDI = /[⁦-⁩‎‏‪-‮]/g;
const clean = (text: string | null | undefined): string => (text ?? '').replace(BIDI, '').replace(/\s+/g, ' ').trim();

let app: ElectronApplication;
let page: Page;
let index: SampleIndex;
let projectId = '';
const projectName = `e2e-${new Date().toISOString().replace(/[^0-9]/g, '').slice(0, 14)}`;
const consoleErrors: string[] = [];
const ignoredConsole: string[] = [];
const requests: string[] = [];
const failedRequests: string[] = [];
const userData = fs.mkdtempSync(path.join(os.tmpdir(), 'shipcheck-e2e-'));

test.describe.configure({ mode: 'default' });

// The backend answers 404 ai_report.not_found to a page that asks for an AI report nobody requested, and 409 ai.not_available to the
// confirmation while AI is off (docs/api.md): Chromium logs both as console errors, and they are the behaviour under test.
function expectedRefusal(message: ConsoleMessage): boolean {
  const url = message.location().url;
  return /Failed to load resource/.test(message.text()) && /\/api\/v1\/runs\/[^/]+\/modules\/[a-z_]+\/ai-report$/.test(url);
}

test.beforeAll(async () => {
  index = readIndex();
  app = await _electron.launch({
    args: [config.appDir, '--no-sandbox', '--disable-gpu', '--disable-dev-shm-usage', `--user-data-dir=${userData}`],
    env: process.env as Record<string, string>,
    cwd: config.appDir,
    // Playwright's own recorder (its bundled ffmpeg), the size of the display; saved as e2e.webm after the app closes.
    ...(process.env.E2E_VIDEO === '0' ? {} : { recordVideo: { dir: path.join(userData, 'video'), size: { width: 1280, height: 800 } } }),
    timeout: 90_000,
  });
  page = await app.firstWindow({ timeout: 90_000 });
  // Where the recording looks: the whole screen (1280 x 800), at the origin.
  await app.evaluate(({ BrowserWindow }) => {
    const window = BrowserWindow.getAllWindows()[0];
    window.setBounds({ x: 0, y: 0, width: 1280, height: 800 });
    window.focus();
  });
  page.on('console', (message) => {
    if (message.type() !== 'error') return;
    const line = `${clean(message.text())} (${message.location().url})`;
    (expectedRefusal(message) ? ignoredConsole : consoleErrors).push(line);
  });
  page.on('pageerror', (error) => consoleErrors.push(`pageerror: ${error.message}`));
  page.on('request', (request) => requests.push(request.url()));
  page.on('requestfailed', (request) => {
    const reason = request.failure()?.errorText ?? 'unknown';
    if (!/ERR_ABORTED/.test(reason)) failedRequests.push(`${request.url()} ${reason}`);
  });
  await page.waitForLoadState('domcontentloaded');
});

test.afterAll(async () => {
  const video = page?.video();
  await app?.close().catch(() => undefined);
  if (video) await video.saveAs(path.join(config.reports, 'e2e.webm')).catch((error) => console.log(`e2e: the video was not saved: ${error}`));
  fs.rmSync(userData, { recursive: true, force: true });
});

// ---- helpers --------------------------------------------------------------------------------------------------------

async function chooseLanguage(tag: string): Promise<void> {
  await page.locator('#app-language').selectOption(tag);
}

/** The text of an element without the bidi marks the page puts around untrusted text, compared once the page has it. */
async function expectText(locator: Locator, text: string, what: string): Promise<void> {
  await expect.poll(async () => clean(await locator.textContent()), { message: what }).toBe(text);
}

async function openProject(): Promise<void> {
  await page.goto(`app://shipcheck/projects/${projectId}`);
  await expect(page.locator('#run-kind')).toBeVisible();
}

/** The numbers of the bar of severities of the run page, in the order critical, high, medium, low, info. */
async function severityCounts(): Promise<number[]> {
  const items = page.locator('section > header ul > li');
  await expect(items).toHaveCount(SEVERITIES.length);
  return (await items.allTextContents()).map(firstNumber);
}

async function findingRows(): Promise<{ severity: string; code: string; path: string | null }[]> {
  return page.$$eval('section[aria-labelledby="findings-title"] ul[aria-busy] > li', (items) =>
    items.map((item) => {
      const values = Array.from(item.querySelectorAll('dl dd'));
      return {
        severity: item.querySelector('app-severity-badge')?.textContent ?? '',
        code: values[0]?.textContent ?? '',
        path: values[2]?.querySelector('bdi')?.textContent ?? null,
      };
    }),
  );
}

function expectedKey(run: PlannedRun['findings'][number], lang: 'en'): string {
  return `${run.code}|${t(lang, `results.severity.${run.severity}`)}|${run.path ?? '<run>'}`;
}

async function expectNumber(locator: Locator, value: number, what: string): Promise<void> {
  await expect(locator, what).toBeVisible();
  expect(firstNumber(await locator.textContent()), what).toBe(value);
}

async function checkModules(run: PlannedRun): Promise<void> {
  const rows = page.locator('table[aria-labelledby="modules-title"] tbody tr');
  const want: Record<string, string> = { core: 'completed', ...run.moduleStatus };
  await expect(rows).toHaveCount(Object.keys(want).length);
  for (const [id, status] of Object.entries(want)) {
    const row = rows.filter({ has: page.locator('th', { hasText: t('en', `modules.name.${id}`) }) });
    await expect(row, `module row ${id}`).toHaveCount(1);
    await expect(row.locator('td').nth(1), `status of ${id}`).toHaveText(t('en', `modules.status.${status}`));
  }
}

async function checkFindings(run: PlannedRun): Promise<void> {
  const section = page.locator('section[aria-labelledby="findings-title"]');
  const want = run.findings.map((finding) => expectedKey(finding, 'en')).sort();
  if (want.length === 0) {
    await expect(section.locator('ul[aria-busy]')).toHaveCount(0);
    await expect(section.locator('h3')).toHaveText(t('en', 'results.findings.empty_title'));
  } else {
    await expect(section.locator('ul[aria-busy] > li')).toHaveCount(Math.min(want.length, FINDINGS_PAGE));
  }
  const rows = (await findingRows()).map((row) => `${clean(row.code)}|${clean(row.severity)}|${row.path === null ? '<run>' : clean(row.path)}`).sort();
  if (want.length <= FINDINGS_PAGE) {
    expect(rows, 'the findings shown (code | severity | path)').toEqual(want);
  } else {
    // More findings than one page: the first page holds some of them (each one of the plan, as often as the plan has it).
    const left = [...want];
    for (const row of rows) {
      const at = left.indexOf(row);
      expect(at, `the finding shown is one of the plan: ${row}`).toBeGreaterThanOrEqual(0);
      left.splice(at, 1);
    }
  }
  const counts = await severityCounts();
  expect(counts, 'the count of findings per severity').toEqual(SEVERITIES.map((severity) => run.findings.filter((f) => f.severity === severity).length));
}

async function checkIntegrity(run: PlannedRun): Promise<void> {
  const panel = page.locator('section[aria-labelledby="integrity-title"]');
  if (run.bi === null) {
    await expect(panel, 'no Build Integrity panel').toHaveCount(0);
    return;
  }
  const bi = run.bi;
  await expect(panel.locator('#integrity-state')).toContainText(t('en', `integrity.manifest_state.${bi.state}`));
  if (bi.state !== 'ok') {
    await expect(panel.locator('#integrity-note')).toBeVisible();
    await expect(panel.locator('#integrity-expected')).toHaveCount(0);
    return;
  }
  await expectNumber(panel.locator('#integrity-expected'), bi.expected, 'expected files');
  await expectNumber(panel.locator('#integrity-unexpected'), bi.unexpected, 'unexpected files');
  await expectNumber(panel.locator('#integrity-broken'), bi.broken, 'broken references');
  await expectNumber(panel.locator('#integrity-hashed'), bi.hashedBytes, 'hashed bytes');
  const overall = panel.locator('section[aria-labelledby="integrity-status-title"]');
  for (const status of STATUS_ORDER) {
    const item = overall.locator(`li[data-status="${status}"]`);
    await expect(item, `status ${status}`).toHaveCount(1);
    await expect(item).toContainText(t('en', `integrity.status.${status}`));
    expect(firstNumber(await item.locator('span').nth(1).textContent()), `files with status ${status}`).toBe(bi.statuses[status]);
  }
  const groups = panel.locator('li[data-group]');
  await expect(groups).toHaveCount(Object.keys(bi.groups).length);
  for (const [group, counts] of Object.entries(bi.groups)) {
    const box = panel.locator(`li[data-group="${group}"]`);
    await expect(box, `group ${group}`).toHaveCount(1);
    for (const status of STATUS_ORDER) {
      const item = box.locator(`li[data-status="${status}"]`);
      if (counts[status] === 0) {
        await expect(item, `group ${group} lists no ${status}`).toHaveCount(0);
      } else {
        await expect(item, `group ${group}, ${status}`).toHaveCount(1);
        expect(firstNumber(await item.locator('span').nth(1).textContent()), `group ${group}, status ${status}`).toBe(counts[status]);
      }
    }
  }
}

async function checkSequences(run: PlannedRun): Promise<void> {
  const panel = page.locator('section#input-sequence');
  if (run.is === null) {
    await expect(panel, 'no Input Sequence panel').toHaveCount(0);
    return;
  }
  const result = run.is;
  await expectNumber(panel.locator('#input-sequence-found'), result.found, 'recordings found');
  await expectNumber(panel.locator('#input-sequence-analyzed'), result.analyzed, 'recordings analyzed');
  await expect(panel.locator('#input-sequence-not-analyzed')).toHaveCount(result.found > result.analyzed ? 1 : 0);
  await expect(panel.locator('#input-sequence-thresholds dd'), 'the eight thresholds').toHaveCount(8);
  expect(firstNumber(await panel.locator('#input-sequence-thresholds dd').first().textContent())).toBe(150);
  const recordings = panel.locator('li[data-recording]');
  await expect(recordings).toHaveCount(result.recordings.length);
  for (const [position, recording] of result.recordings.entries()) {
    const box = recordings.nth(position);
    await expectText(box.locator('h4'), recording.path, `recording ${position}`);
    await expect(box.locator('[data-state]')).toHaveAttribute('data-state', recording.state);
    await expect(box.locator('[data-state]')).toContainText(t('en', `input_sequence.state.${recording.state}`));
    const timeline = box.locator('[data-section="timeline"] svg[data-chart="timeline"]');
    const curves = box.locator('[data-section="curves"] [data-curve]');
    if (recording.state !== 'ok') {
      await expect(timeline, `${recording.path}: no timeline`).toHaveCount(0);
      await expect(curves, `${recording.path}: no curves`).toHaveCount(0);
      continue;
    }
    const values = box.locator('dl > dd');
    await expectText(values.nth(0), recording.name ?? t('en', 'input_sequence.recording.not_given'), `${recording.path}: name`);
    await expectText(values.nth(1), recording.profile ?? t('en', 'input_sequence.recording.not_given'), `${recording.path}: profile`);
    expect(firstNumber(await values.nth(2).textContent()), `${recording.path}: raw rows`).toBe(recording.events);
    expect(firstNumber(await values.nth(3).textContent()), `${recording.path}: applied rows`).toBe(recording.applied);
    await expect(timeline, `${recording.path}: the timeline`).toHaveCount(1);
    await expect(curves, `${recording.path}: the curves`).toHaveCount(recording.curves);
    await expect(box.locator('[data-section="curves"] [data-curve] svg')).toHaveCount(recording.curves);
  }
}

/** The rows of the table of a scene: every one is there (docs/performance-budget.md 5.2). */
const PB_ROWS = ['frame-time-p50', 'frame-time-p95', 'frame-time-p99', 'frame-time-max', 'low-fps', 'spikes', 'draw-calls', 'memory-peak', 'memory-growth', 'gaps'];

/** A param of a finding of a scene, written as the English page writes a number (the page shows the same value in the table of the scene). */
function sceneParam(run: PlannedRun, capturePath: string, sceneId: string, code: string, param: string): string | null {
  const found = run.findings.find((f) => f.code === `performance_budget.${code}` && f.path === capturePath && f.params?.sceneId === sceneId);
  const value = found?.params?.[param];
  return value === undefined ? null : english(value);
}

async function checkPerformance(run: PlannedRun): Promise<void> {
  const panel = page.locator('section#performance-budget');
  if (run.pb === null || run.pb === undefined) {
    await expect(panel, 'no Performance Budget panel').toHaveCount(0);
    return;
  }
  const result = run.pb;
  await expect(panel.locator('#performance-budget-title')).toHaveText(t('en', 'performance_budget.heading'));
  await expectNumber(panel.locator('#performance-budget-found'), result.capturesTotal, 'captures found');
  await expectNumber(panel.locator('#performance-budget-analyzed'), result.capturesAnalyzed, 'captures analyzed');
  await expect(panel.locator('#performance-budget-not-analyzed')).toHaveCount(result.capturesTotal > result.capturesAnalyzed ? 1 : 0);
  await expect(panel.locator('#performance-budget-thresholds dd'), 'the four thresholds').toHaveCount(4);
  expect(firstNumber(await panel.locator('#performance-budget-thresholds dd').first().textContent()), 'the minimum FPS').toBe(30);
  const captures = panel.locator('li[data-capture]');
  await expect(captures).toHaveCount(result.captures.length);
  for (const [position, capture] of result.captures.entries()) {
    const box = captures.nth(position);
    await expectText(box.locator('h4'), capture.path, `capture ${position}`);
    await expect(box.locator('[data-state]').first()).toHaveAttribute('data-state', capture.state);
    await expect(box.locator('[data-state]').first()).toContainText(t('en', `performance_budget.state.${capture.state}`));
    const scenes = box.locator('li[data-scene]');
    if (capture.state !== 'ok') {
      await expect(scenes, `${capture.path}: no scene`).toHaveCount(0);
      await expect(box.locator('svg[data-chart]'), `${capture.path}: no chart`).toHaveCount(0);
      continue;
    }
    const facts = box.locator(':scope > dl > dd');
    await expectText(facts.nth(0), capture.name ?? t('en', 'performance_budget.capture.not_given'), `${capture.path}: name`);
    expect(groupedNumber(await facts.nth(4).textContent()), `${capture.path}: frames`).toBe(capture.frames);
    expect(groupedNumber(await facts.nth(5).textContent()), `${capture.path}: markers`).toBe(capture.markers);
    await expect(scenes, `${capture.path}: the scene cards`).toHaveCount(capture.scenes.length);
    for (const [s, id] of capture.scenes.entries()) {
      const card = scenes.nth(s);
      await expect.poll(async () => clean(await card.locator('h6').first().textContent()), { message: `${capture.path}: scene ${s}` }).toContain(id);
      await expect(card.locator('[data-part="scene-facts"]'), `${id}: its facts`).not.toBeEmpty();
      await expect(card.locator('tr[data-row]'), `${id}: the rows of its table`).toHaveCount(PB_ROWS.length);
      for (const row of PB_ROWS) await expect(card.locator(`tr[data-row="${row}"]`), `${id}: row ${row}`).toHaveCount(1);
      if (!capture.charts) continue;
      // The numbers of the findings of the scene are the ones its table shows (8.4), and a scene without the finding says there is none.
      const cell = (row: string): Locator => card.locator(`tr[data-row="${row}"] td`).first();
      const rowChecks: [string, string, string, string, string][] = [
        ['low-fps', 'low_fps_sustained', 'longestLowFpsMs', 'value.low_fps_none', 'stretch'],
        ['spikes', 'frame_spikes', 'worstFrameMs', 'value.spikes_none', 'spike'],
        ['draw-calls', 'draw_calls_over', 'peakDrawCalls', '', 'draw calls'],
        ['gaps', 'capture_gap', 'longestGapMs', 'value.gaps_none', 'gap'],
        ['memory-growth', 'memory_growth', 'growthBytesPerMinute', 'value.memory_growth_none', 'growth'],
      ];
      for (const [row, code, param, none, what] of rowChecks) {
        const value = sceneParam(run, capture.path, id, code, param);
        if (value === null) {
          if (none !== '') await expect(cell(row), `${id}: no ${what}`).toContainText(t('en', `performance_budget.${none}`));
        } else if (row === 'memory-growth') {
          await expect(cell(row), `${id}: the ${what}`).not.toContainText(t('en', 'performance_budget.value.memory_growth_none'));
        } else {
          await expect(cell(row), `${id}: the ${what}`).toContainText(value);
        }
      }
      await expect(card.locator('svg[data-chart="frame-timeline"]'), `${id}: the frame-time timeline`).toHaveCount(1);
      const heat = sceneParam(run, capture.path, id, 'low_fps_sustained', 'lowFpsRuns') === null ? 0 : 1;
      await expect(card.locator('svg[data-chart="low-fps-heatmap"]'), `${id}: the heatmap of the stretches under the budget`).toHaveCount(heat);
    }
  }
}

/** The panel of the Audio Cues module (docs/audio-cues.md 5.2, 8.3, 8.4, 8.6): the totals, the two properties, each log and each cue card. */
async function checkAudio(run: PlannedRun): Promise<void> {
  const panel = page.locator('section#audio-cues');
  if (run.ac === null || run.ac === undefined) {
    await expect(panel, 'no Audio Cues panel').toHaveCount(0);
    return;
  }
  const result = run.ac;
  await expect(panel.locator('#audio-cues-title')).toHaveText(t('en', 'audio_cues.heading'));
  await expectNumber(panel.locator('#audio-cues-found'), result.logsTotal, 'logs found');
  await expectNumber(panel.locator('#audio-cues-analyzed'), result.logsAnalyzed, 'logs analyzed');
  await expect(panel.locator('#audio-cues-not-analyzed')).toHaveCount(result.logsTotal > result.logsAnalyzed ? 1 : 0);
  await expect(panel.locator('#audio-cues-thresholds dd'), 'the two properties in force').toHaveCount(2);
  expect(groupedNumber(await panel.locator('#audio-cues-thresholds dd').first().textContent()), 'the window in force').toBe(200);
  const logs = panel.locator('li[data-log]');
  await expect(logs).toHaveCount(result.logs.length);
  for (const [position, log] of result.logs.entries()) {
    const box = logs.nth(position);
    await expectText(box.locator('h4'), log.path, `log ${position}`);
    await expect(box.locator('[data-state]').first()).toHaveAttribute('data-state', log.state);
    await expect(box.locator('[data-state]').first()).toContainText(t('en', `audio_cues.state.${log.state}`));
    const cards = box.locator('li[data-cue]');
    await expect(box.locator('svg[data-chart="audio-timeline"]'), `${log.path}: the timeline`).toHaveCount(log.timeline ? 1 : 0);
    if (log.state !== 'ok') {
      await expect(cards, `${log.path}: no cue card`).toHaveCount(0);
      await expect(box.locator(':scope > dl'), `${log.path}: no facts`).toHaveCount(0);
      continue;
    }
    const facts = box.locator(':scope > dl > dd');
    await expectText(facts.nth(0), log.name ?? t('en', 'audio_cues.log.not_given'), `${log.path}: name`);
    const counts: [number, number, string][] = [
      [3, log.declaredCues, 'cues declared'], [4, log.declaredVisuals, 'visuals declared'], [5, log.audioEvents, 'audio events'],
      [6, log.visualEvents, 'visual events'], [7, log.flavorOccurrences, 'flavor occurrences'],
    ];
    for (const [nth, want, what] of counts) expect(groupedNumber(await facts.nth(nth).textContent()), `${log.path}: ${what}`).toBe(want);
    await expectText(facts.nth(8), `${Math.round(log.durationMs / 100) / 10} s`, `${log.path}: duration`);
    // The highlighted bands and the ticks under the timeline come from the uncovered occurrences (8.3, 8.4): none in a clean session.
    await expect(box.locator('[data-chart-part="gap-band"]'), `${log.path}: the bands of the uncovered slices`).toHaveCount(log.gapSlots);
    await expect(box.locator('[data-chart-part="gap-mark"]'), `${log.path}: the ticks of the uncovered times`).toHaveCount(log.marks);
    await expect(cards, `${log.path}: the cue cards`).toHaveCount(log.cues.length);
    for (const [c, cue] of log.cues.entries()) {
      const card = cards.nth(c);
      const part = (name: string): Locator => card.locator(`[data-part="${name}"]`);
      await expect.poll(async () => clean(await card.locator('h6').first().textContent()), { message: `${log.path}: cue ${c}` }).toContain(cue.id);
      await expect(card.locator('[data-part="cue-not-judged"]'), `${cue.id}: judged`).toHaveCount(0);
      await expect(part('cue-window'), `${cue.id}: its window`).toContainText(`${english(cue.windowMs)} ms`);
      await expectText(part('cue-direction'), t('en', cue.directional ? 'audio_cues.cue.directional' : 'audio_cues.cue.not_directional'), `${cue.id}: direction setting`);
      expect(firstNumber(await part('cue-alternatives').textContent()), `${cue.id}: alternatives`).toBe(cue.alternatives);
      expect(groupedNumber(await part('cue-occurrences').textContent()), `${cue.id}: occurrences`).toBe(cue.occurrences);
      expect(groupedNumber(await part('cue-covered').textContent()), `${cue.id}: covered`).toBe(cue.covered);
      expect(groupedNumber(await part('cue-missed').textContent()), `${cue.id}: missed`).toBe(cue.missed);
      // The row of the lost direction exists only for a directional cue.
      await expect(part('cue-direction-lost'), `${cue.id}: direction lost row`).toHaveCount(cue.directional ? 1 : 0);
      if (cue.directional) expect(groupedNumber(await part('cue-direction-lost').textContent()), `${cue.id}: direction lost`).toBe(cue.directionLost);
      if (cue.uncoveredMs.length === 0) {
        await expect(part('cue-times'), `${cue.id}: no uncovered time`).toContainText(t('en', 'audio_cues.cue.times_none'));
        await expect(part('cue-times').locator('li')).toHaveCount(0);
      } else {
        await expect(part('cue-times').locator('li'), `${cue.id}: the uncovered times`).toHaveText(cue.uncoveredMs.map((ms) => `${english(ms)} ms`));
      }
    }
  }
}

/** A ratio of the document (hundredths) as the English page writes it: 407 reads 4.07, 450 reads 4.5, 2100 reads 21. */
function ratioText(hundredths: number | string): string {
  return (Number(hundredths) / 100).toLocaleString('en-US');
}

const VISION_MODES = ['protanopia', 'deuteranopia', 'tritanopia'] as const;
/** The findings list shows 25 rows a page (the run page); a run with more checks its first page and the bar of severities. */
const FINDINGS_PAGE = 25;

/** The panel of the UI Contrast module (docs/ui-contrast.md 5.2, 8.3, 8.4, 8.6): the totals, the level in force, each export, its screens and element cards. */
async function checkUiContrast(run: PlannedRun): Promise<void> {
  const panel = page.locator('section#ui-contrast');
  if (run.uc === null || run.uc === undefined) {
    await expect(panel, 'no UI Contrast panel').toHaveCount(0);
    return;
  }
  const result = run.uc;
  await expect(panel.locator('#ui-contrast-title')).toHaveText(t('en', 'ui_contrast.heading'));
  await expectNumber(panel.locator('#ui-contrast-found'), result.exportsTotal, 'exports found');
  await expectNumber(panel.locator('#ui-contrast-analyzed'), result.exportsAnalyzed, 'exports analyzed');
  await expect(panel.locator('#ui-contrast-not-analyzed')).toHaveCount(result.exportsTotal > result.exportsAnalyzed ? 1 : 0);
  const limits = panel.locator('#ui-contrast-thresholds');
  await expect(limits.locator('dd'), 'the level and the three requirements in force').toHaveCount(4);
  await expectText(limits.locator('[data-part="level"]'), result.thresholds.level, 'the level');
  await expectText(limits.locator('[data-part="required-text"]'), `${ratioText(result.thresholds.textHundredths)}:1`, 'the text requirement');
  await expectText(limits.locator('[data-part="required-large"]'), `${ratioText(result.thresholds.largeTextHundredths)}:1`, 'the large text requirement');
  await expectText(limits.locator('[data-part="required-component"]'), `${ratioText(result.thresholds.componentHundredths)}:1`, 'the component requirement');
  const exportsList = panel.locator('li[data-export]');
  await expect(exportsList).toHaveCount(result.exports.length);
  for (const [position, entry] of result.exports.entries()) {
    const box = exportsList.nth(position);
    await expectText(box.locator('h4'), entry.path, `export ${position}`);
    const state = box.locator('[data-state]').first();
    await expect(state).toHaveAttribute('data-state', entry.state);
    await expect(state).toContainText(t('en', `ui_contrast.state.${entry.state}`));
    const items = box.locator('li[data-item]');
    if (entry.state === 'invalid') {
      await expect(box.locator('[data-part="screens"]'), `${entry.path}: no facts`).toHaveCount(0);
      await expect(items, `${entry.path}: no element card`).toHaveCount(0);
      continue;
    }
    const facts = box.locator(':scope > dl > dd');
    const label = entry.export ?? { name: null, engine: null, build: null };
    for (const [nth, value, what] of [[0, label.name, 'name'], [1, label.engine, 'engine'], [2, label.build, 'build']] as [number, string | null, string][]) {
      await expectText(facts.nth(nth), value ?? t('en', 'ui_contrast.export.not_given'), `${entry.path}: ${what}`);
    }
    const count = async (part: string): Promise<number> => groupedNumber(await box.locator(`:scope > dl > dd[data-part="${part}"]`).textContent());
    expect(await count('screens'), `${entry.path}: screens`).toBe(entry.screens);
    expect(await count('text-elements'), `${entry.path}: text elements`).toBe(entry.textElements);
    expect(await count('component-elements'), `${entry.path}: component elements`).toBe(entry.componentElements);
    expect(await count('exempt-elements'), `${entry.path}: exempt elements`).toBe(entry.exemptElements);
    expect(await count('failing-text'), `${entry.path}: failing text`).toBe(entry.failingText);
    expect(await count('failing-component'), `${entry.path}: failing components`).toBe(entry.failingComponent);
    for (const mode of VISION_MODES) expect(await count(`collapsing-${mode}`), `${entry.path}: collapsing under ${mode}`).toBe(entry.collapsing[mode]);
    const worst = box.locator(':scope > dl > dd[data-part="worst-ratio"]');
    if (entry.worstRatioHundredths === null) await expectText(worst, t('en', 'ui_contrast.export.worst_none'), `${entry.path}: no lowest ratio`);
    else await expectText(worst, `${ratioText(entry.worstRatioHundredths)}:1`, `${entry.path}: the lowest ratio`);
    if (entry.state === 'empty') {
      await expect(box.locator('[data-section="screens"]'), `${entry.path}: no screen table`).toHaveCount(0);
      await expect(items, `${entry.path}: no element card`).toHaveCount(0);
      continue;
    }
    const rows = box.locator('tr[data-screen]');
    await expect(rows, `${entry.path}: the screens listed`).toHaveCount(entry.screenList.length);
    for (const [s, screen] of entry.screenList.entries()) {
      await expectText(rows.nth(s).locator('th'), screen.id, `${entry.path}: screen ${s}`);
      const cells = rows.nth(s).locator('td');
      expect(groupedNumber(await cells.nth(0).textContent()), `${screen.id}: judged`).toBe(screen.judged);
      expect(groupedNumber(await cells.nth(1).textContent()), `${screen.id}: failing`).toBe(screen.failing);
      expect(groupedNumber(await cells.nth(2).textContent()), `${screen.id}: collapsing`).toBe(screen.collapsing);
    }
    await expect(box.locator('[data-part="screens-omitted"]'), `${entry.path}: the screens left out`).toHaveCount(entry.screensOmitted > 0 ? 1 : 0);
    await expect(items, `${entry.path}: the element cards`).toHaveCount(entry.items.length);
    await expect(box.locator('[data-part="items-omitted"]'), `${entry.path}: the elements left out`).toHaveCount(entry.itemsOmitted > 0 ? 1 : 0);
    if (entry.itemsOmitted > 0) {
      expect(groupedNumber(await box.locator('[data-part="items-omitted"]').textContent()), `${entry.path}: how many elements are left out`).toBe(entry.itemsOmitted);
    }
    for (const [c, item] of entry.items.entries()) {
      const card = items.nth(c);
      const part = (name: string): Locator => card.locator(`[data-part="${name}"]`);
      const title = clean(await card.locator('h6').first().textContent());
      expect(title, `${entry.path}: element ${c}`).toContain(item.id);
      expect(title, `${item.id}: its screen`).toContain(item.screenId);
      await expectText(part('item-kind'), t('en', item.kind === 'text' ? 'ui_contrast.item.kind_text' : 'ui_contrast.item.kind_component'), `${item.id}: kind`);
      await expect(part('item-size-class'), `${item.id}: size class`).toHaveCount(item.sizeClass === null ? 0 : 1);
      await expectText(part('item-ratio'), `${ratioText(item.ratioHundredths)}:1`, `${item.id}: ratio`);
      await expectText(part('item-required'), `${ratioText(item.requiredHundredths)}:1`, `${item.id}: required ratio`);
      await expect(part('item-result'), `${item.id}: result`).toHaveAttribute('data-passes', String(item.passes));
      await expect(part('item-result')).toContainText(t('en', item.passes ? 'ui_contrast.item.pass' : 'ui_contrast.item.fail'));
      // The four pairs of colours: normal vision, and the module's simulation under each mode (painted from the strings it wrote).
      const normal = card.locator('li[data-vision="normal"]');
      await expect(normal.locator('[data-part="swatch"]'), `${item.id}: swatch in normal vision`).toHaveAttribute('data-fg', item.fg);
      await expect(normal.locator('[data-part="swatch"]')).toHaveAttribute('data-bg', item.bg);
      await expect(normal).toContainText(`${ratioText(item.ratioHundredths)}:1`);
      for (const mode of VISION_MODES) {
        const pair = item.simulated[mode];
        const seen = card.locator(`li[data-vision="${mode}"]`);
        await expect(seen.locator('[data-part="swatch"]'), `${item.id}: swatch under ${mode}`).toHaveAttribute('data-fg', pair.fg);
        await expect(seen.locator('[data-part="swatch"]')).toHaveAttribute('data-bg', pair.bg);
        await expect(seen, `${item.id}: ratio under ${mode}`).toContainText(`${ratioText(pair.ratioHundredths)}:1`);
        await expect(seen.locator('[data-collapses]'), `${item.id}: collapses under ${mode}`).toHaveAttribute('data-collapses', String(pair.collapses));
        await expect(seen.locator('[data-collapses]')).toContainText(t('en', pair.collapses ? 'ui_contrast.item.collapses' : 'ui_contrast.item.holds'));
      }
    }
  }
  // The ratios of the findings read as numbers ("4.07 to 1"; ICU: 450 reads 4.5), not as hundredths; only when the whole list is on the page.
  if (run.findings.length > 0 && run.findings.length <= FINDINGS_PAGE) {
    const texts = (await page.$$eval('section[aria-labelledby="findings-title"] ul[aria-busy] > li p.break-words', (nodes) => nodes.map((n) => n.textContent ?? ''))).map(clean);
    for (const finding of run.findings) {
      const params = finding.params ?? {};
      if (params.ratioHundredths === undefined) continue;
      const needles = [String(params.elementId), `${ratioText(params.ratioHundredths)} to 1`, `${ratioText(params.requiredHundredths)} to 1`];
      if (params.simulatedRatioHundredths !== undefined) needles.push(`${ratioText(params.simulatedRatioHundredths)} to 1`);
      expect(texts.some((text) => needles.every((needle) => text.includes(needle))), `the text of ${finding.code} of ${params.elementId}: ${needles.join(' | ')}`).toBe(true);
    }
  }
}

/** The whole numbers of a text, in order, thousands separators removed ("x 120, y 0, 3,200 by 1,440 pixels" reads 120, 0, 3200, 1440). */
function numbersIn(text: string | null): number[] {
  return (text ?? '').match(/-?\d[\d,]*/g)?.map((n) => Number(n.replace(/,/g, ''))) ?? [];
}

/** A part of the layout export in permille as the English page writes it: 208 reads "20.8%", 1000 "100%", 120 "12%" (the page divides by 10). */
function permilleText(permille: number | string): string {
  return `${(Number(permille) / 10).toLocaleString('en-US')}%`;
}

/** `issueBits` of docs/layout-stress.md 5.2: the rules the bits name, in the order of the table, and the key of each in `byRule`. */
const LS_RULES = [
  { bit: 1, rule: 'offscreen', key: 'offscreen' },
  { bit: 2, rule: 'outside_viewport', key: 'outsideViewport' },
  { bit: 4, rule: 'outside_safe_area', key: 'outsideSafeArea' },
  { bit: 8, rule: 'clipped', key: 'clipped' },
  { bit: 16, rule: 'overlap', key: 'overlap' },
  { bit: 32, rule: 'covered', key: 'covered' },
  { bit: 64, rule: 'too_small', key: 'tooSmall' },
  { bit: 128, rule: 'text_overflow', key: 'textOverflow' },
] as const;

/** The panel of the Layout Stress module (docs/layout-stress.md 5.2, 8.3, 8.4, 8.6): the totals, the level in force, each export, its layouts, the
 *  figure of each layout drawn from the document and the table of its failing elements. */
async function checkLayoutStress(run: PlannedRun): Promise<void> {
  const panel = page.locator('section#layout-stress');
  if (run.ls === null || run.ls === undefined) {
    await expect(panel, 'no Layout Stress panel').toHaveCount(0);
    return;
  }
  const result = run.ls;
  await expect(panel.locator('#layout-stress-title')).toHaveText(t('en', 'layout_stress.heading'));
  await expectNumber(panel.locator('#layout-stress-found'), result.exportsTotal, 'exports found');
  await expectNumber(panel.locator('#layout-stress-analyzed'), result.exportsAnalyzed, 'exports analyzed');
  await expect(panel.locator('#layout-stress-not-analyzed')).toHaveCount(result.exportsTotal > result.exportsAnalyzed ? 1 : 0);
  await expect(panel.locator('#layout-stress-thresholds-not-judged'), 'the rules ran: the level is judged').toHaveCount(0);
  const limits = panel.locator('#layout-stress-thresholds');
  await expect(limits.locator('dd'), 'the level and the two values in force').toHaveCount(3);
  await expectText(limits.locator('[data-part="level"]'), result.thresholds.level, 'the level');
  await expectText(limits.locator('[data-part="min-target"]'), `${english(result.thresholds.minTargetPx)} px`, 'the smallest target');
  await expectText(limits.locator('[data-part="overlap-min"]'), `${english(result.thresholds.overlapMinPercent)}%`, 'the overlap that counts');
  await expect(panel.locator('#layout-stress-none'), 'exports listed').toHaveCount(result.exports.length === 0 ? 1 : 0);
  const exportsList = panel.locator('li[data-export]');
  await expect(exportsList).toHaveCount(result.exports.length);
  for (const [position, entry] of result.exports.entries()) {
    const box = exportsList.nth(position);
    await expectText(box.locator('h4'), entry.path, `export ${position}`);
    const state = box.locator('[data-state]').first();
    await expect(state).toHaveAttribute('data-state', entry.state);
    await expect(state).toContainText(t('en', `layout_stress.state.${entry.state}`));
    const layouts = box.locator('li[data-layout]');
    if (entry.state === 'invalid') {
      await expect(box.locator('[data-part="invalid-note"]'), `${entry.path}: the note that it could not be used`).toHaveCount(1);
      await expect(box.locator('[data-part="layouts-total"]'), `${entry.path}: no facts`).toHaveCount(0);
      await expect(layouts, `${entry.path}: no layout card`).toHaveCount(0);
      continue;
    }
    const facts = box.locator(':scope > dl > dd');
    const label = entry.export ?? { name: null, engine: null, build: null };
    for (const [nth, value, what] of [[0, label.name, 'name'], [1, label.engine, 'engine'], [2, label.build, 'build']] as [number, string | null, string][]) {
      await expectText(facts.nth(nth), value ?? t('en', 'layout_stress.export.not_given'), `${entry.path}: ${what}`);
    }
    const count = async (part: string): Promise<number> => groupedNumber(await box.locator(`:scope > dl > dd[data-part="${part}"]`).textContent());
    expect(await count('layouts-total'), `${entry.path}: layouts`).toBe(entry.layoutsTotal);
    expect(await count('elements-total'), `${entry.path}: elements`).toBe(entry.elementsTotal);
    expect(await count('judged-elements'), `${entry.path}: judged elements`).toBe(entry.judgedElements);
    expect(await count('interactive-elements'), `${entry.path}: interactive elements`).toBe(entry.interactiveElements);
    expect(await count('decor-elements'), `${entry.path}: decoration elements`).toBe(entry.decorElements);
    expect(await count('failing-elements'), `${entry.path}: failing elements`).toBe(entry.failingElements);
    for (const { rule, key } of LS_RULES) expect(await count(`rule-${rule}`), `${entry.path}: findings of ${rule}`).toBe(entry.byRule[key]);
    await expect(box.locator('[data-part="not-judged"]'), `${entry.path}: every statistic is judged`).toHaveCount(0);
    await expect(box.locator('[data-part="empty-note"]'), `${entry.path}: the note of an export with nothing to judge`).toHaveCount(entry.state === 'empty' ? 1 : 0);
    if (entry.state === 'empty') {
      await expect(layouts, `${entry.path}: no layout card`).toHaveCount(0);
      continue;
    }
    await expect(box.locator('[data-part="export-not-judged"]')).toHaveCount(0);
    await expect(layouts, `${entry.path}: the layout cards`).toHaveCount(entry.layouts.length);
    await expect(box.locator('[data-part="layouts-none"]')).toHaveCount(entry.layouts.length === 0 ? 1 : 0);
    await expect(box.locator('[data-part="layouts-omitted"]'), `${entry.path}: the layouts left out`).toHaveCount(entry.layoutsOmitted > 0 ? 1 : 0);
    if (entry.layoutsOmitted > 0) {
      expect(groupedNumber(await box.locator('[data-part="layouts-omitted"]').textContent()), `${entry.path}: how many layouts are left out`).toBe(entry.layoutsOmitted);
    }
    for (const [l, layout] of entry.layouts.entries()) {
      const card = layouts.nth(l);
      const part = (name: string): Locator => card.locator(`[data-part="${name}"]`);
      const title = clean(await card.locator('h6').first().textContent());
      expect(title, `${entry.path}: layout ${l}`).toContain(layout.screenId);
      expect(numbersIn(title), `${layout.screenId}: the size in the title`).toEqual(numbersIn(layout.screenId).concat([layout.width, layout.height]));
      expect(numbersIn(await part('layout-viewport').textContent()), `${layout.screenId}: the visible area`).toEqual([layout.width, layout.height]);
      if (layout.safeArea === null) {
        await expectText(part('layout-safe-area'), t('en', 'layout_stress.layout.safe_area_none'), `${layout.screenId}: no safe area`);
      } else {
        const safe = layout.safeArea;
        expect(numbersIn(await part('layout-safe-area').textContent()), `${layout.screenId}: the safe area`).toEqual([safe.x, safe.y, safe.w, safe.h]);
      }
      expect(groupedNumber(await part('layout-judged').textContent()), `${layout.screenId}: judged`).toBe(layout.judged);
      expect(groupedNumber(await part('layout-failing').textContent()), `${layout.screenId}: failing`).toBe(layout.failing);
      await expect(part('items-omitted'), `${layout.screenId}: the elements left out`).toHaveCount(layout.itemsOmitted > 0 ? 1 : 0);
      if (layout.itemsOmitted > 0) {
        expect(groupedNumber(await part('items-omitted').textContent()), `${layout.screenId}: how many elements are left out`).toBe(layout.itemsOmitted);
      }
      const figure = card.locator('svg[data-chart="layout-figure"]');
      const rows = card.locator('table[data-part="layout-items"] tr[data-item]');
      if (layout.items.length === 0) {
        await expect(part('items-none'), `${layout.screenId}: nothing to draw`).toHaveCount(1);
        await expect(figure).toHaveCount(0);
        await expect(rows).toHaveCount(0);
        continue;
      }
      await expect(part('items-none')).toHaveCount(0);
      // The figure is drawn from the numbers of the document: the viewport, the safe area and one box per failing element, numbered as the table.
      await expect(figure).toHaveCount(1);
      await expect(figure).toHaveAttribute('role', 'img');
      const viewport = figure.locator('rect[data-chart-part="viewport"]');
      await expect(viewport).toHaveAttribute('width', String(layout.width));
      await expect(viewport).toHaveAttribute('height', String(layout.height));
      await expect(figure.locator('rect[data-chart-part="safe-area"]'), `${layout.screenId}: the dashed safe area`).toHaveCount(layout.safeArea === null ? 0 : 1);
      if (layout.safeArea !== null) {
        const safeRect = figure.locator('rect[data-chart-part="safe-area"]');
        for (const [name, value] of [['x', layout.safeArea.x], ['y', layout.safeArea.y], ['width', layout.safeArea.w], ['height', layout.safeArea.h]] as [string, number][]) {
          await expect(safeRect, `${layout.screenId}: safe area ${name}`).toHaveAttribute(name, String(value));
        }
      }
      const boxes = figure.locator('rect[data-chart-part="box"]');
      await expect(boxes, `${layout.screenId}: one box for each failing element described`).toHaveCount(layout.items.length);
      await expect(figure.locator('text[data-chart-part="box-number"]')).toHaveCount(layout.items.length);
      await expect(rows, `${layout.screenId}: the table rows`).toHaveCount(layout.items.length);
      for (const [c, item] of layout.items.entries()) {
        const drawn = boxes.nth(c);
        await expect(drawn, `${item.id}: interactive is the outline`).toHaveAttribute('data-interactive', String(item.interactive));
        for (const [name, value] of [['x', item.x], ['y', item.y], ['width', item.w], ['height', item.h]] as [string, number][]) {
          await expect(drawn, `${item.id}: box ${name}`).toHaveAttribute(name, String(value));
        }
        await expectText(figure.locator('text[data-chart-part="box-number"]').nth(c), String(c + 1), `${item.id}: its number in the figure`);
        const row = rows.nth(c);
        await expectText(row.locator('[data-part="item-id"]'), item.id, `${layout.screenId}: element ${c}`);
        await expect(row.locator('[data-part="item-kind"]')).toContainText(t('en', `layout_stress.kind.${item.kind}`));
        await expect(row.locator('[data-part="item-interactive"]'), `${item.id}: interactive`).toHaveCount(item.interactive ? 1 : 0);
        expect(numbersIn(await row.locator('[data-part="item-box"]').textContent()), `${item.id}: its box`).toEqual([item.x, item.y, item.w, item.h]);
        const wanted = LS_RULES.filter(({ bit }) => (item.issueBits & bit) !== 0).map(({ rule }) => rule);
        const issues = row.locator('li[data-issue]');
        await expect(issues, `${item.id}: its problems`).toHaveCount(wanted.length);
        for (const [i, rule] of wanted.entries()) {
          await expect(issues.nth(i)).toHaveAttribute('data-issue', rule);
          await expect(issues.nth(i)).toContainText(t('en', `layout_stress.issue.${rule}`));
        }
      }
    }
  }
  // The parts of the findings in permille read as percents ("20.8%": the page divides by 10) and the sizes with their separators; only when the
  // whole list is on the page.
  if (run.findings.length > 0 && run.findings.length <= FINDINGS_PAGE) {
    const texts = (await page.$$eval('section[aria-labelledby="findings-title"] ul[aria-busy] > li p.break-words', (nodes) => nodes.map((n) => n.textContent ?? ''))).map(clean);
    for (const finding of run.findings) {
      const params = finding.params ?? {};
      if (params.elementId === undefined) continue;
      const needles = [String(params.elementId)];
      for (const [name, value] of Object.entries(params)) {
        if (name.endsWith('Permille')) needles.push(permilleText(value));
        if (name === 'otherElementId' || name === 'coveringElementId') needles.push(String(value));
      }
      if (params.viewportWidthPx !== undefined) needles.push(`${english(params.viewportWidthPx)} by ${english(params.viewportHeightPx)} pixels`);
      expect(texts.some((text) => needles.every((needle) => text.includes(needle))), `the text of ${finding.code} of ${params.elementId}: ${needles.join(' | ')}`).toBe(true);
    }
  }
}

// ---- Session Stability (task X18) ---------------------------------------------------------------------------------------------------

const SS_SLOTS = 32;

/** The size formatter of the app as the English page uses it (`formatBytes` of the frontend): 1 KB = 1024 bytes, one decimal from KB up. */
function bytesText(bytes: number): string {
  const units = ['byte', 'kilobyte', 'megabyte', 'gigabyte', 'terabyte'];
  let value = bytes;
  let unit = 0;
  while (value >= 1024 && unit < units.length - 1) {
    value /= 1024;
    unit += 1;
  }
  return new Intl.NumberFormat('en', {
    style: 'unit', unit: units[unit], unitDisplay: unit === 0 ? 'long' : 'short', maximumFractionDigits: unit === 0 ? 0 : 1,
  }).format(value);
}

/** A level or a rate of a resource in the unit of the document: bytes with the size formatter, units as a number; a negative one keeps its sign. */
function levelText(unit: string, value: number): string {
  const size = Math.abs(value);
  return (value < 0 ? '-' : '') + (unit === 'bytes' ? bytesText(size) : english(size));
}

/** The page shows a time of the session in minutes with one decimal ("31.6 min", "60 min") and a gap in seconds with one decimal. */
const minutesText = (ms: number): string => `${english(Math.round(ms / 6000) / 10)} min`;
const secondsText = (ms: number): string => `${english(Math.round(ms / 100) / 10)} s`;

/** `docs/session-stability.md` 5.2: the time of slot `k` from the origin of the file. */
const slotTimeMs = (k: number, warmupMs: number, analyzedMs: number): number => warmupMs + Math.floor(((2 * k + 1) * analyzedMs) / 64);

const counted = (n: number, one: string, other: string): string => `${english(n)} ${n === 1 ? one : other}`;

/** A time of a finding is in minutes with two decimals at most and the plural of the language ("1 minute", "44.83 minutes"). */
const findingMinutes = (ms: number): string => counted(Math.round(ms / 600) / 100, 'minute', 'minutes');

/** What a finding of the module says about its params, as the English sentence writes it (the locale files hold the words, this holds the arithmetic). */
function ssNeedles(finding: PlannedRun['findings'][number]): string[] {
  const needles: string[] = [];
  for (const [name, value] of Object.entries(finding.params ?? {})) {
    if (typeof value === 'number') needles.push(name.endsWith('Ms') ? findingMinutes(value) : english(value));
    else if (name === 'resourceId') needles.push(value);
    else if (name === 'resourceKind') needles.push(t('en', `values.resource_kind.${value}`));
    else if (name === 'notJudgedReason') needles.push(t('en', `values.not_judged_reason.${value}`));
    else if (name === 'sessionProblem') needles.push(t('en', `values.session_problem.${value}`));
    else if (name === 'sessionPointer') needles.push(value === '' ? t('en', 'session_stability.pointer_root') : value);
  }
  return needles;
}

/** The panel of the Session Stability module (docs/session-stability.md 5.2, 8.3, 8.4): the totals, the two limits, each log, each described resource
 *  with its numbers, and the 32-slot trend drawn from the document with its table. */
async function checkSessionStability(run: PlannedRun): Promise<void> {
  const panel = page.locator('section#session-stability');
  if (run.ss === null || run.ss === undefined) {
    await expect(panel, 'no Session Stability panel').toHaveCount(0);
    return;
  }
  const result = run.ss;
  await expect(panel.locator('#session-stability-title')).toHaveText(t('en', 'session_stability.heading'));
  await expect(panel.locator('#session-stability-scope-note')).toHaveText(t('en', 'session_stability.scope_note'));
  await expectNumber(panel.locator('#session-stability-found'), result.logsTotal, 'logs found');
  await expectNumber(panel.locator('#session-stability-analyzed'), result.logsAnalyzed, 'logs analyzed');
  await expect(panel.locator('#session-stability-not-analyzed')).toHaveCount(result.logsTotal > result.logsAnalyzed ? 1 : 0);
  await expect(panel.locator('#session-stability-thresholds-not-judged'), 'the rules ran: the limits are judged').toHaveCount(0);
  const limits = panel.locator('#session-stability-thresholds');
  await expect(limits.locator('dd'), 'the two limits in force').toHaveCount(2);
  await expectText(limits.locator('[data-part="max-growth-bytes"]'), `${levelText('bytes', result.thresholds.maxGrowthBytesPerMinute)} per minute`, 'the limit of a byte resource');
  await expectText(limits.locator('[data-part="max-growth-items"]'), `${levelText('count', result.thresholds.maxGrowthItemsPerMinute)} per minute`, 'the limit of a counted resource');
  await expect(panel.locator('#session-stability-none'), 'logs listed').toHaveCount(result.logs.length === 0 ? 1 : 0);
  const logs = panel.locator('li[data-log]');
  await expect(logs).toHaveCount(result.logs.length);
  for (const [position, entry] of result.logs.entries()) {
    const box = logs.nth(position);
    await expectText(box.locator('h4').first(), entry.path, `log ${position}`);
    const state = box.locator('[data-state]').first();
    await expect(state).toHaveAttribute('data-state', entry.state);
    await expect(state).toContainText(t('en', `session_stability.state.${entry.state}`));
    const cards = box.locator('li[data-resource]');
    await expect(box.locator('[data-part="invalid-note"]'), `${entry.path}: the note that it could not be used`).toHaveCount(entry.state === 'invalid' ? 1 : 0);
    if (entry.state === 'invalid') {
      await expect(box.locator('[data-part="declared-resources"]'), `${entry.path}: no facts`).toHaveCount(0);
      await expect(cards, `${entry.path}: no resource card`).toHaveCount(0);
      continue;
    }
    const facts = box.locator(':scope > dl > dd');
    const label = entry.session ?? { name: null, engine: null, build: null };
    for (const [nth, value, what] of [[0, label.name, 'name'], [1, label.engine, 'engine'], [2, label.build, 'build']] as [number, string | null, string][]) {
      await expectText(facts.nth(nth), value ?? t('en', 'session_stability.log.not_given'), `${entry.path}: ${what}`);
    }
    const fact = (part: string): Locator => box.locator(`:scope > dl > dd[data-part="${part}"]`);
    await expectText(fact('declared-resources'), english(entry.declaredResources), `${entry.path}: declared resources`);
    await expectText(fact('samples'), english(entry.samples), `${entry.path}: samples`);
    await expectText(fact('duration'), minutesText(entry.durationMs), `${entry.path}: the length of the session`);
    await expectText(fact('warmup'), minutesText(entry.warmupMs), `${entry.path}: the warm-up`);
    await expect(box.locator('[data-part="empty-note"]'), `${entry.path}: the note of a log with nothing to judge`).toHaveCount(entry.state === 'empty' ? 1 : 0);
    if (entry.state === 'empty') {
      await expect(cards, `${entry.path}: no resource card`).toHaveCount(0);
      continue;
    }
    await expect(cards, `${entry.path}: the resource cards`).toHaveCount(entry.resources.length);
    await expect(box.locator('[data-part="resources-omitted"]'), `${entry.path}: the resources left out`).toHaveCount(entry.resourcesOmitted > 0 ? 1 : 0);
    if (entry.resourcesOmitted > 0) {
      await expectText(box.locator('[data-part="resources-omitted"]'), `${counted(entry.resourcesOmitted, 'more resource is', 'more resources are')} not listed here; the resources with a finding come first.`,
        `${entry.path}: how many resources are left out`);
    }
    for (const [r, resource] of entry.resources.entries()) {
      const card = cards.nth(r);
      const part = (name: string): Locator => card.locator(`:scope > dl [data-part="${name}"]`);
      const what = `${entry.path} ${resource.id}`;
      await expectText(card.locator('[data-part="resource-id"]'), resource.id, `${what}: the id`);
      const badge = card.locator('[data-trend]').first();
      await expect(badge, `${what}: the trend`).toHaveAttribute('data-trend', resource.trend);
      await expect(badge).toContainText(t('en', `session_stability.trend.${resource.trend}`));
      await expectText(part('kind'), t('en', `values.resource_kind.${resource.kind}`), `${what}: the kind`);
      await expectText(part('unit'), t('en', `session_stability.unit.${resource.unit === 'bytes' ? 'bytes' : 'count'}`), `${what}: the unit`);
      const notJudged = t('en', 'session_stability.not_judged');
      const numberOrNot = (value: number | null, rate: boolean): string =>
        value === null ? notJudged : rate ? `${levelText(resource.unit, value)} per minute` : levelText(resource.unit, value);
      await expectText(part('rate'), numberOrNot(resource.ratePerMinute, true), `${what}: the growth rate`);
      await expectText(part('limit'), numberOrNot(resource.maxGrowthPerMinute, true), `${what}: the growth limit`);
      await expectText(part('tail-rate'), numberOrNot(resource.tailRatePerMinute, true), `${what}: the growth rate at the end`);
      await expectText(part('start-level'), numberOrNot(resource.startLevel, false), `${what}: the level at the start`);
      await expectText(part('end-level'), numberOrNot(resource.endLevel, false), `${what}: the level at the end`);
      await expectText(part('peak-level'), numberOrNot(resource.peakLevel, false), `${what}: the highest level`);
      await expectText(part('step'), resource.stepSize !== null && resource.stepMs !== null
        ? `${levelText(resource.unit, resource.stepSize)} about ${english(Math.round(resource.stepMs / 6000) / 10)} min into the session`
        : t('en', 'session_stability.resource.no_step'), `${what}: the step`);
      await expectText(part('window'), minutesText(resource.analyzedMs), `${what}: the analysed window`);
      await expectText(part('window-samples'), english(resource.windowSamples), `${what}: the samples of the window`);
      await expectText(part('bins'), `${english(resource.binsFilled)} of ${SS_SLOTS}`, `${what}: the parts of the window with samples`);
      await expectText(part('gaps'), english(resource.gaps), `${what}: the gaps`);
      await expectText(part('longest-gap'), secondsText(resource.longestGapMs), `${what}: the longest interval`);
      const gapsNote = card.locator('[data-part="gaps-note"]');
      await expect(gapsNote, `${what}: the note about gaps`).toHaveCount(resource.gaps > 0 ? 1 : 0);
      if (resource.gaps > 0) await expect(gapsNote).toContainText(counted(resource.gaps, 'gap', 'gaps'));
      const chart = card.locator('svg[data-chart="session-trend"]');
      await expect(card.locator('[data-part="resource-not-judged"]'), `${what}: the rules ran`).toHaveCount(0);
      await expect(card.locator('[data-part="no-series"]')).toHaveCount(0);
      if (resource.series === null) {
        await expect(chart, `${what}: nothing to draw`).toHaveCount(0);
        await expect(card.locator('[data-part="resource-too-little"]'), `${what}: the note that this is not a pass`).toHaveCount(1);
        continue;
      }
      await expect(card.locator('[data-part="resource-too-little"]')).toHaveCount(0);
      await expect(chart).toHaveCount(1);
      const series = resource.series;
      expect(series.length, `${what}: the slots of the document`).toBe(SS_SLOTS);
      const present = series.filter((v): v is number => v !== null);
      await expect(chart.locator('[data-chart-part="point"]'), `${what}: a point for each slot with samples`).toHaveCount(present.length);
      await expect(chart.locator('[data-chart-part="empty-slot"]'), `${what}: a cross for each slot without samples`).toHaveCount(SS_SLOTS - present.length);
      let runs = 0;
      series.forEach((v, k) => { if (v !== null && (k === 0 || series[k - 1] === null)) runs += 1; });
      await expect(chart.locator('[data-chart-part="line"]'), `${what}: the line breaks at an empty slot`).toHaveCount(runs);
      const label = clean(await chart.getAttribute('aria-label'));
      expect(label, `${what}: the sentence for assistive technology`).toContain(`Trend of the resource ${resource.id}: ${t('en', `session_stability.trend.${resource.trend}`)}.`);
      expect(label).toContain(counted(present.length, 'point', 'points'));
      // The slot of the step: the one whose time of 5.2 is the `stepMs` of the document.
      const stepSlot = resource.stepMs === null ? -1 : Array.from({ length: SS_SLOTS }, (_, k) => k).find((k) => slotTimeMs(k, entry.warmupMs, resource.analyzedMs) === resource.stepMs) ?? -2;
      expect(stepSlot, `${what}: stepMs is the time of a slot`).not.toBe(-2);
      await expect(chart.locator('[data-chart-part="step"]'), `${what}: the dashed line of the step`).toHaveCount(stepSlot >= 0 ? 1 : 0);
      await expect(chart.locator('[data-chart-part="step-mark"]')).toHaveCount(stepSlot >= 0 ? 1 : 0);
      if (stepSlot >= 0) {
        await expect(chart.locator('[data-chart-part="step"]')).toHaveAttribute('data-slot', String(stepSlot));
        expect(label).toContain(`a step marked at about ${english(Math.round(resource.stepMs! / 6000) / 10)} minutes into the session`);
      }
      const figure = card.locator('figure');
      await expect(figure.locator('[data-chart-part="legend"]')).toContainText(t('en', 'session_stability.trend_chart.legend'));
      await expect(figure.locator('[data-chart-part="range"]')).toHaveText(
        `Lowest ${levelText(resource.unit, Math.min(...present))}, highest ${levelText(resource.unit, Math.max(...present))}.`);
      // The table says the same in words: 32 rows, each the time of its slot (5.2) and its level or "No samples".
      const rows = await figure.locator('details[data-part="trend-table"] tr[data-slot]').evaluateAll((trs) => trs.map((tr) => ({
        slot: tr.getAttribute('data-slot'),
        time: tr.querySelector('[data-part="slot-time"]')?.textContent ?? '',
        level: tr.querySelector('[data-part="slot-level"]')?.textContent ?? '',
        step: tr.querySelector('[data-part="slot-step"]') !== null,
      })));
      expect(rows.length, `${what}: one row for each slot`).toBe(SS_SLOTS);
      for (const [k, row] of rows.entries()) {
        expect(row.slot, `${what}: the number of the slot`).toBe(String(k));
        expect(clean(row.time), `${what}: the time of slot ${k}`).toBe(minutesText(slotTimeMs(k, entry.warmupMs, resource.analyzedMs)));
        const value = series[k]!;
        const expected = value === null ? t('en', 'session_stability.trend_chart.no_samples') : levelText(resource.unit, value);
        expect(clean(row.level).replace(` (${t('en', 'session_stability.trend_chart.step_here')})`, ''), `${what}: the level of slot ${k}`).toBe(expected);
        expect(row.step, `${what}: the step is marked in slot ${k} only`).toBe(k === stepSlot);
      }
    }
  }
  // The texts of the findings: every time in minutes with the plural of the language, every number grouped, the labels of the enums; only when the
  // whole list is on the page.
  if (run.findings.length > 0 && run.findings.length <= FINDINGS_PAGE) {
    const texts = (await page.$$eval('section[aria-labelledby="findings-title"] ul[aria-busy] > li p.break-words', (nodes) => nodes.map((n) => n.textContent ?? ''))).map(clean);
    for (const finding of run.findings) {
      const needles = ssNeedles(finding);
      expect(texts.some((text) => needles.every((needle) => text.includes(needle))), `the text of ${finding.code}: ${needles.join(' | ')}`).toBe(true);
    }
  }
}

/** With AI off: the preview is built without a server, the confirmation is refused and no report exists afterwards. */
async function checkAiOff(runId: string, moduleId: string, step: string): Promise<void> {
  const id = (name: string): string => `#ai-report-${name}-${moduleId}`;
  await page.locator(id('preview-button')).click();
  await expect(page.locator(id('preview'))).toBeVisible();
  await expect(page.locator(id('instruction'))).not.toBeEmpty();
  await snap(page, `${step}-ai-preview`);
  await page.locator(id('confirm')).click();
  await expect(page.locator(id('unavailable'))).toContainText(t('en', 'ai_report.not_available'));
  await snap(page, `${step}-ai-refused`);
  const report = await api('GET', `/runs/${runId}/modules/${moduleId}/ai-report`);
  expect(report.status, 'no AI report exists after the refused request').toBe(404);
  expect(report.json?.code, JSON.stringify({ runId, moduleId, report })).toBe('ai_report.not_found');
}

// ---- the steps --------------------------------------------------------------------------------------------------------

test('01 the shell is ready, the backend is up, the language is English', async () => {
  await expect(page.locator('header p[role="status"]')).toHaveText(t("en", "app.health.up"), { timeout: 90_000 });
  if ((await page.locator('#app-language').inputValue()) !== 'en') await chooseLanguage('en');
  await expect(page.locator('h1')).toHaveText(t('en', 'projects.title'));
  expect(page.url().startsWith('app://shipcheck/'), 'the page is the packaged-style renderer').toBe(true);
  await snap(page, 'projects-start');
});

test('02 create a project', async () => {
  await page.locator('#project-name').fill(projectName);
  await beat(page, 0.5);
  await page.locator('form button[type="submit"]').click();
  // Creating a project opens it.
  await expect(page.locator('h1')).toContainText(projectName);
  await snap(page, 'project-created');
  projectId = new URL(page.url()).pathname.split('/').pop() ?? '';
  expect(projectId).toMatch(/^[0-9a-f-]{36}$/);
  // The modules the form must offer are the ones the backend lists (not a number written here); the list of the spec must be the same.
  const listed = await api('GET', '/modules');
  expect(listed.status).toBe(200);
  const offered: string[] = (listed.json?.items ?? []).map((m: { id: string }) => m.id).filter((id: string) => id !== 'core').sort();
  expect(offered, 'the modules of the backend are the modules of the spec').toEqual([...MODULES].sort());
  await expect(page.locator('#run-modules input[type="checkbox"]'), 'a choice for each module').toHaveCount(offered.length);
  for (const id of offered) await expect(page.locator(`label[for="run-module-${id}"]`)).toContainText(t('en', `modules.name.${id}`));
  await snap(page, 'project-new-run-form');
});

// The plan is read when the file is loaded: one test per planned run. Without `make samples` there is none, and the last test says so.
function loadPlan(): PlannedRun[] {
  try {
    return readIndex().e2e;
  } catch {
    return [];
  }
}
const plan = loadPlan();
for (const [position, run] of plan.entries()) {
  const tick = run.modules.length === 0 ? 'all-modules' : run.modules.map((id) => id.replace('_', '-')).join('+');
  const name = slug(String(position + 1).padStart(2, '0'), run.sample, run.kind, tick);

  test(`${String(position + 3).padStart(2, '0')} run ${run.sample} as a ${run.kind}, modules: ${run.modules.join(', ') || 'all'}`, async () => {
    test.setTimeout(RUN_TIMEOUT_MS + 60_000);
    await openProject();
    await page.locator('#run-kind').selectOption(run.kind);
    for (const id of MODULES) await page.locator(`#run-module-${id}`).setChecked(run.modules.includes(id));
    const where = samplePath(index, run);
    await page.locator('#run-path').fill(where);
    await snap(page, `${name}-form`);

    await page.locator('form button[type="submit"]').click();
    const newest = page.locator('section[aria-labelledby="runs-title"] ul > li').first();
    await expect(newest).toContainText(where);
    await newest.locator('a[href*="/runs/"]').click();
    await expect(page).toHaveURL(/\/runs\/[0-9a-f-]{36}$/);
    const runId = new URL(page.url()).pathname.split('/').pop() ?? '';
    expect(runId).toMatch(/^[0-9a-f-]{36}$/);

    // Through the UI only: the badge of the header turns to "completed" when the run ends.
    const badge = page.locator('section > header app-run-status-badge');
    await expect(badge.locator('.fa-circle-check, .fa-circle-xmark').first()).toBeVisible({ timeout: RUN_TIMEOUT_MS });
    await expect(badge.locator('.fa-circle-xmark'), 'the run did not fail').toHaveCount(0);
    await expect(page.locator('section > header h1')).toBeVisible();
    await expect(page.locator('section > p[role="status"] .fa-hourglass-half')).toHaveCount(0);

    await checkModules(run);
    await checkFindings(run);
    await checkIntegrity(run);
    await checkSequences(run);
    await checkPerformance(run);
    await checkAudio(run);
    await checkUiContrast(run);
    await checkLayoutStress(run);
    await checkSessionStability(run);
    await snap(page, `${name}-result`);

    // The buttons that lead from a panel to its findings.
    if (run.is !== null && run.findings.length > 0 && run.sample === 'racer-broken' && run.kind === 'folder') {
      await page.locator('section#input-sequence button.btn-secondary').last().click();
      await expect(page.locator('#filter-module')).toHaveValue('input_sequence');
      await expect(page.locator('section[aria-labelledby="findings-title"] ul[aria-busy] > li')).toHaveCount(run.findings.length);
      await snap(page, `${name}-filtered-to-module`);
    }
    if (run.pb != null && run.findings.length > 0 && run.sample === 'perf-broken' && run.kind === 'folder') {
      await page.locator('#performance-budget-show-findings').click();
      await expect(page.locator('#filter-module')).toHaveValue('performance_budget');
      await expect(page.locator('section[aria-labelledby="findings-title"] ul[aria-busy] > li')).toHaveCount(run.findings.length);
      await snap(page, `${name}-filtered-to-module`);
    }
    if (run.ac != null && run.findings.length > 0 && run.sample === 'audio-broken' && run.kind === 'folder') {
      await page.locator('#audio-cues-show-findings').click();
      await expect(page.locator('#filter-module')).toHaveValue('audio_cues');
      await expect(page.locator('section[aria-labelledby="findings-title"] ul[aria-busy] > li')).toHaveCount(run.findings.length);
      await snap(page, `${name}-filtered-to-module`);
    }
    if (run.uc != null && run.findings.length > 0 && run.sample === 'ui-broken' && run.kind === 'folder') {
      await page.locator('#ui-contrast-show-findings').click();
      await expect(page.locator('#filter-module')).toHaveValue('ui_contrast');
      await expect(page.locator('section[aria-labelledby="findings-title"] ul[aria-busy] > li')).toHaveCount(run.findings.length);
      await snap(page, `${name}-filtered-to-module`);
    }
    if (run.ls != null && run.findings.length > 0 && run.sample === 'layout-broken' && run.kind === 'folder') {
      await page.locator('#layout-stress-show-findings').click();
      await expect(page.locator('#filter-module')).toHaveValue('layout_stress');
      await expect(page.locator('section[aria-labelledby="findings-title"] ul[aria-busy] > li')).toHaveCount(run.findings.length);
      await snap(page, `${name}-filtered-to-module`);
    }
    if (run.ss != null && run.findings.length > 0 && run.sample === 'session-broken' && run.kind === 'folder') {
      await page.locator('#session-stability-show-findings').click();
      await expect(page.locator('#filter-module')).toHaveValue('session_stability');
      await expect(page.locator('section[aria-labelledby="findings-title"] ul[aria-busy] > li')).toHaveCount(run.findings.length);
      await snap(page, `${name}-filtered-to-module`);
    }
    // AI is off by default: the AI report is previewed locally and refused, and no call is made.
    if (run.sample === 'starfall-broken' && run.kind === 'folder' && run.modules.length === 1 && run.bi !== null) {
      await checkAiOff(runId, 'build_integrity', name);
    }
    if (run.sample === 'racer-broken' && run.kind === 'folder') await checkAiOff(runId, 'input_sequence', name);
    if (run.sample === 'perf-broken' && run.kind === 'folder') await checkAiOff(runId, 'performance_budget', name);
    if (run.sample === 'audio-broken' && run.kind === 'folder') await checkAiOff(runId, 'audio_cues', name);
    if (run.sample === 'ui-broken' && run.kind === 'folder') await checkAiOff(runId, 'ui_contrast', name);
    if (run.sample === 'layout-broken' && run.kind === 'folder') await checkAiOff(runId, 'layout_stress', name);
    if (run.sample === 'session-broken' && run.kind === 'folder') await checkAiOff(runId, 'session_stability', name);
  });
}

test('90 settings with AI off, and no AI call was made', async () => {
  await page.goto('app://shipcheck/settings');
  await expect(page.locator('h1')).toHaveText(t('en', 'settings.title'));
  await expect(page.locator('#ai-enabled'), 'AI is off').not.toBeChecked();
  await expect(page.locator('#settings-modules-title ~ ul > li'), 'core and every module are listed').toHaveCount(MODULES.length + 1); // core and each module the backend lists (test 02 checked the list)
  await snap(page, 'settings-ai-off');
  const settings = await api('GET', '/settings');
  expect(settings.status).toBe(200);
  expect(settings.json?.ai?.enabled, 'the backend says AI is off').toBe(false);
});

test('91 language switch, every language of the build', async () => {
  await page.goto('app://shipcheck/projects');
  await expect(page.locator('h1')).toHaveText(t('en', 'projects.title'));
  // Every language the build ships (its manifest, not a list here): the page follows the picker and shows that locale file.
  for (const tag of localeTags()) {
    await page.goto('app://shipcheck/projects');
    await chooseLanguage(tag);
    await expect(page.locator('html')).toHaveAttribute('lang', tag);
    await expect(page.locator('h1')).toHaveText(t(tag, 'projects.title'));
    const tagLinks = page.locator('header nav a');
    await expect(tagLinks.nth(0)).toContainText(t(tag, 'nav.projects'));
    await expect(tagLinks.nth(1)).toContainText(t(tag, 'nav.settings'));
    await snap(page, `projects-${tag.toLowerCase()}`);
    await tagLinks.nth(1).click();
    await expect(page.locator('h1')).toHaveText(t(tag, 'settings.title'));
    await chooseLanguage('en'); // the settings page has its own picker; the header's is hidden there
    await expect(page.locator('html')).toHaveAttribute('lang', 'en');
  }
  await page.goto('app://shipcheck/projects');
  await chooseLanguage('pt-BR');
  await expect(page.locator('h1')).toHaveText(t('pt-BR', 'projects.title'));
  const links = page.locator('header nav a');
  await expect(links.nth(0)).toContainText(t('pt-BR', 'nav.projects'));
  await expect(links.nth(1)).toContainText(t('pt-BR', 'nav.settings'));
  expect(t('pt-BR', 'projects.title')).not.toBe(t('en', 'projects.title'));
  await snap(page, 'projects-pt-br');
  await links.nth(1).click();
  await expect(page.locator('h1')).toHaveText(t('pt-BR', 'settings.title'));
  await snap(page, 'settings-pt-br');
  await chooseLanguage('en'); // the settings page has its own picker; the header's is hidden there
  await expect(page.locator('h1')).toHaveText(t('en', 'settings.title'));
  await snap(page, 'settings-back-to-en');
});

test('92 delete the project through the UI', async () => {
  await page.goto('app://shipcheck/projects');
  const item = page.locator('li.card', { hasText: projectName });
  await expect(item).toHaveCount(1);
  await item.locator('button.btn-secondary').click();
  await expect(page.locator('dialog[open]')).toBeVisible();
  await snap(page, 'project-delete-confirm');
  await page.locator('dialog[open] button.btn-primary').click();
  await expect(page.locator('li.card', { hasText: projectName })).toHaveCount(0);
  await snap(page, 'project-deleted');
  const gone = await api('GET', `/projects/${projectId}`);
  expect(gone.status).toBe(404);
  projectId = '';
});

test('99 no console error and no request outside the stack', async () => {
  expect(consoleErrors, 'console errors of the page').toEqual([]);
  expect(failedRequests, 'failed requests').toEqual([]);
  const backend = new URL(config.backend);
  const outside = requests.filter((url) => {
    const parsed = new URL(url);
    if (['data:', 'blob:', 'about:'].includes(parsed.protocol)) return false;
    if (parsed.protocol === 'app:') return parsed.host !== 'shipcheck';
    return !(parsed.protocol === backend.protocol && parsed.host === backend.host);
  });
  expect(outside, 'requests to anything but app://shipcheck and the backend of the stack').toEqual([]);
  expect(requests.some((url) => url.startsWith(config.backend)), 'the page did call the backend').toBe(true);
  console.log(`e2e: ${requests.length} requests, all to app://shipcheck or ${backend.host}; ${ignoredConsole.length} console line(s) were the 404/409 of the AI report (expected); ${screenshots.length} screenshots`);
  expect(plan.length, 'the plan of samples.json (run make samples)').toBeGreaterThan(0);
});

// A failed step leaves its screenshot and the visible text, so the run explains itself.
test.afterEach(async ({}, info) => {
  if (info.status === info.expectedStatus || page === undefined) return;
  await snap(page, `FAILED-${slug(info.title).slice(0, 60)}`).catch(() => undefined);
  const text = await page.locator('body').innerText().catch(() => '');
  console.log(`e2e: FAILED ${info.title}; page ${page.url()}; visible text: ${clean(text).slice(0, 700)}`);
});
