import { TestBed } from '@angular/core/testing';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import en from '../../locales/en.json';
import { type HarnessOptions, startI18n } from '../../testing/harness';
import type { ApiFailure } from '../api/api-result';
import { ERROR_CODES, VIOLATION_CODES } from '../api/generated/api-meta';
import { CodeMessages } from './code-messages';
import { I18nService } from './i18n.service';
import { MissingArgumentError } from './message';

const warnings = () => vi.spyOn(console, 'warn').mockImplementation(() => undefined);

// Unknown codes log one English warning by design; the tests that look at it ask for the spy themselves.
beforeEach(() => void warnings());
afterEach(() => vi.restoreAllMocks());

/** Params that make every message of a code complete (docs/api.openapi.yaml). */
const ERROR_PARAMS: Record<string, Record<string, unknown>> = {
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

// No FindingCode exists in docs/api.openapi.yaml yet (B3 adds it): these tests give `en` finding keys of their own.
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
    expect(codes.findingText('demo.missing_asset', { path: 'a.png', paths: ['x', 'y'] })).toEqual({
      title: 'Missing a.png',
      description: 'Referenced in x and y (2 places).',
      remediation: 'Add a.png to the build.',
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
