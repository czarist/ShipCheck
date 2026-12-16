import * as fs from 'node:fs';
import * as path from 'node:path';
import { describe, expect, it } from 'vitest';
import { evaluate, THRESHOLD, type FileSummary } from '../../scripts/coverage-gate.mjs';
import { buildInventory, HEADER, type PackageLock } from '../../scripts/licenses.mjs';
import {
  buildInfoText,
  isFourPartVersion,
  npmVersion,
  updatePackageJson,
  updatePackageLock,
} from '../../scripts/version.mjs';
import { repoRoot } from '../support/docs';

const laneFile = (name: string) => fs.readFileSync(path.resolve(import.meta.dirname, '../..', name), 'utf8');

describe('version.mjs (AGENTS.md "Versioning")', () => {
  it('npm takes the first three parts', () => {
    expect(npmVersion('0.1.0.0')).toBe('0.1.0');
    expect(npmVersion('1.20.3.45')).toBe('1.20.3');
  });

  it.each(['', '0.1.0', '0.1.0.0.0', '01.1.0.0', 'a.b.c.d', '0.1.0.0-rc1', '0.1.0.', ' 0.1.0.0', '0.1.0.0\n'])(
    'refuses %j',
    (version) => {
      expect(isFourPartVersion(version)).toBe(false);
      expect(() => npmVersion(version)).toThrow('MAJOR.MINOR.PATCH.BUILD');
      expect(() => buildInfoText(version)).toThrow();
    },
  );

  it('rewrites only the version of package.json and keeps the file canonical', () => {
    const before = JSON.stringify({ name: 'x', version: '0.0.1', scripts: { a: 'b' } }, null, 2);
    const after = updatePackageJson(`${before}\n`, '2.3.4.5');
    expect(JSON.parse(after)).toEqual({ name: 'x', version: '2.3.4', scripts: { a: 'b' } });
    expect(after.endsWith('}\n')).toBe(true);
    expect(updatePackageJson(after, '2.3.4.5')).toBe(after); // idempotent
  });

  it('updates only the two root version fields of package-lock.json and keeps the formatting', () => {
    const lock = {
      name: 'x',
      version: '0.1.0',
      lockfileVersion: 3,
      packages: { '': { name: 'x', version: '0.1.0' }, 'node_modules/a': { version: '0.1.0' } },
    };
    const before = `${JSON.stringify(lock, null, 2)}\n`;
    const after = updatePackageLock(before, '0.2.0.0');
    const expected = structuredClone(lock);
    expected.version = '0.2.0';
    expected.packages[''].version = '0.2.0';
    expect(after).toBe(`${JSON.stringify(expected, null, 2)}\n`);
    expect(JSON.parse(after).packages['node_modules/a'].version).toBe('0.1.0');
    expect(updatePackageLock(after, '0.2.0.0')).toBe(after); // idempotent
  });

  it.each([
    ['not json', '{'],
    ['no packages', '{"version":"0.1.0"}'],
    ['no root entry', '{"version":"0.1.0","packages":{}}'],
    ['null document', 'null'],
  ])('package-lock.json refuses a malformed lock: %s', (_name, text) => {
    expect(() => updatePackageLock(text, '0.2.0.0')).toThrow('package-lock.json');
  });

  it('package-lock.json refuses a bad version', () => {
    expect(() => updatePackageLock('{"packages":{"":{}}}', '0.2.0')).toThrow('MAJOR.MINOR.PATCH.BUILD');
  });

  // Regression: D3b, the lockfile left at the old version after `make version`.
  it('regression: the lockfile left at the old version', () => {
    const version = fs.readFileSync(path.join(repoRoot(), 'VERSION'), 'utf8').trim();
    const lockText = laneFile('package-lock.json');
    const lock = JSON.parse(lockText) as { version: string; packages: Record<string, { version: string }> };
    expect(lock.version).toBe(npmVersion(version));
    expect(lock.packages[''].version).toBe(npmVersion(version));
    expect(updatePackageLock(lockText, version)).toBe(lockText);
  });

  it('build-info.json carries the full four-part version', () => {
    expect(buildInfoText('0.1.0.0')).toBe('{\n  "version": "0.1.0.0"\n}\n');
  });

  it('package.json and build-info.json match the root VERSION file', () => {
    const version = fs.readFileSync(path.join(repoRoot(), 'VERSION'), 'utf8').trim();
    expect(isFourPartVersion(version)).toBe(true);
    const packageText = laneFile('package.json');
    expect((JSON.parse(packageText) as { version: string }).version).toBe(npmVersion(version));
    expect(updatePackageJson(packageText, version)).toBe(packageText);
    expect(laneFile('build-info.json')).toBe(buildInfoText(version));
  });
});

describe('licenses.mjs (infra/README.md, lane contract: licenses)', () => {
  const lock: PackageLock = {
    packages: {
      '': { version: '0.1.0' },
      'node_modules/electron': {
        version: '45.7.0',
        license: 'MIT',
        dependencies: { '@electron/get': '^2.0.0' },
      },
      'node_modules/@electron/get': {
        version: '2.0.3',
        license: 'MIT',
        dependencies: { debug: '^4.1.1' },
        optionalDependencies: { 'global-agent': '^3.0.0' },
      },
      'node_modules/@electron/get/node_modules/debug': { version: '4.4.0', license: 'MIT' },
      'node_modules/debug': { version: '4.0.0', license: 'MIT' },
      'node_modules/global-agent': { version: '3.0.0', license: ' BSD-3-Clause ' },
      'node_modules/left-pad': { version: '1.3.0' },
      'node_modules/vitest': { version: '5.1.2', license: 'MIT' },
    },
  };

  it('lists electron alone when the app has no runtime dependency', () => {
    const lines = buildInventory({}, lock).split('\n');
    expect(lines[0]).toBe(HEADER);
    expect(lines.filter((line) => line !== '' && !line.startsWith('#'))).toEqual([
      'electron\t45.7.0\tMIT\thttps://www.npmjs.com/package/electron',
    ]);
    expect(buildInventory({}, lock).endsWith('\n')).toBe(true);
  });

  it('adds runtime dependencies and their transitive closure, with Node resolution of nested copies', () => {
    const text = buildInventory({ dependencies: { '@electron/get': '^2.0.0' } }, lock);
    const rows = text.split('\n').filter((line) => line !== '' && !line.startsWith('#'));
    expect(rows).toEqual([
      '@electron/get\t2.0.3\tMIT\thttps://www.npmjs.com/package/@electron/get',
      'debug\t4.4.0\tMIT\thttps://www.npmjs.com/package/debug',
      'electron\t45.7.0\tMIT\thttps://www.npmjs.com/package/electron',
      'global-agent\t3.0.0\tBSD-3-Clause\thttps://www.npmjs.com/package/global-agent',
    ]);
  });

  it('appends the packaged components after the npm packages and rejects an unusable row', () => {
    const component = { name: 'jre', version: '27', license: 'MIT', url: 'https://example.org/' };
    const rows = buildInventory({}, lock, [component])
      .split('\n')
      .filter((line) => line !== '' && !line.startsWith('#'));
    expect(rows.at(-1)).toBe('jre\t27\tMIT\thttps://example.org/');
    expect(() => buildInventory({}, lock, [{ ...component, license: '' }])).toThrow(/no usable license/);
    expect(() => buildInventory({}, lock, [{ ...component, name: 'a\tb' }])).toThrow(/no usable name/);
  });

  it('never lists a development tool', () => {
    expect(buildInventory({}, lock)).not.toContain('vitest');
  });

  it('reports UNKNOWN for a package without a license field', () => {
    const text = buildInventory({ dependencies: { 'left-pad': '1' } }, lock);
    expect(text).toContain('left-pad\t1.3.0\tUNKNOWN\t');
  });

  it('fails without an electron entry and ignores a dependency missing from the lock', () => {
    expect(() => buildInventory({}, { packages: {} })).toThrow('no electron entry');
    expect(() => buildInventory({}, {})).toThrow('no electron entry');
    const withGhost = buildInventory({ dependencies: { ghost: '1' } }, lock);
    expect(withGhost).not.toContain('ghost');
  });

  it('opens with the header line and a comment about the Chromium notices, then tab separated rows', () => {
    const lines = buildInventory({}, lock).split('\n');
    expect(lines[0]).toBe('# shipcheck-inventory v1');
    expect(lines[1]).toMatch(/^# .*Chromium/);
    for (const row of lines.slice(2).filter((line) => line !== '' && !line.startsWith('#'))) {
      expect(row.split('\t')).toHaveLength(4);
    }
  });
});

describe('coverage-gate.mjs (docs/testing.md: 80 % of lines, functions and files)', () => {
  const file = (lines: [number, number], functions: [number, number]): FileSummary => ({
    lines: { covered: lines[0], total: lines[1] },
    functions: { covered: functions[0], total: functions[1] },
  });

  it('uses 80', () => {
    expect(THRESHOLD).toBe(80);
  });

  it('passes when lines, functions and files are at or above the threshold', () => {
    const result = evaluate({
      total: file([0, 0], [0, 0]),
      'a.ts': file([80, 100], [4, 5]),
      'b.ts': file([100, 100], [10, 10]),
    });
    expect(result).toMatchObject({ ok: true, fileCount: 2, weak: [] });
    expect(result.lines).toBeCloseTo(90);
    expect(result.files).toBe(100);
  });

  it('fails on lines below the threshold', () => {
    const result = evaluate({ 'a.ts': file([79, 100], [5, 5]) });
    expect(result.ok).toBe(false);
    expect(result.lines).toBeCloseTo(79);
  });

  it('fails on functions below the threshold', () => {
    const result = evaluate({ 'a.ts': file([100, 100], [3, 4]) });
    expect(result.ok).toBe(false);
    expect(result.functions).toBeCloseTo(75);
  });

  it('counts a file only when 80 % of its functions ran, and names the weak ones', () => {
    const result = evaluate({
      'a.ts': file([95, 100], [19, 20]),
      'b.ts': file([95, 100], [19, 20]),
      'c.ts': file([95, 100], [19, 20]),
      'd.ts': file([95, 100], [19, 20]),
      'weak.ts': file([95, 100], [3, 10]),
    });
    expect(result.files).toBeCloseTo(80);
    expect(result.ok).toBe(true);
    expect(result.weak.map((entry) => entry.file)).toEqual(['weak.ts']);
  });

  it('a file that never ran does not count, even with no functions', () => {
    const result = evaluate({
      'ran.ts': file([10, 10], [2, 2]),
      'never.ts': file([0, 10], [0, 0]),
    });
    expect(result.files).toBe(50);
    expect(result.ok).toBe(false);
  });

  it('a file with no functions counts when its lines ran', () => {
    expect(evaluate({ 'constants.ts': file([5, 5], [0, 0]) }).ok).toBe(true);
  });

  it('an empty report has no files', () => {
    expect(evaluate({}).fileCount).toBe(0);
  });

  it('honors a custom threshold', () => {
    expect(evaluate({ 'a.ts': file([50, 100], [5, 10]) }, 50).ok).toBe(true);
  });
});
