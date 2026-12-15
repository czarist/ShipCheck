import * as fs from 'node:fs';
import * as os from 'node:os';
import * as path from 'node:path';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { LOG_FILES, LOG_LINE_MAX, LOG_MAX_BYTES } from '../../src/main/constants';
import {
  createLogger,
  describeError,
  parseLogLevel,
  stripUrl,
} from '../../src/main/log/logger';
import {
  REDACTED,
  TRUNCATION_MARKER,
  redact,
  sanitizeLine,
  truncateLine,
} from '../../src/main/log/redact';
import { RotatingLogFile, type LogSink } from '../../src/main/log/rotating-file';

const TOKEN = 'A1b2C3d4E5f6G7h8I9j0K1l2M3n4O5p6Q7r8S9t0U1v'; // 43 characters, the shape of a session token

let dir: string;
beforeEach(() => {
  dir = fs.mkdtempSync(path.join(os.tmpdir(), 'shipcheck-log-'));
});
afterEach(() => {
  fs.rmSync(dir, { recursive: true, force: true });
});

describe('redaction (section 9)', () => {
  it('replaces the exact token', () => {
    expect(redact(`token is ${TOKEN}, again ${TOKEN}`, [TOKEN])).toBe(
      `token is ${REDACTED}, again ${REDACTED}`,
    );
  });

  it('replaces Bearer credentials of any value and case', () => {
    expect(redact('Authorization: Bearer abc.def-123 next')).toBe(`Authorization: Bearer ${REDACTED} next`);
    expect(redact('authorization: bearer lowercase')).toBe(`authorization: Bearer ${REDACTED}`);
  });

  it('replaces SHIPCHECK_SESSION_TOKEN assignments of any value', () => {
    expect(redact('env SHIPCHECK_SESSION_TOKEN=whatever-value other=1')).toBe(
      `env SHIPCHECK_SESSION_TOKEN=${REDACTED} other=1`,
    );
    expect(redact('SHIPCHECK_SESSION_TOKEN="quoted"')).toBe(`SHIPCHECK_SESSION_TOKEN=${REDACTED}`);
  });

  it('ignores empty secrets and leaves clean lines alone', () => {
    expect(redact('nothing to hide', ['', 'absent'])).toBe('nothing to hide');
  });

  it('does not treat a word that merely ends in Bearer as a credential', () => {
    expect(redact('xBearer abc')).toBe('xBearer abc');
  });

  it('truncates with a marker and never splits a surrogate pair', () => {
    expect(truncateLine('short', 10)).toBe('short');
    expect(truncateLine('abcdefghij', 5)).toBe(`abcde${TRUNCATION_MARKER}`);
    const emoji = '\u{1F600}'; // two UTF-16 code units
    expect(truncateLine(`ab${emoji}cd`, 3)).toBe(`ab${TRUNCATION_MARKER}`);
  });

  it('redacts before truncating, so a cut never leaves a fragment of the token', () => {
    // The token straddles the cut: cutting first would leave 20 characters of it in the line.
    const line = `${'x'.repeat(LOG_LINE_MAX - 20)}${TOKEN}${'y'.repeat(50)}`;
    const out = sanitizeLine(line, [TOKEN]);
    expect(out).not.toContain(TOKEN.slice(0, 12));
    expect(out).toContain(REDACTED);
    expect(out.endsWith(TRUNCATION_MARKER) || out.length <= LOG_LINE_MAX).toBe(true);
  });

  it('applies the default line limit', () => {
    const out = sanitizeLine('z'.repeat(LOG_LINE_MAX + 100));
    expect(out).toBe(`${'z'.repeat(LOG_LINE_MAX)}${TRUNCATION_MARKER}`);
  });
});

describe('RotatingLogFile (rotation by size)', () => {
  it('appends and creates the folder', () => {
    const file = path.join(dir, 'nested', 'desktop.log');
    const log = new RotatingLogFile(file, 100, 3);
    log.append('one\n');
    log.append('two\n');
    expect(fs.readFileSync(file, 'utf8')).toBe('one\ntwo\n');
  });

  it('rotates at the limit and keeps the configured number of files', () => {
    const file = path.join(dir, 'desktop.log');
    const log = new RotatingLogFile(file, 10, 3);
    log.append('aaaaaaaa\n'); // 9 bytes
    log.append('bbbbbbbb\n'); // would pass 10: rotate first
    log.append('cccccccc\n');
    log.append('dddddddd\n');
    expect(fs.readFileSync(file, 'utf8')).toBe('dddddddd\n');
    expect(fs.readFileSync(`${file}.1`, 'utf8')).toBe('cccccccc\n');
    expect(fs.readFileSync(`${file}.2`, 'utf8')).toBe('bbbbbbbb\n');
    expect(fs.existsSync(`${file}.3`)).toBe(false);
    expect(log.names()).toEqual([file, `${file}.1`, `${file}.2`]);
  });

  it('rotates at application start when the file is already over the limit', () => {
    const file = path.join(dir, 'desktop.log');
    fs.writeFileSync(file, 'x'.repeat(50));
    const log = new RotatingLogFile(file, 20, 3);
    expect(fs.existsSync(file)).toBe(false);
    expect(fs.readFileSync(`${file}.1`, 'utf8')).toBe('x'.repeat(50));
    log.append('fresh\n');
    expect(fs.readFileSync(file, 'utf8')).toBe('fresh\n');
  });

  it('continues an existing file under the limit', () => {
    const file = path.join(dir, 'desktop.log');
    fs.writeFileSync(file, 'old\n');
    const log = new RotatingLogFile(file, 100, 3);
    log.append('new\n');
    expect(fs.readFileSync(file, 'utf8')).toBe('old\nnew\n');
  });

  it('uses the documented defaults', () => {
    expect(LOG_MAX_BYTES).toBe(5242880);
    expect(LOG_FILES).toBe(3);
    const log = new RotatingLogFile(path.join(dir, 'd.log'));
    expect(log.names()).toHaveLength(LOG_FILES);
  });
});

describe('logger', () => {
  const fixedNow = () => new Date('2026-12-15T10:20:30.456Z');

  function memorySink(): LogSink & { lines: string[] } {
    const lines: string[] = [];
    return { lines, append: (text: string) => void lines.push(text) };
  }

  it('writes `<ISO-8601 UTC> <LEVEL> <component> <message> key=value`', () => {
    const sink = memorySink();
    createLogger({ sink, now: fixedNow }).info('main', 'start', {
      version: '0.1.0.0',
      mode: 'none',
      note: 'has spaces',
      count: 3,
      flag: true,
      missing: undefined,
      empty: '',
      nothing: null,
    });
    expect(sink.lines).toEqual([
      '2026-12-15T10:20:30.456Z INFO main start version=0.1.0.0 mode=none note="has spaces" count=3 flag=true empty="" nothing=null\n',
    ]);
  });

  it('filters by level and defaults to info', () => {
    const sink = memorySink();
    const log = createLogger({ sink, now: fixedNow });
    log.debug('main', 'hidden');
    log.info('main', 'shown');
    log.warn('main', 'shown');
    log.error('main', 'shown');
    expect(sink.lines).toHaveLength(3);

    const debugSink = memorySink();
    createLogger({ sink: debugSink, level: 'debug', now: fixedNow }).debug('protocol', 'now visible');
    expect(debugSink.lines).toHaveLength(1);

    const errorSink = memorySink();
    const errorOnly = createLogger({ sink: errorSink, level: 'error', now: fixedNow });
    errorOnly.warn('main', 'hidden');
    errorOnly.error('main', 'shown');
    expect(errorSink.lines).toHaveLength(1);
  });

  it('parses SHIPCHECK_DESKTOP_LOG_LEVEL', () => {
    expect(parseLogLevel('error')).toBe('error');
    expect(parseLogLevel('warn')).toBe('warn');
    expect(parseLogLevel('info')).toBe('info');
    expect(parseLogLevel('debug')).toBe('debug');
    expect(parseLogLevel('verbose')).toBe('info');
    expect(parseLogLevel(undefined)).toBe('info');
  });

  it('keeps one event on one line', () => {
    const sink = memorySink();
    createLogger({ sink, now: fixedNow }).info('main', 'two\nlines\r\nhere', { field: 'a\nb' });
    expect(sink.lines).toHaveLength(1);
    expect(sink.lines[0]?.match(/\n/g)).toHaveLength(1);
    expect(sink.lines[0]).toContain('two\\nlines\\r\\nhere');
    expect(sink.lines[0]).toContain('field="a\\nb"');
  });

  it('redacts the registered token and Bearer values before writing', () => {
    const sink = memorySink();
    const log = createLogger({ sink, now: fixedNow });
    log.addSecret(TOKEN);
    log.addSecret('');
    log.info('supervisor', `token ${TOKEN}`, { header: `Bearer ${TOKEN}` });
    expect(sink.lines[0]).not.toContain(TOKEN);
    expect(sink.lines[0]).toContain(REDACTED);
  });

  it('mirrors to the console function when given one', () => {
    const sink = memorySink();
    const mirror = vi.fn();
    createLogger({ sink, mirror, now: fixedNow }).warn('main', 'mirrored');
    expect(mirror).toHaveBeenCalledWith('2026-12-15T10:20:30.456Z WARN main mirrored');
  });

  it('never throws when the sink fails, and says so once on stderr', () => {
    const write = vi.spyOn(process.stderr, 'write').mockImplementation(() => true);
    const log = createLogger({
      sink: {
        append: () => {
          throw new Error('disk full');
        },
      },
      now: fixedNow,
    });
    expect(() => log.info('main', 'one')).not.toThrow();
    expect(() => log.info('main', 'two')).not.toThrow();
    expect(write).toHaveBeenCalledTimes(1);
  });

  it('truncates long lines after redaction', () => {
    const sink = memorySink();
    createLogger({ sink, maxLineChars: 40, now: fixedNow }).info('main', 'x'.repeat(100));
    expect(sink.lines[0]).toContain(TRUNCATION_MARKER);
  });

  it('strips query strings and fragments from URLs', () => {
    expect(stripUrl('https://example.com/a?token=secret#frag')).toBe('https://example.com/a');
    expect(stripUrl('app://shipcheck/index.html#x')).toBe('app://shipcheck/index.html');
    expect(stripUrl('app://shipcheck/plain')).toBe('app://shipcheck/plain');
  });

  it('describes errors with a stack and other values as text', () => {
    expect(describeError(new Error('boom'))).toContain('boom');
    const stackless = new Error('no stack');
    stackless.stack = undefined;
    expect(describeError(stackless)).toBe('Error: no stack');
    expect(describeError('plain')).toBe('plain');
  });
});
