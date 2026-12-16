import { spawnSync } from 'node:child_process';
import * as fs from 'node:fs';
import * as os from 'node:os';
import * as path from 'node:path';
import { describe, expect, it } from 'vitest';
import { canonical, compareInstall, lockWithoutRootVersion } from '../../scripts/image-sync.mjs';
import { updatePackageJson } from '../../scripts/version.mjs';

// `make version` rewrites the version of package.json. That must not make the test container
// refuse to run with "run make image": the image holds node_modules, which only the dependencies
// decide (scripts/image-sync.mjs, called by scripts/container-run.sh).

const laneFile = (name: string) => fs.readFileSync(path.resolve(import.meta.dirname, '../..', name), 'utf8');

const packageJson = (extra: Record<string, unknown> = {}, version = '0.1.0') =>
  `${JSON.stringify(
    {
      name: 'x',
      version,
      scripts: { build: 'a' },
      dependencies: {},
      devDependencies: { electron: '45.7.0', vitest: '5.1.2' },
      ...extra,
    },
    null,
    2,
  )}\n`;

const lockText = (rootVersion = '0.1.0', electron = '45.7.0') =>
  `${JSON.stringify(
    {
      name: 'x',
      version: rootVersion,
      lockfileVersion: 3,
      packages: {
        '': { name: 'x', version: rootVersion, devDependencies: { electron: '45.7.0', vitest: '5.1.2' } },
        'node_modules/electron': { version: electron, license: 'MIT' },
      },
    },
    null,
    2,
  )}\n`;

const baked = { packageJson: packageJson(), lock: lockText() };

describe('image-sync.mjs: a version bump must not demand `make image`', () => {
  it('is satisfied by identical files', () => {
    expect(compareInstall(baked, baked)).toEqual({ same: true });
  });

  it('is satisfied after `make version`: the version of package.json and of the lock root differ', () => {
    const bumped = { packageJson: updatePackageJson(baked.packageJson, '0.2.3.4'), lock: lockText('0.2.3') };
    expect((JSON.parse(bumped.packageJson) as { version: string }).version).toBe('0.2.3');
    expect(compareInstall(bumped, baked)).toEqual({ same: true });
    // Also when the lock root version was left behind: only the dependency sections matter (version.mjs now bumps both files, D3b).
    expect(compareInstall({ packageJson: bumped.packageJson, lock: baked.lock }, baked)).toEqual({ same: true });
  });

  it('is satisfied by a change that installs nothing (scripts, name, key order)', () => {
    const reordered = JSON.stringify({
      devDependencies: { vitest: '5.1.2', electron: '45.7.0' },
      dependencies: {},
      scripts: { build: 'changed' },
      name: 'renamed',
      version: '9.9.9',
    });
    expect(compareInstall({ packageJson: reordered, lock: baked.lock }, baked)).toEqual({ same: true });
  });

  it('demands the image when a dependency range changes', () => {
    const changed = packageJson({ devDependencies: { electron: '46.0.0', vitest: '5.1.2' } });
    expect(compareInstall({ packageJson: changed, lock: baked.lock }, baked)).toEqual({
      same: false,
      what: 'the dependency sections of package.json',
    });
    expect(compareInstall({ packageJson: packageJson({ overrides: { a: '1' } }), lock: baked.lock }, baked)).toMatchObject({
      same: false,
    });
  });

  it('demands the image when the lock installs something else', () => {
    expect(compareInstall({ packageJson: baked.packageJson, lock: lockText('0.1.0', '45.8.0') }, baked)).toEqual({
      same: false,
      what: 'package-lock.json',
    });
  });

  it('lockWithoutRootVersion removes only the root version fields', () => {
    const lock = JSON.parse(lockText('1.2.3')) as { version?: string; packages: Record<string, { version?: string }> };
    const stripped = lockWithoutRootVersion(lock as unknown as Record<string, unknown>) as typeof lock;
    expect(stripped.version).toBeUndefined();
    expect(stripped.packages['']?.version).toBeUndefined();
    expect(stripped.packages['node_modules/electron']?.version).toBe('45.7.0');
    expect(lock.version).toBe('1.2.3'); // the input is not modified
    expect(lockWithoutRootVersion({ lockfileVersion: 3 })).toEqual({ lockfileVersion: 3 });
  });

  it('canonical ignores key order and keeps array order', () => {
    expect(canonical({ b: 1, a: { d: [1, 2], c: null } })).toBe(canonical({ a: { c: null, d: [1, 2] }, b: 1 }));
    expect(canonical([1, 2])).not.toBe(canonical([2, 1]));
  });
});

describe('image-sync.mjs as a command (what container-run.sh runs)', () => {
  const script = path.resolve(import.meta.dirname, '../../scripts/image-sync.mjs');
  const folder = (files: { packageJson: string; lock: string }) => {
    const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'shipcheck-sync-'));
    fs.writeFileSync(path.join(dir, 'package.json'), files.packageJson);
    fs.writeFileSync(path.join(dir, 'package-lock.json'), files.lock);
    return dir;
  };
  const run = (...args: string[]) => spawnSync(process.execPath, [script, ...args], { encoding: 'utf8' });

  it('exits 0 after a version bump and 2 with the make image hint when the dependencies moved', () => {
    const image = folder(baked);
    const bumped = folder({ packageJson: updatePackageJson(baked.packageJson, '0.9.0.0'), lock: baked.lock });
    const moved = folder({ packageJson: baked.packageJson, lock: lockText('0.1.0', '46.0.0') });
    expect(run(bumped, image).status).toBe(0);
    const refused = run(moved, image);
    expect(refused.status).toBe(2);
    expect(refused.stderr).toContain("package-lock.json differs from the copy baked into the image; run 'make -C desktop image'");
  });

  it('exits 2 on a missing file, bad JSON or missing arguments', () => {
    const image = folder(baked);
    const broken = folder({ packageJson: '{', lock: baked.lock });
    expect(run(path.join(os.tmpdir(), 'shipcheck-no-such-folder'), image).status).toBe(2);
    expect(run(broken, image).status).toBe(2);
    const noArguments = run();
    expect(noArguments.status).toBe(2);
    expect(noArguments.stderr).toContain('usage: image-sync.mjs');
  });
});

describe('the wiring of the lane files (review of D1)', () => {
  it('container-run.sh uses image-sync.mjs instead of a byte comparison of package.json', () => {
    const shell = laneFile('scripts/container-run.sh');
    expect(shell).toContain('image-sync.mjs');
    expect(shell).not.toMatch(/\bcmp\b/);
  });

  it('the Makefile requires the frontend build whenever frontend/Makefile has a build target', () => {
    const makefile = laneFile('Makefile');
    expect(makefile).toMatch(
      /^TEST_RUN := \$\(RUN\)\$\(if \$\(filter yes,\$\(FRONTEND_HAS_BUILD\)\), -e SHIPCHECK_REQUIRE_FRONTEND_BUILD=1\)$/m,
    );
    expect(makefile).toMatch(/^run-tests:\n\t@\$\(COMPOSE\) \$\(TEST_RUN\) desktop-test test$/m);
    expect(makefile).toMatch(/^run-functional:\n\t@\$\(COMPOSE\) \$\(TEST_RUN\) desktop-test functional$/m);
  });

  it('`make lock` runs as the host user, the pattern of frontend/Makefile', () => {
    expect(laneFile('Makefile')).toMatch(/^DESKTOP_UID := \$\(or \$\(shell id -u 2>\/dev\/null\),1000\)$/m);
    expect(laneFile('Makefile')).toMatch(/^export DESKTOP_UID DESKTOP_GID$/m);
    const compose = laneFile('docker-compose.yml');
    const lock = compose.slice(compose.indexOf('  desktop-lock:'));
    expect(lock).toContain('user: "${DESKTOP_UID:-1000}:${DESKTOP_GID:-1000}"');
  });
});
