import { TestBed } from '@angular/core/testing';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import en from '../../locales/en.json';
import { type HarnessOptions, startI18n } from '../../testing/harness';
import type { ApiFailure } from '../api/api-result';
import { ERROR_CODES, FINDING_CODES, VIOLATION_CODES } from '../api/generated/api-meta';
import { isolate } from './bidi';
import { CodeMessages } from './code-messages';
import { I18nService } from './i18n.service';
import { MissingArgumentError } from './message';

const warnings = () => vi.spyOn(console, 'warn').mockImplementation(() => undefined);

// Unknown codes log one English warning by design; the tests that look at it ask for the spy themselves.
beforeEach(() => void warnings());
afterEach(() => vi.restoreAllMocks());

/** Params that make every message of a code complete (docs/api.openapi.yaml). */
const ERROR_PARAMS: Record<string, Record<string, unknown>> = {
  'ai.not_available': { reason: 'not_configured' },
  'input.kind_mismatch': { actualKind: 'file' },
  'method.not_allowed': { allowed: ['GET', 'PATCH'] },
  'request.too_large': { max: 1048576 },
  'request.unsupported_media_type': { expected: 'application/json' },
  'validation.failed': {
    violations: [{ field: '/language', code: 'validation.empty', params: {} }],
  },
};
const VIOLATION_PARAMS: Record<string, Record<string, unknown>> = {
  'settings.ai_incomplete': { missing: ['api_key', 'base_url'] },
  'validation.invalid_type': { expected: 'object' },
  'validation.out_of_range': { min: 1, max: 200 },
  'validation.too_long': { max: 2048 },
};

const BACKEND_PARAMS: Record<string, Record<string, unknown>> = {
  'backend.config_invalid': {},
  'backend.contract_mismatch': { status: 500 },
  'backend.crashed': { restarts: 3 },
  'backend.database_failed': {},
  'backend.exited_early': { exitCode: 1, attempts: 2 },
  'backend.not_found': {},
  'backend.port_unavailable': {},
  'backend.start_failed': {},
  'backend.start_timeout': { seconds: 30 },
};

describe.each(['en', 'pt-BR'])('CodeMessages in %s', (tag) => {
  const messages = async (options: HarnessOptions = {}) => {
    await startI18n({ hint: tag, ...options });
    return { codes: TestBed.inject(CodeMessages), i18n: TestBed.inject(I18nService) };
  };

  it('names every type that validation.invalid_type can expect, `array` (moduleIds, 0.4.0) included', async () => {
    const { codes, i18n } = await messages();
    for (const expected of ['string', 'boolean', 'object', 'integer', 'array']) {
      const text = codes.violationText('validation.invalid_type', { expected });
      expect(text, expected).toContain(i18n.format(`values.expected.${expected}`));
    }
  });

  it('has real text for every ErrorCode of the contract, never the fallback', async () => {
    const { codes, i18n } = await messages();
    expect(ERROR_CODES.length).toBeGreaterThan(5);
    for (const code of ERROR_CODES) {
      const text = codes.errorText(code, ERROR_PARAMS[code] ?? {});
      expect(text, code).not.toBe(i18n.format('fallback.error', { code }));
      expect(text, code).not.toMatch(/[{}]/);
      expect(text.length, code).toBeGreaterThan(5);
    }
  });

  it('has real text for every ViolationCode of the contract, never the fallback', async () => {
    const { codes, i18n } = await messages();
    for (const code of VIOLATION_CODES) {
      const text = codes.violationText(code, VIOLATION_PARAMS[code] ?? {});
      expect(text, code).not.toBe(i18n.format('fallback.violation', { code }));
      expect(text, code).not.toMatch(/[{}]/);
    }
  });

  it('renders each of the nine backend-status codes with title and description and their params', async () => {
    const { codes, i18n } = await messages();
    expect(Object.keys(BACKEND_PARAMS)).toHaveLength(9);
    for (const [code, params] of Object.entries(BACKEND_PARAMS)) {
      const text = codes.backendText(code, params);
      const fallback = codes.backendText('backend.unknown_thing', {});
      expect(text.title, code).not.toBe(fallback.title);
      expect(text.description, code).not.toBe(fallback.description);
      expect(text.title + text.description, code).not.toMatch(/[{}]/);
      expect(text.title, code).toBe(
        i18n.format(`backend.${code.slice('backend.'.length)}.title`, params as never),
      );
    }
  });

  it('writes the params into the messages', async () => {
    const { codes } = await messages();
    const crashed = codes.backendText('backend.crashed', { restarts: 3 }).description;
    const exited = codes.backendText('backend.exited_early', {
      exitCode: 7,
      attempts: 1,
    }).description;
    expect(crashed).toContain('3');
    expect(exited).toContain('7');
    expect(codes.errorText('request.too_large', { max: 1048576 })).toContain(
      tag === 'en' ? '1,048,576' : '1.048.576',
    );
  });

  it('shows the fallback with the raw code for an unknown code, and warns once per code', async () => {
    const warn = warnings();
    const { codes, i18n } = await messages();
    const expected = i18n.format('fallback.error', { code: 'something.new' });
    expect(codes.errorText('something.new')).toBe(expected);
    expect(codes.errorText('something.new')).toBe(expected);
    expect(warn).toHaveBeenCalledTimes(1);
    expect(warn).toHaveBeenCalledWith(
      expect.stringContaining('unknown error code "something.new"'),
    );
    expect(codes.violationText('something.new')).toBe(
      i18n.format('fallback.violation', { code: 'something.new' }),
    );
    expect(codes.backendText('backend.unknown_thing')).toEqual({
      title: i18n.format('fallback.backend.title', { code: 'backend.unknown_thing' }),
      description: i18n.format('fallback.backend.description', { code: 'backend.unknown_thing' }),
    });
    expect(codes.findingText('scan.unknown_finding')).toEqual({
      title: i18n.format('fallback.finding.title', { code: 'scan.unknown_finding' }),
      description: i18n.format('fallback.finding.description', { code: 'scan.unknown_finding' }),
    });
  });

  it('never turns a code that is not shaped like one into a key', async () => {
    const warn = warnings();
    const { codes, i18n } = await messages();
    for (const code of [
      '',
      'a',
      'x.y.z.w',
      '../../etc',
      'Resource.Not_Found',
      'resource.not_found ',
    ]) {
      expect(codes.errorText(code)).toBe(i18n.format('fallback.error', { code }));
    }
    expect(codes.backendText('backend.Bad Code').title).toBe(
      i18n.format('fallback.backend.title', { code: 'backend.Bad Code' }),
    );
    expect(codes.backendText('crashed').title).toBe(
      i18n.format('fallback.backend.title', { code: 'crashed' }),
    );
    expect(warn).toHaveBeenCalled();
    const long = 'x'.repeat(200);
    codes.errorText(long);
    expect(warn).toHaveBeenLastCalledWith(expect.stringContaining(`"${'x'.repeat(80)}"`));
  });

  it('fails on a message argument without a value in strict mode', async () => {
    const { codes } = await messages();
    expect(() => codes.errorText('request.too_large', {})).toThrow(MissingArgumentError);
    expect(() => codes.violationText('validation.too_long', {})).toThrow(MissingArgumentError);
    expect(() => codes.backendText('backend.crashed', {})).toThrow(MissingArgumentError);
  });

  it('shows the fallback text for a message argument without a value outside strict mode', async () => {
    const warn = warnings();
    const { codes, i18n } = await messages({ strict: false });
    expect(codes.errorText('request.too_large', {})).toBe(
      i18n.format('fallback.error', { code: 'request.too_large' }),
    );
    expect(codes.violationText('validation.too_long', {})).toBe(
      i18n.format('fallback.violation', { code: 'validation.too_long' }),
    );
    expect(codes.backendText('backend.crashed', {}).title).toBe(
      i18n.format('fallback.backend.title', { code: 'backend.crashed' }),
    );
    expect(warn).toHaveBeenCalledWith(expect.stringContaining('Missing message argument "max"'));
  });
});

/** Params that make every message of a finding code complete (the catalogue of docs/api.md). */
const SKIP_REASONS = [
  'path_traversal',
  'absolute_path',
  'invalid_name',
  'duplicate_name',
  'symlink',
  'special_file',
  'encrypted',
  'unsupported_compression',
  'path_too_long',
  'too_deep',
  'too_large',
  'ratio_exceeded',
  'unreadable',
] as const;
const CAUSES = ['interrupted', 'input_unavailable', 'internal', 'timeout', 'no_space'] as const;
const MANIFEST_PROBLEMS = [
  'syntax',
  'encoding',
  'too_large',
  'too_deep',
  'too_many_items',
  'too_long',
  'duplicate_key',
  'unknown_member',
  'missing_member',
  'wrong_type',
  'invalid_value',
  'invalid_path',
  'duplicate_path',
  'unsupported_version',
  'unreadable',
  'more_problems',
] as const;
const SHA = 'a'.repeat(64);
/** The codes of the module `build_integrity` with params that complete every message (docs/api.md 0.3.0). */
const BUILD_INTEGRITY_CASES: readonly (readonly [string, Record<string, unknown>])[] = [
  ['build_integrity.manifest_missing', {}],
  [
    'build_integrity.manifest_ambiguous',
    { candidates: ['a/shipcheck.manifest.json', 'b/shipcheck.manifest.json'], candidatesTotal: 2 },
  ],
  ...MANIFEST_PROBLEMS.map(
    (manifestProblem) =>
      [
        'build_integrity.manifest_invalid',
        { manifestProblem, manifestPointer: '/files/0' },
      ] as const,
  ),
  ['build_integrity.manifest_invalid', { manifestProblem: 'syntax', manifestPointer: '' }],
  ['build_integrity.file_missing', { fileGroup: 'audio' }],
  [
    'build_integrity.file_size_mismatch',
    { fileGroup: 'default', expectedBytes: 1048576, actualBytes: 1024 },
  ],
  [
    'build_integrity.file_hash_mismatch',
    { fileGroup: 'default', expectedSha256: SHA, actualSha256: 'b'.repeat(64) },
  ],
  ['build_integrity.file_case_mismatch', { fileGroup: 'audio', foundPath: 'Data/Music.OGG' }],
  ...SKIP_REASONS.map(
    (skipReason) => ['build_integrity.file_skipped', { fileGroup: 'audio', skipReason }] as const,
  ),
  ['build_integrity.unexpected_file', {}],
  ['build_integrity.broken_reference', { referenceTarget: 'Data/missing.bin' }],
  ['build_integrity.hash_not_checked', { fileGroup: 'default' }],
  [
    'build_integrity.hashing_limited',
    { limitedBy: 'bytes', maxHashedBytes: 8589934592, notChecked: 12 },
  ],
  [
    'build_integrity.hashing_limited',
    { limitedBy: 'time', maxHashedBytes: 8589934592, notChecked: 1 },
  ],
  ['build_integrity.skip_list_truncated', {}],
];
/** `sequenceProblem` of `input_sequence.sequence_invalid` (docs/api.md 0.4.0). */
const SEQUENCE_PROBLEMS = [
  'syntax',
  'encoding',
  'too_large',
  'too_deep',
  'too_many_items',
  'too_long',
  'duplicate_key',
  'unknown_member',
  'missing_member',
  'wrong_type',
  'invalid_value',
  'duplicate_name',
  'invalid_reference',
  'time_order',
  'unsupported_version',
  'unreadable',
  'more_problems',
] as const;
/** The codes of the module `input_sequence` with params that complete every message (docs/api.md 0.4.0). */
const INPUT_SEQUENCE_CASES: readonly (readonly [string, Record<string, unknown>])[] = [
  ...SEQUENCE_PROBLEMS.map(
    (sequenceProblem) =>
      [
        'input_sequence.sequence_invalid',
        { sequenceProblem, sequencePointer: '/events/12/3' },
      ] as const,
  ),
  ['input_sequence.sequence_invalid', { sequenceProblem: 'unreadable', sequencePointer: '' }],
  ['input_sequence.sequence_empty', {}],
  ['input_sequence.sequences_not_analyzed', { maxSequences: 6, sequencesTotal: 9 }],
  ['input_sequence.sequences_not_analyzed', { maxSequences: 6, sequencesTotal: 1 }],
  [
    'input_sequence.dead_zone_large',
    { deviceId: 'pad', controlName: 'left_x', deadZonePermille: 300, maxDeadZonePermille: 150 },
  ],
  [
    'input_sequence.dead_zone_small',
    { deviceId: 'pad', controlName: 'left_x', leakPermille: 80, restNoisePermille: 50 },
  ],
  [
    'input_sequence.axes_dead_zone_mismatch',
    {
      deviceId: 'pad',
      stickName: 'left',
      xDeadZonePermille: 200,
      yDeadZonePermille: 100,
      maxDeadZoneGapPermille: 50,
    },
  ],
  [
    'input_sequence.axis_asymmetric',
    {
      deviceId: 'pad',
      controlName: 'left_x',
      reachPositivePermille: 1000,
      reachNegativePermille: 700,
      maxAsymmetryPermille: 100,
    },
  ],
  [
    'input_sequence.axes_range_mismatch',
    {
      deviceId: 'pad',
      stickName: 'left',
      xReachPermille: 1000,
      yReachPermille: 700,
      maxAxisGapPermille: 150,
    },
  ],
  [
    'input_sequence.response_slow',
    { deviceId: 'pad', controlName: 'a', responseP95Ms: 180, maxResponseMs: 100 },
  ],
  [
    'input_sequence.input_ignored',
    {
      deviceId: 'pad',
      controlName: 'a',
      onsets: 20,
      unansweredOnsets: 8,
      maxUnansweredPermille: 200,
    },
  ],
];
/** `captureProblem` of `performance_budget.capture_invalid`: the same 17 values as `sequenceProblem` (docs/api.md 0.5.0). */
const PERFORMANCE_BUDGET_CASES: readonly (readonly [string, Record<string, unknown>])[] = [
  ...SEQUENCE_PROBLEMS.map(
    (captureProblem) =>
      [
        'performance_budget.capture_invalid',
        { captureProblem, capturePointer: '/frames/12/3' },
      ] as const,
  ),
  ['performance_budget.capture_invalid', { captureProblem: 'unreadable', capturePointer: '' }],
  ['performance_budget.capture_empty', {}],
  ['performance_budget.captures_not_analyzed', { maxCaptures: 6, capturesTotal: 9 }],
  ['performance_budget.captures_not_analyzed', { maxCaptures: 6, capturesTotal: 1 }],
  ['performance_budget.frames_without_scene', { unscopedFrames: 1 }],
  ['performance_budget.frames_without_scene', { unscopedFrames: 40 }],
  [
    'performance_budget.low_fps_sustained',
    {
      sceneId: 'boss_arena',
      minFps: 45,
      sustainMs: 2000,
      lowFpsRuns: 1,
      longestLowFpsMs: 6320,
      lowestFps: 25,
      firstFrameIndex: 2652,
      startMs: 53340,
    },
  ],
  [
    'performance_budget.frame_spikes',
    {
      sceneId: 'forest',
      spikeMs: 100,
      maxSpikes: 0,
      spikeFrames: 2,
      worstFrameMs: 150,
      firstFrameIndex: 300,
      startMs: 6000,
    },
  ],
  [
    'performance_budget.draw_calls_over',
    {
      sceneId: 'boss_arena',
      maxDrawCalls: 3000,
      drawCallsP95: 3400,
      peakDrawCalls: 3400,
      firstFrameIndex: 2630,
      startMs: 52860,
    },
  ],
  [
    'performance_budget.memory_over',
    {
      sceneId: 'forest',
      maxMemoryBytes: 2147483648,
      peakMemoryBytes: 2800000000,
      firstFrameIndex: 900,
      startMs: 18000,
    },
  ],
  [
    'performance_budget.memory_growth',
    {
      sceneId: 'forest',
      maxGrowthBytesPerMinute: 62914560,
      growthBytesPerMinute: 157286400,
      memoryStartBytes: 633339904,
      memoryEndBytes: 727711744,
      firstFrameIndex: 250,
      startMs: 5000,
    },
  ],
  [
    'performance_budget.capture_gap',
    {
      sceneId: 'boss_arena',
      gaps: 1,
      longestGapMs: 1000,
      firstFrameIndex: 3051,
      startMs: 65280,
    },
  ],
  ['performance_budget.scene_not_captured', { sceneId: 'menu' }],
];
/** `logProblem` of `audio_cues.log_invalid`: the same 17 values, as the param of its own (docs/api.md 0.6.0). */
const AUDIO_CUES_CASES: readonly (readonly [string, Record<string, unknown>])[] = [
  ...SEQUENCE_PROBLEMS.map(
    (logProblem) =>
      ['audio_cues.log_invalid', { logProblem, logPointer: '/audioEvents/3' }] as const,
  ),
  ['audio_cues.log_invalid', { logProblem: 'syntax', logPointer: '' }],
  ['audio_cues.log_empty', {}],
  ['audio_cues.logs_not_analyzed', { maxLogs: 6, logsTotal: 9 }],
  ['audio_cues.logs_not_analyzed', { maxLogs: 6, logsTotal: 7 }],
  ['audio_cues.cue_without_alternative', { cueId: 'low_health_beep', occurrences: 4 }],
  ['audio_cues.cue_without_alternative', { cueId: 'boss_roar', occurrences: 1 }],
  ['audio_cues.cue_without_alternative', { cueId: 'boss_roar', occurrences: 0 }],
  [
    'audio_cues.cue_never_covered',
    {
      cueId: 'timer_expired',
      windowMs: 200,
      occurrences: 1,
      firstOccurrenceIndex: 12,
      firstOccurrenceMs: 55000,
    },
  ],
  [
    'audio_cues.cue_never_covered',
    {
      cueId: 'timer_expired',
      windowMs: 200,
      occurrences: 3,
      firstOccurrenceIndex: 2,
      firstOccurrenceMs: 5000,
    },
  ],
  [
    'audio_cues.cue_sometimes_missed',
    {
      cueId: 'objective_complete',
      windowMs: 200,
      occurrences: 3,
      missed: 1,
      maxUncoveredPermille: 0,
      firstOccurrenceIndex: 9,
      firstOccurrenceMs: 45000,
    },
  ],
  [
    'audio_cues.cue_sometimes_missed',
    {
      cueId: 'objective_complete',
      windowMs: 500,
      occurrences: 20,
      missed: 12,
      maxUncoveredPermille: 100,
      firstOccurrenceIndex: 9,
      firstOccurrenceMs: 45000,
    },
  ],
  [
    'audio_cues.cue_direction_lost',
    {
      cueId: 'enemy_footstep_near',
      windowMs: 200,
      occurrences: 6,
      directionLost: 1,
      maxUncoveredPermille: 0,
      firstOccurrenceIndex: 4,
      firstOccurrenceMs: 20000,
    },
  ],
  [
    'audio_cues.cue_direction_lost',
    {
      cueId: 'enemy_footstep_near',
      windowMs: 200,
      occurrences: 6,
      directionLost: 4,
      maxUncoveredPermille: 0,
      firstOccurrenceIndex: 4,
      firstOccurrenceMs: 20000,
    },
  ],
  ['audio_cues.cue_not_exercised', { cueId: 'boss_roar' }],
];
/** `exportProblem` of `ui_contrast.export_invalid` (docs/api.md 0.7.0): its own 15 values. */
const EXPORT_PROBLEMS = [
  'syntax',
  'encoding',
  'too_large',
  'too_deep',
  'too_many_items',
  'too_long',
  'duplicate_key',
  'unknown_member',
  'missing_member',
  'wrong_type',
  'invalid_value',
  'duplicate_name',
  'unsupported_version',
  'unreadable',
  'more_problems',
] as const;
const UI_CONTRAST_CASES: readonly (readonly [string, Record<string, unknown>])[] = [
  ...EXPORT_PROBLEMS.map(
    (exportProblem) =>
      ['ui_contrast.export_invalid', { exportProblem, exportPointer: '/screens/0/id' }] as const,
  ),
  ['ui_contrast.export_invalid', { exportProblem: 'syntax', exportPointer: '' }],
  ['ui_contrast.export_empty', {}],
  ['ui_contrast.exports_not_analyzed', { maxExports: 4, exportsTotal: 9 }],
  ['ui_contrast.exports_not_analyzed', { maxExports: 4, exportsTotal: 5 }],
  ...(['normal', 'large'] as const).map(
    (sizeClass) =>
      [
        'ui_contrast.text_contrast_low',
        {
          screenId: 'main_menu',
          elementId: 'error_text',
          ratioHundredths: 407,
          requiredHundredths: sizeClass === 'normal' ? 450 : 300,
          sizeClass,
        },
      ] as const,
  ),
  [
    'ui_contrast.component_contrast_low',
    {
      screenId: 'main_menu',
      elementId: 'play_border',
      ratioHundredths: 157,
      requiredHundredths: 300,
    },
  ],
  ...(['protanopia', 'deuteranopia', 'tritanopia'] as const).map(
    (visionMode) =>
      [
        'ui_contrast.cvd_collapse',
        {
          screenId: 'hud',
          elementId: 'danger_label',
          visionMode,
          ratioHundredths: 525,
          simulatedRatioHundredths: 328,
          requiredHundredths: 450,
        },
      ] as const,
  ),
  ['ui_contrast.findings_truncated', { maxFindings: 200, findingsTotal: 431 }],
  ['ui_contrast.findings_truncated', { maxFindings: 200, findingsTotal: 201 }],
];
/** `layoutProblem` of `layout_stress.export_invalid` (docs/api.md 0.8.0): the 15 of `exportProblem` plus one. */
const LAYOUT_PROBLEMS = [...EXPORT_PROBLEMS, 'invalid_reference'] as const;
const VIEWPORT = { screenId: 'hud', viewportWidthPx: 1280, viewportHeightPx: 720 } as const;
const LAYOUT_STRESS_CASES: readonly (readonly [string, Record<string, unknown>])[] = [
  ...LAYOUT_PROBLEMS.map(
    (layoutProblem) =>
      [
        'layout_stress.export_invalid',
        { layoutProblem, layoutPointer: '/layouts/0/screen' },
      ] as const,
  ),
  ['layout_stress.export_invalid', { layoutProblem: 'syntax', layoutPointer: '' }],
  ['layout_stress.export_empty', {}],
  ['layout_stress.exports_not_analyzed', { maxExports: 4, exportsTotal: 9 }],
  ['layout_stress.exports_not_analyzed', { maxExports: 4, exportsTotal: 5 }],
  ['layout_stress.element_offscreen', { ...VIEWPORT, elementId: 'menu_button' }],
  [
    'layout_stress.element_outside_viewport',
    { ...VIEWPORT, elementId: 'use_button', outsideViewportPermille: 125 },
  ],
  [
    'layout_stress.element_outside_safe_area',
    { ...VIEWPORT, elementId: 'health_text', outsideSafeAreaPermille: 500 },
  ],
  ['layout_stress.element_clipped', { ...VIEWPORT, elementId: 'row_7', clippedPermille: 333 }],
  [
    'layout_stress.interactive_overlap',
    { ...VIEWPORT, elementId: 'heal', otherElementId: 'buff', overlapPermille: 400 },
  ],
  [
    'layout_stress.interactive_covered',
    { ...VIEWPORT, elementId: 'shop', coveringElementId: 'dialog' },
  ],
  [
    'layout_stress.target_too_small',
    { ...VIEWPORT, elementId: 'close', widthPx: 20, heightPx: 20, requiredPx: 24 },
  ],
  ['layout_stress.text_overflow', { ...VIEWPORT, elementId: 'title' }],
  ['layout_stress.findings_truncated', { maxFindings: 200, findingsTotal: 431 }],
  ['layout_stress.findings_truncated', { maxFindings: 200, findingsTotal: 201 }],
];
/** `sessionProblem` of `session_stability.log_invalid` (docs/api.md 0.9.0): 16 values, 15 of `exportProblem` plus `time_order`. */
const SESSION_PROBLEMS = [...EXPORT_PROBLEMS, 'time_order'] as const;
const RESOURCE = { resourceId: 'process_memory', resourceKind: 'memory' } as const;
const SESSION_STABILITY_CASES: readonly (readonly [string, Record<string, unknown>])[] = [
  ...SESSION_PROBLEMS.map(
    (sessionProblem) =>
      [
        'session_stability.log_invalid',
        { sessionProblem, sessionPointer: '/resources/0' },
      ] as const,
  ),
  ['session_stability.log_invalid', { sessionProblem: 'syntax', sessionPointer: '' }],
  ['session_stability.log_empty', {}],
  ['session_stability.logs_not_analyzed', { maxSessionLogs: 3, sessionLogsTotal: 9 }],
  ['session_stability.logs_not_analyzed', { maxSessionLogs: 3, sessionLogsTotal: 4 }],
  ...['too_short', 'too_few_samples', 'too_few_bins'].map(
    (notJudgedReason) =>
      [
        'session_stability.resource_not_judged',
        {
          resourceId: 'open_handles',
          notJudgedReason,
          analyzedMs: 600000,
          minAnalyzedMs: 900000,
          windowSamples: 12,
          minSamples: 64,
          binsFilled: 5,
          minBins: 24,
        },
      ] as const,
  ),
  [
    'session_stability.series_gap',
    {
      resourceId: 'open_handles',
      sampleGaps: 2,
      longestSampleGapMs: 90000,
      firstGapMs: 1200000,
      maxGapMs: 60000,
    },
  ],
  [
    'session_stability.series_gap',
    {
      resourceId: 'open_handles',
      sampleGaps: 1,
      longestSampleGapMs: 60001,
      firstGapMs: 600000,
      maxGapMs: 60000,
    },
  ],
  [
    'session_stability.bytes_step_up',
    { ...RESOURCE, stepBytes: 125829120, minStepBytes: 52428800, stepMs: 1800000 },
  ],
  [
    'session_stability.items_step_up',
    { ...RESOURCE, resourceKind: 'handles', stepItems: 400, minStepItems: 100, stepMs: 1800000 },
  ],
  [
    'session_stability.bytes_leak_suspected',
    {
      ...RESOURCE,
      trendBytesPerMinute: 15733657,
      maxTrendBytesPerMinute: 5242880,
      startBytes: 838860800,
      endBytes: 1558183936,
      analyzedMs: 3300000,
    },
  ],
  [
    'session_stability.items_leak_suspected',
    {
      ...RESOURCE,
      resourceKind: 'threads',
      trendItemsPerMinute: 40,
      maxTrendItemsPerMinute: 10,
      startItems: 8,
      endItems: 2200,
      analyzedMs: 3300000,
    },
  ],
];
const FINDING_CASES: readonly (readonly [string, Record<string, unknown>])[] = [
  ...BUILD_INTEGRITY_CASES,
  ...INPUT_SEQUENCE_CASES,
  ...PERFORMANCE_BUDGET_CASES,
  ...AUDIO_CUES_CASES,
  ...UI_CONTRAST_CASES,
  ...LAYOUT_STRESS_CASES,
  ...SESSION_STABILITY_CASES,
  ['core.files_limit_exceeded', { maxFiles: 200000 }],
  ['core.bytes_limit_exceeded', { maxBytes: 21474836480 }],
  ...SKIP_REASONS.map((skipReason) => ['core.entry_skipped', { skipReason }] as const),
  ['core.input_empty', {}],
  ...CAUSES.map((cause) => ['core.run_failed', { cause }] as const),
  ['core.module_failed', { module: 'build_integrity', cause: 'internal' }],
  ['core.module_failed', { module: 'build_integrity', cause: 'timeout' }],
  [
    'core.findings_truncated',
    { findingCode: 'core.entry_skipped', keptPerCode: 1000, dropped: 4210 },
  ],
];

describe.each(['en', 'pt-BR'])('CodeMessages: findings of the core in %s', (tag) => {
  it('has real text for every FindingCode of the contract with every value of its enum params, never the fallback', async () => {
    await startI18n({ hint: tag });
    const codes = TestBed.inject(CodeMessages);
    const i18n = TestBed.inject(I18nService);
    expect(new Set(FINDING_CASES.map(([code]) => code))).toEqual(new Set(FINDING_CODES));
    for (const [code, params] of FINDING_CASES) {
      const text = codes.findingText(code, params);
      const label = `${code} ${JSON.stringify(params)}`;
      expect(text.title, label).not.toBe(i18n.format('fallback.finding.title', { code }));
      expect(text.description, label).not.toBe(
        i18n.format('fallback.finding.description', { code }),
      );
      expect(`${text.title} ${text.description} ${text.remediation ?? ''}`, label).not.toMatch(
        /[{}]/,
      );
      // The remediation is optional (docs/api.md, 0.3.0): the codes that have none are the ones where the
      // description already says what to do or there is nothing to do.
      if (code === 'core.findings_truncated') expect(text.remediation, label).toBeUndefined();
      if (code.startsWith('core.') && code !== 'core.findings_truncated')
        expect(text.remediation, label).toBeDefined();
    }
  });

  it('writes the label of an enum param as words of the sentence, and the numbers with the separators of the language', async () => {
    await startI18n({ hint: tag });
    const codes = TestBed.inject(CodeMessages);
    const i18n = TestBed.inject(I18nService);
    const skipped = codes.findingText('core.entry_skipped', { skipReason: 'symlink' });
    expect(skipped.description).toContain(i18n.format('values.skip_reason.symlink'));
    const failed = codes.findingText('core.run_failed', { cause: 'no_space' });
    expect(failed.description).toContain(i18n.format('values.cause.no_space'));
    const bytes = codes.findingText('core.bytes_limit_exceeded', { maxBytes: 21474836480 });
    expect(bytes.description).toContain(tag === 'en' ? '21,474,836,480' : '21.474.836.480');
  });

  it('puts the params that come from the input in a bidi isolate, and the code of a truncated finding too', async () => {
    await startI18n({ hint: tag });
    const codes = TestBed.inject(CodeMessages);
    const hostile = 'build\u{202E}exe.txt';
    const module = codes.findingText('core.module_failed', { module: hostile, cause: 'internal' });
    expect(module.description).toContain(`\u{2068}${hostile}\u{2069}`);
    const cut = codes.findingText('core.findings_truncated', {
      findingCode: 'core.entry_skipped',
      keptPerCode: 1000,
      dropped: 1,
    });
    expect(cut.description).toContain('\u{2068}core.entry_skipped\u{2069}');
  });

  it('uses the generic text for a code this build does not know, with the code, and never throws', async () => {
    await startI18n({ hint: tag });
    const codes = TestBed.inject(CodeMessages);
    const i18n = TestBed.inject(I18nService);
    expect(codes.findingText('future_module.new_thing', { x: 1 })).toEqual({
      title: i18n.format('fallback.finding.title', { code: 'future_module.new_thing' }),
      description: i18n.format('fallback.finding.description', { code: 'future_module.new_thing' }),
    });
  });
});

describe('CodeMessages findings', () => {
  it('formats title, description and remediation with the finding params', async () => {
    await startI18n({
      locales: {
        en: {
          ...en,
          findings: {
            demo: {
              missing_asset: {
                description:
                  'Referenced in {paths} ({pathsCount, plural, one {# place} other {# places}}).',
                remediation: 'Add {path} to the build.',
                title: 'Missing {path}',
              },
              plain: { description: 'Nothing to add.', title: 'Plain' },
            },
          },
        },
      },
    });
    const codes = TestBed.inject(CodeMessages);
    // The strings of a finding come from the analyzed input: each one is in a bidi isolate (docs/api.md).
    expect(codes.findingText('demo.missing_asset', { path: 'a.png', paths: ['x', 'y'] })).toEqual({
      title: `Missing ${isolate('a.png')}`,
      description: `Referenced in ${isolate('x')} and ${isolate('y')} (2 places).`,
      remediation: `Add ${isolate('a.png')} to the build.`,
    });
    expect(codes.findingText('demo.plain')).toEqual({
      title: 'Plain',
      description: 'Nothing to add.',
    });
  });

  it('falls back when a finding message lacks an argument outside strict mode, and throws in strict mode', async () => {
    const locales = {
      en: {
        ...en,
        findings: { demo: { needs: { description: 'About {path}.', title: 'Needs {path}' } } },
      },
    };
    await startI18n({ strict: false, locales });
    vi.spyOn(console, 'warn').mockImplementation(() => undefined);
    const lenient = TestBed.inject(CodeMessages);
    expect(lenient.findingText('demo.needs').title).toBe(
      TestBed.inject(I18nService).format('fallback.finding.title', { code: 'demo.needs' }),
    );
    TestBed.resetTestingModule();
    await startI18n({ locales });
    expect(() => TestBed.inject(CodeMessages).findingText('demo.needs')).toThrow(
      MissingArgumentError,
    );
  });
});

describe('CodeMessages failures', () => {
  const api = (code: string, params: Record<string, unknown> = {}): ApiFailure => ({
    source: 'api',
    status: 400,
    code,
    params,
  });

  it('turns client failures into client_errors texts, in both languages', async () => {
    await startI18n();
    const codes = TestBed.inject(CodeMessages);
    expect(codes.clientErrorText('no_response')).toBe(en.client_errors.no_response);
    expect(codes.clientErrorText('timeout')).toBe(en.client_errors.timeout);
    expect(codes.clientErrorText('unreadable_response')).toBe(en.client_errors.unreadable_response);
    expect(codes.failureText({ source: 'client', code: 'timeout' })).toBe(en.client_errors.timeout);
    expect(codes.desktopIncompatibleText()).toEqual({
      title: en.client_errors.desktop_incompatible.title,
      description: en.client_errors.desktop_incompatible.description,
    });
    expect(codes.localeLoadFailedText('Português (Brasil)')).toBe(
      'The language files for Português (Brasil) could not be loaded. The language was not changed.',
    );
  });

  it('turns an API failure into the text of its code', async () => {
    await startI18n();
    const codes = TestBed.inject(CodeMessages);
    expect(codes.failureText(api('resource.not_found'))).toBe(en.errors.resource.not_found);
    expect(codes.failureText(api('request.too_large', { max: 10 }))).toBe(
      'The request is larger than the limit of 10 bytes.',
    );
  });

  it('gives the text of each violation of validation.failed, never the JSON Pointer', async () => {
    await startI18n();
    const codes = TestBed.inject(CodeMessages);
    const failure = api('validation.failed', {
      violations: [
        { field: '/ai/baseUrl', code: 'validation.invalid_url', params: {} },
        { field: '/ai/model', code: 'validation.too_long', params: { max: 200 } },
        { field: '/x', code: 'validation.brand_new', params: {} },
        { code: 'validation.empty' },
      ],
    });
    const texts = codes.violationTexts(failure);
    expect(texts.map((entry) => entry.field)).toEqual(['/ai/baseUrl', '/ai/model', '/x']);
    expect(texts[0]?.text).toBe(en.violations.validation.invalid_url);
    expect(texts[1]?.text).toBe('Use at most 200 characters.');
    expect(texts[2]?.text).toBe('This value is not valid (code: validation.brand_new).');
    expect(texts.map((entry) => entry.text).join(' ')).not.toContain('/ai');
    expect(codes.violationTexts({ source: 'client', code: 'timeout' })).toEqual([]);
  });
});

describe.each(['en', 'pt-BR'])(
  'CodeMessages: AI refusals and chooser rejections (F3) in %s',
  (tag) => {
    it('writes ai.not_available with the reason as words, for both reasons', async () => {
      await startI18n({ hint: tag });
      const codes = TestBed.inject(CodeMessages);
      const i18n = TestBed.inject(I18nService);
      for (const reason of ['disabled', 'not_configured']) {
        const failure: ApiFailure = {
          source: 'api',
          status: 409,
          code: 'ai.not_available',
          params: { reason },
        };
        const shown = codes.failureText(failure);
        expect(shown).toContain(i18n.format(`values.reason.${reason}`));
        expect(shown).not.toMatch(/[{}]/);
      }
    });

    it('writes the other new errors of the contract', async () => {
      await startI18n({ hint: tag });
      const codes = TestBed.inject(CodeMessages);
      const i18n = TestBed.inject(I18nService);
      for (const code of [
        'module_run.not_found',
        'module_run.in_progress',
        'ai_report.not_found',
        'ai_report.in_progress',
      ]) {
        const shown = codes.failureText({ source: 'api', status: 409, code, params: {} });
        expect(shown, code).toBe(i18n.format(`errors.${code}`));
      }
    });

    it('writes the three rejections of a system chooser', async () => {
      await startI18n({ hint: tag });
      const codes = TestBed.inject(CodeMessages);
      const i18n = TestBed.inject(I18nService);
      expect(codes.desktopPickText('desktop.busy')).toBe(i18n.format('client_errors.desktop_busy'));
      expect(codes.desktopPickText('desktop.not_applicable')).toBe(
        i18n.format('client_errors.desktop_not_applicable'),
      );
      expect(codes.desktopPickText('desktop.dialog_failed')).toBe(
        i18n.format('client_errors.desktop_dialog_failed'),
      );
    });
  },
);

describe.each(['en', 'pt-BR'])(
  'CodeMessages: sentences of Build Integrity (F3 review) in %s',
  (tag) => {
    const bytes = tag === 'en' ? '8,589,934,592' : '8.589.934.592';

    it('prints the byte budget only when the bytes stopped the hashing', async () => {
      await startI18n({ hint: tag });
      const codes = TestBed.inject(CodeMessages);
      const base = { maxHashedBytes: 8589934592, notChecked: 3 };
      expect(
        codes.findingText('build_integrity.hashing_limited', { ...base, limitedBy: 'bytes' })
          .description,
      ).toContain(bytes);
      const byTime = codes.findingText('build_integrity.hashing_limited', {
        ...base,
        limitedBy: 'time',
      });
      expect(byTime.description).not.toContain(bytes);
      expect(byTime.description).not.toMatch(/bytes|byte/);
    });

    it('never ends the sentence of an invalid manifest with an empty position', async () => {
      await startI18n({ hint: tag });
      const codes = TestBed.inject(CodeMessages);
      const i18n = TestBed.inject(I18nService);
      const whole = codes.findingText('build_integrity.manifest_invalid', {
        manifestProblem: 'syntax',
        manifestPointer: '',
      });
      expect(whole.description).toContain(i18n.format('integrity.pointer_root'));
      expect(whole.description).not.toMatch(/[:] *$/);
      const at = codes.findingText('build_integrity.manifest_invalid', {
        manifestProblem: 'syntax',
        manifestPointer: '/files/0',
      });
      expect(at.description).toContain('/files/0');
      expect(at.description).not.toContain(i18n.format('integrity.pointer_root'));
    });

    it('never ends the sentence of an invalid recording with an empty position, and writes the problem and the units as words', async () => {
      await startI18n({ hint: tag });
      const codes = TestBed.inject(CodeMessages);
      const i18n = TestBed.inject(I18nService);
      const whole = codes.findingText('input_sequence.sequence_invalid', {
        sequenceProblem: 'unreadable',
        sequencePointer: '',
      });
      expect(whole.description).toContain(i18n.format('input_sequence.pointer_root'));
      expect(whole.description).toContain(i18n.format('values.sequence_problem.unreadable'));
      expect(whole.description).not.toMatch(/[:] *$/);
      const at = codes.findingText('input_sequence.sequence_invalid', {
        sequenceProblem: 'time_order',
        sequencePointer: '/events/12/3',
      });
      expect(at.description).toContain('/events/12/3');
      expect(at.description).not.toContain(i18n.format('input_sequence.pointer_root'));
    });

    it('never ends the sentence of an invalid audio cue log with an empty position, and writes the problem as words', async () => {
      await startI18n({ hint: tag });
      const codes = TestBed.inject(CodeMessages);
      const i18n = TestBed.inject(I18nService);
      const whole = codes.findingText('audio_cues.log_invalid', {
        logProblem: 'unreadable',
        logPointer: '',
      });
      expect(whole.description).toContain(i18n.format('audio_cues.pointer_root'));
      expect(whole.description).toContain(i18n.format('values.log_problem.unreadable'));
      expect(whole.description).not.toMatch(/[:] *$/);
      const at = codes.findingText('audio_cues.log_invalid', {
        logProblem: 'time_order',
        logPointer: '/audioEvents/12/0',
      });
      expect(at.description).toContain('/audioEvents/12/0');
      expect(at.description).not.toContain(i18n.format('audio_cues.pointer_root'));
    });

    it('never ends the sentence of an invalid UI export with an empty position, and writes the problem as words', async () => {
      await startI18n({ hint: tag });
      const codes = TestBed.inject(CodeMessages);
      const i18n = TestBed.inject(I18nService);
      const whole = codes.findingText('ui_contrast.export_invalid', {
        exportProblem: 'unreadable',
        exportPointer: '',
      });
      expect(whole.description).toContain(i18n.format('ui_contrast.pointer_root'));
      expect(whole.description).toContain(i18n.format('values.export_problem.unreadable'));
      const at = codes.findingText('ui_contrast.export_invalid', {
        exportProblem: 'wrong_type',
        exportPointer: '/screens/2/elements/0',
      });
      expect(at.description).toContain('/screens/2/elements/0');
      expect(at.description).not.toContain(i18n.format('ui_contrast.pointer_root'));
    });

    it('shows a ratio of UI Contrast as the integer of the API divided by 100, never the hundredths, with the label of the size class and the vision mode', async () => {
      await startI18n({ hint: tag });
      const codes = TestBed.inject(CodeMessages);
      const i18n = TestBed.inject(I18nService);
      const low = codes.findingText('ui_contrast.text_contrast_low', {
        screenId: 'menu',
        elementId: 'title',
        ratioHundredths: 407,
        requiredHundredths: 450,
        sizeClass: 'normal',
      });
      const number = (value: number): string => new Intl.NumberFormat(tag).format(value);
      expect(low.description).toContain(number(4.07));
      expect(low.description).toContain(number(4.5));
      expect(low.description).not.toContain('407');
      expect(low.description).toContain(i18n.format('values.size_class.normal'));
      const cvd = codes.findingText('ui_contrast.cvd_collapse', {
        screenId: 'hud',
        elementId: 'danger_label',
        visionMode: 'protanopia',
        ratioHundredths: 525,
        simulatedRatioHundredths: 328,
        requiredHundredths: 450,
      });
      expect(cvd.description).toContain(number(5.25));
      expect(cvd.description).toContain(number(3.28));
      expect(cvd.description).toContain(i18n.format('values.vision_mode.protanopia'));
    });

    it('never ends the sentence of an invalid layout export with an empty position, and writes the problem as words', async () => {
      await startI18n({ hint: tag });
      const codes = TestBed.inject(CodeMessages);
      const i18n = TestBed.inject(I18nService);
      const whole = codes.findingText('layout_stress.export_invalid', {
        layoutProblem: 'unreadable',
        layoutPointer: '',
      });
      expect(whole.description).toContain(i18n.format('layout_stress.pointer_root'));
      expect(whole.description).toContain(i18n.format('values.layout_problem.unreadable'));
      const at = codes.findingText('layout_stress.export_invalid', {
        layoutProblem: 'invalid_reference',
        layoutPointer: '/layouts/0/elements/3/parent',
      });
      expect(at.description).toContain('/layouts/0/elements/3/parent');
      expect(at.description).toContain(i18n.format('values.layout_problem.invalid_reference'));
      expect(at.description).not.toContain(i18n.format('layout_stress.pointer_root'));
    });

    it('never ends the sentence of an invalid session log with an empty position, and writes the problem as words', async () => {
      await startI18n({ hint: tag });
      const codes = TestBed.inject(CodeMessages);
      const i18n = TestBed.inject(I18nService);
      const whole = codes.findingText('session_stability.log_invalid', {
        sessionProblem: 'time_order',
        sessionPointer: '',
      });
      expect(whole.description).toContain(i18n.format('session_stability.pointer_root'));
      expect(whole.description).toContain(i18n.format('values.session_problem.time_order'));
      const at = codes.findingText('session_stability.log_invalid', {
        sessionProblem: 'wrong_type',
        sessionPointer: '/resources/2/unit',
      });
      expect(at.description).toContain('/resources/2/unit');
      expect(at.description).not.toContain(i18n.format('session_stability.pointer_root'));
    });

    it('shows a time of Session Stability as minutes, the milliseconds of the API divided by 60000, and the sizes as they are', async () => {
      await startI18n({ hint: tag });
      const codes = TestBed.inject(CodeMessages);
      const number = (value: number): string => new Intl.NumberFormat(tag).format(value);
      const leak = codes.findingText('session_stability.bytes_leak_suspected', {
        ...RESOURCE,
        trendBytesPerMinute: 15733657,
        maxTrendBytesPerMinute: 5242880,
        startBytes: 838860800,
        endBytes: 1558183936,
        analyzedMs: 3300000,
      });
      expect(leak.description).toContain(number(55));
      expect(leak.description).not.toContain(number(3300000));
      expect(leak.description).toContain(number(15733657));
      const gap = codes.findingText('session_stability.series_gap', {
        resourceId: 'open_handles',
        sampleGaps: 1,
        longestSampleGapMs: 90000,
        firstGapMs: 1250000,
        maxGapMs: 60000,
      });
      expect(gap.description).toContain(number(1.5));
      expect(gap.description).toContain(number(20.83));
    });

    it('writes one minute with the singular of the language (the limit of a gap is always one minute)', async () => {
      await startI18n({ hint: tag });
      const codes = TestBed.inject(CodeMessages);
      const gap = codes.findingText('session_stability.series_gap', {
        resourceId: 'open_handles',
        sampleGaps: 1,
        longestSampleGapMs: 60001,
        firstGapMs: 600000,
        maxGapMs: 60000,
      });
      const singular = { en: '1 minute ', 'pt-BR': '1 minuto ' }[tag];
      const plural = { en: '1 minutes', 'pt-BR': '1 minutos' }[tag];
      expect(gap.description).toContain(singular);
      expect(gap.description).not.toContain(plural);
      expect(gap.description).toContain(
        '10 minutes'.replace('minutes', tag === 'en' ? 'minutes' : 'minutos'),
      );
    });

    it('shows a part of Layout Stress as the permille of the API divided by 10, a percentage with one decimal, and the pixels as they are', async () => {
      await startI18n({ hint: tag });
      const codes = TestBed.inject(CodeMessages);
      const number = (value: number): string => new Intl.NumberFormat(tag).format(value);
      const outside = codes.findingText('layout_stress.element_outside_viewport', {
        ...VIEWPORT,
        elementId: 'use_button',
        outsideViewportPermille: 125,
      });
      expect(outside.description).toContain(`${number(12.5)}%`);
      expect(outside.description).not.toContain('125');
      expect(outside.description).toContain(number(1280));
      const whole = codes.findingText('layout_stress.element_clipped', {
        ...VIEWPORT,
        elementId: 'row_7',
        clippedPermille: 1000,
      });
      expect(whole.description).toContain(`${number(100)}%`);
      const small = codes.findingText('layout_stress.target_too_small', {
        ...VIEWPORT,
        elementId: 'close',
        widthPx: 20,
        heightPx: 18,
        requiredPx: 24,
      });
      expect(small.description).toContain('20');
      expect(small.description).toContain('18');
      expect(small.description).toContain('24');
    });

    it('writes the first occurrence and its time in a finding of an essential cue, and isolates the cue id', async () => {
      await startI18n({ hint: tag });
      const text = TestBed.inject(CodeMessages).findingText('audio_cues.cue_never_covered', {
        cueId: 'boss_roar',
        windowMs: 200,
        occurrences: 3,
        firstOccurrenceIndex: 2,
        firstOccurrenceMs: 5000,
      });
      expect(text.description).toContain('⁨boss_roar⁩');
      expect(text.description).toContain(tag === 'en' ? '5,000' : '5.000');
      expect(text.description).toContain('200');
    });

    it('isolates the device and control names of a finding, which come from the recording, in the sentence', async () => {
      await startI18n({ hint: tag });
      const codes = TestBed.inject(CodeMessages);
      const text = codes.findingText('input_sequence.dead_zone_large', {
        deviceId: 'pad',
        controlName: 'left_x',
        deadZonePermille: 1200,
        maxDeadZonePermille: 150,
      });
      expect(text.description).toContain('⁨left_x⁩');
      expect(text.description).toContain('⁨pad⁩');
      expect(text.description).toContain(tag === 'en' ? '1,200' : '1.200');
    });
  },
);
