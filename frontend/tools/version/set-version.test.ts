import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { afterAll, describe, expect, it } from 'vitest';
import { applyVersion, npmVersion } from './set-version.ts';

const roots: string[] = [];
afterAll(() => {
  for (const root of roots) rmSync(root, { recursive: true, force: true });
});

describe('npmVersion', () => {
  it('keeps the first three of four parts', () => {
    expect(npmVersion('0.1.0.0')).toBe('0.1.0');
    expect(npmVersion('12.0.3.45\n')).toBe('12.0.3');
  });

  it.each(['0.1.0', '0.1.0.0.0', '0.1.0.x', '01.1.0.0', '', 'v0.1.0.0'])('rejects %j', (value) => {
    expect(() => npmVersion(value)).toThrow('is not a version MAJOR.MINOR.PATCH.BUILD');
  });
});

describe('applyVersion', () => {
  it('updates package.json and the root entries of package-lock.json, once', () => {
    const root = mkdtempSync(join(tmpdir(), 'shipcheck-version-'));
    roots.push(root);
    const pkg = { name: 'x', version: '0.0.1', private: true };
    const lock = {
      name: 'x',
      version: '0.0.1',
      lockfileVersion: 3,
      packages: { '': { name: 'x', version: '0.0.1' }, 'node_modules/y': { version: '2.0.0' } },
    };
    writeFileSync(join(root, 'package.json'), `${JSON.stringify(pkg, null, 2)}\n`);
    writeFileSync(join(root, 'package-lock.json'), `${JSON.stringify(lock, null, 2)}\n`);

    expect(applyVersion(root, '0.2.0.7')).toEqual(['package.json', 'package-lock.json']);
    expect(JSON.parse(readFileSync(join(root, 'package.json'), 'utf8')).version).toBe('0.2.0');
    const written = JSON.parse(readFileSync(join(root, 'package-lock.json'), 'utf8'));
    expect(written.version).toBe('0.2.0');
    expect(written.packages[''].version).toBe('0.2.0');
    expect(written.packages['node_modules/y'].version).toBe('2.0.0');

    expect(applyVersion(root, '0.2.0.8')).toEqual([]);
  });
});
