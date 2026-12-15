import * as fs from 'node:fs';
import * as os from 'node:os';
import * as path from 'node:path';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { UNKNOWN_VERSION, readVersion } from '../../src/main/build-info';
import { createLogger } from '../../src/main/log/logger';

let dir: string;
let lines: string[];
const logger = () => createLogger({ sink: { append: (line) => void lines.push(line) } });

beforeEach(() => {
  dir = fs.mkdtempSync(path.join(os.tmpdir(), 'shipcheck-build-info-'));
  lines = [];
});
afterEach(() => {
  fs.rmSync(dir, { recursive: true, force: true });
});

const write = (text: string) => fs.writeFileSync(path.join(dir, 'build-info.json'), text);

describe('readVersion (section 8.4)', () => {
  it('returns the four-part version', () => {
    write('{"version":"0.1.0.0"}');
    expect(readVersion(dir, logger())).toBe('0.1.0.0');
    expect(lines).toEqual([]);
  });

  it.each([
    ['not json', 'nope'],
    ['no version', '{}'],
    ['three parts', '{"version":"0.1.0"}'],
    ['five parts', '{"version":"0.1.0.0.1"}'],
    ['a suffix', '{"version":"0.1.0.0-rc1"}'],
    ['not a string', '{"version":1}'],
    ['null', 'null'],
  ])('falls back to the unknown version for %s and logs an error', (_name, text) => {
    write(text);
    expect(readVersion(dir, logger())).toBe(UNKNOWN_VERSION);
    expect(lines.join('')).toContain(' ERROR main ');
  });

  it('falls back when the file is missing', () => {
    expect(readVersion(dir, logger())).toBe(UNKNOWN_VERSION);
    expect(lines.join('')).toContain('build-info.json unreadable');
  });

  it('the unknown version is itself a four-part version', () => {
    expect(UNKNOWN_VERSION).toMatch(/^\d+\.\d+\.\d+\.\d+$/);
  });
});
