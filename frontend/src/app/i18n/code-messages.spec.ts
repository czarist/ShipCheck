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
const FINDING_CASES: readonly (readonly [string, Record<string, unknown>])[] = [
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
      // Only core.findings_truncated has no remediation (docs/api.md).
      expect(text.remediation === undefined, label).toBe(code === 'core.findings_truncated');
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
