import { describe, expect, it } from 'vitest';
import { BackendLog, PENDING_LIMIT, PENDING_TAIL } from '../../src/main/backend/backend-log';
import { LOG_LINE_MAX } from '../../src/main/constants';
import { REDACTED, safeCut, TRUNCATION_MARKER } from '../../src/main/log/redact';

const TOKEN = 'k7Qp-ZxW0_aBcDeFgHiJkLmNoPqRsTuVwXyZ012345'; // 43 characters
const NOW = new Date('2026-12-15T10:20:30.456Z');

function makeLog(options: ConstructorParameters<typeof BackendLog>[1] = {}) {
  const written: string[] = [];
  const log = new BackendLog({ append: (text) => written.push(text) }, { now: () => NOW, ...options });
  log.addSecret(TOKEN);
  return { log, written, text: () => written.join('') };
}

describe('backend.log lines (section 9)', () => {
  it('prefixes each line with the arrival timestamp and its stream, in arrival order', () => {
    const { log, written } = makeLog();
    log.write('stdout', 'one\n');
    log.write('stderr', 'two\n');
    log.write('stdout', 'three\n');
    expect(written).toEqual([
      '2026-12-15T10:20:30.456Z stdout one\n',
      '2026-12-15T10:20:30.456Z stderr two\n',
      '2026-12-15T10:20:30.456Z stdout three\n',
    ]);
  });

  it('joins a line split over chunks and splits a chunk with several lines', () => {
    const { log, written } = makeLog();
    log.write('stdout', 'par');
    log.write('stdout', 'tial\nsecond\nthi');
    log.write('stdout', 'rd\n');
    expect(written.map((line) => line.slice(25))).toEqual(['stdout partial\n', 'stdout second\n', 'stdout third\n']);
  });

  it('keeps the two streams apart: an unfinished stdout line does not swallow stderr', () => {
    const { log, written } = makeLog();
    log.write('stdout', 'half ');
    log.write('stderr', 'whole\n');
    log.write('stdout', 'line\n');
    expect(written.map((line) => line.slice(25))).toEqual(['stderr whole\n', 'stdout half line\n']);
  });

  it('accepts CRLF, drops empty lines and decodes UTF-8 split across chunks', () => {
    const { log, written } = makeLog();
    const bytes = Buffer.from('héllo ✓\r\n\r\nnext\n');
    log.write('stdout', bytes.subarray(0, 2)); // h + the first byte of é
    log.write('stdout', bytes.subarray(2, 11));
    log.write('stdout', bytes.subarray(11));
    expect(written.map((line) => line.slice(25))).toEqual(['stdout héllo ✓\n', 'stdout next\n']);
  });

  it('flush emits the unfinished line of each stream, once', () => {
    const { log, written } = makeLog();
    log.write('stdout', 'no newline');
    log.write('stderr', 'nor this');
    log.flush();
    log.flush();
    expect(written.map((line) => line.slice(25))).toEqual(['stdout no newline\n', 'stderr nor this\n']);
  });
});

describe('redaction before truncation (CP13, CP20)', () => {
  it('redacts the exact token, a bearer header and the environment assignment', () => {
    const { log, text } = makeLog();
    log.write('stdout', `starting with token ${TOKEN}\n`);
    log.write('stderr', `Authorization: Bearer ${TOKEN}\n`);
    log.write('stdout', `SHIPCHECK_SESSION_TOKEN=${TOKEN}\n`);
    log.write('stdout', 'Bearer anything-at-all\n');
    expect(text()).not.toContain(TOKEN);
    expect(text()).toContain(`token ${REDACTED}`);
    expect(text()).toContain(`Bearer ${REDACTED}`);
    expect(text()).toContain(`SHIPCHECK_SESSION_TOKEN=${REDACTED}`);
    expect(text()).not.toContain('anything-at-all');
  });

  it('redacts a token that arrives in two chunks, because lines are redacted whole', () => {
    const { log, text } = makeLog();
    log.write('stdout', `no newline after ${TOKEN.slice(0, 20)}`);
    log.write('stdout', `${TOKEN.slice(20)} and the rest\n`);
    expect(text()).not.toContain(TOKEN);
    expect(text()).not.toContain(TOKEN.slice(0, 20));
    expect(text()).toContain(REDACTED);
  });

  it('cuts a long line at LOG_LINE_MAX only after redacting it, so no fragment of the token survives', () => {
    for (let offset = LOG_LINE_MAX - TOKEN.length - 5; offset <= LOG_LINE_MAX + 5; offset += 1) {
      const { log, text } = makeLog();
      log.write('stdout', `${'a'.repeat(offset)}${TOKEN}${'b'.repeat(20)}\n`);
      const out = text();
      for (let size = 8; size <= TOKEN.length; size += 7) {
        for (let start = 0; start + size <= TOKEN.length; start += 5) {
          expect(out).not.toContain(TOKEN.slice(start, start + size));
        }
      }
      expect(out.length).toBeLessThanOrEqual(LOG_LINE_MAX + 80);
    }
  });

  it('marks a truncated line', () => {
    const { log, text } = makeLog();
    log.write('stdout', `${'x'.repeat(LOG_LINE_MAX + 100)}\n`);
    expect(text()).toContain(TRUNCATION_MARKER);
  });

  it('a registered secret added later applies from then on', () => {
    const written: string[] = [];
    const log = new BackendLog({ append: (text) => written.push(text) }, { now: () => NOW });
    log.write('stdout', 'secret-value\n');
    log.addSecret('secret-value');
    log.addSecret('');
    log.write('stdout', 'secret-value\n');
    expect(written[0]).toContain('secret-value');
    expect(written[1]).toContain(REDACTED);
  });
});

describe('a line that never ends', () => {
  it('is cut loose at the limit and the tail stays for the next chunk', () => {
    const limit = 4096;
    const { log, written } = makeLog({ pendingLimit: limit });
    log.write('stdout', 'y'.repeat(limit + 10));
    expect(written).toHaveLength(1);
    expect(written[0]?.length).toBeGreaterThan(limit - PENDING_TAIL - 10);
    log.write('stdout', 'end\n');
    expect(written).toHaveLength(2);
    expect(written[1]).toMatch(/y+end\n$/);
  });

  it('never cuts through the token', () => {
    const limit = 3000;
    const total = limit + 10;
    const wanted = total - PENDING_TAIL; // where the line would be cut
    for (let inside = 1; inside < TOKEN.length; inside += 1) {
      // The token starts `inside` characters before the cut point, so the cut falls in its middle.
      const start = wanted - inside;
      const { log, text } = makeLog({ pendingLimit: limit });
      log.write('stdout', `${'z'.repeat(start)}${TOKEN}${'z'.repeat(total - start - TOKEN.length)}`);
      log.write('stdout', '\n');
      for (let from = 0; from + 10 <= TOKEN.length; from += 3) {
        expect(text()).not.toContain(TOKEN.slice(from, from + 10));
      }
      expect(text()).toContain(REDACTED);
    }
  });

  it('keeps the contract default of one MiB', () => {
    expect(PENDING_LIMIT).toBe(1_048_576);
  });

  it('a cut point inside a protected range moves to its start; nothing protected leaves it alone', () => {
    const text = `abc Bearer ${TOKEN} def`;
    const inside = text.indexOf(TOKEN) + 10;
    expect(safeCut(text, inside, [])).toBe(text.indexOf('Bearer'));
    expect(safeCut(text, 2, [TOKEN])).toBe(2);
    expect(safeCut(`SHIPCHECK_SESSION_TOKEN=${TOKEN}`, 30, [])).toBe(0);
    expect(safeCut('x'.repeat(10) + TOKEN, 20, [TOKEN])).toBe(10);
  });

  it('a pathological single Bearer run is redacted whole instead of being held back forever', () => {
    const { log, written } = makeLog({ pendingLimit: 2000 });
    log.write('stdout', `Bearer ${'q'.repeat(5000)}`);
    expect(written).toHaveLength(1);
    expect(written[0]).toContain(`Bearer ${REDACTED}`);
  });
});

describe('a sink that fails', () => {
  it('never throws into the supervisor', () => {
    const log = new BackendLog({
      append: () => {
        throw new Error('disk full');
      },
    });
    expect(() => {
      log.write('stdout', 'a\n');
      log.write('stdout', 'b\n');
    }).not.toThrow();
  });
});
