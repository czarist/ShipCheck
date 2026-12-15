// Is the test image still valid for the mounted source? (called by container-run.sh)
//
// The image holds node_modules, installed from package.json and package-lock.json at build time.
// It stays valid as long as the dependencies are the same, so a version bump (`make version`
// rewrites the version of package.json) must not demand `make image`. This compares
//   - package-lock.json, ignoring the root `version` fields, and
//   - the dependency sections of package.json (never `version`, `scripts`, `name`, ...)
// between the mounted lane folder and the copy baked into the image.
//
//   node image-sync.mjs <lane folder> <image folder>     exit 0 in step, 2 when `make image` is needed
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { pathToFileURL } from 'node:url';

/** The sections of package.json that decide what `npm ci` installs. */
export const DEPENDENCY_SECTIONS = [
  'dependencies',
  'devDependencies',
  'optionalDependencies',
  'peerDependencies',
  'peerDependenciesMeta',
  'bundleDependencies',
  'overrides',
  'engines',
];

/** JSON with the keys of every object sorted, so key order never decides the comparison. */
export function canonical(value) {
  if (Array.isArray(value)) return `[${value.map(canonical).join(',')}]`;
  if (value !== null && typeof value === 'object') {
    return `{${Object.keys(value)
      .sort()
      .map((key) => `${JSON.stringify(key)}:${canonical(value[key])}`)
      .join(',')}}`;
  }
  return JSON.stringify(value);
}

export function dependencySections(pkg) {
  return Object.fromEntries(DEPENDENCY_SECTIONS.filter((name) => name in pkg).map((name) => [name, pkg[name]]));
}

/** The lock without the version of the root project (`version` and `packages[""].version`). */
export function lockWithoutRootVersion(lock) {
  const copy = JSON.parse(JSON.stringify(lock));
  delete copy.version;
  if (copy.packages && copy.packages['']) delete copy.packages[''].version;
  return copy;
}

/**
 * Compares the two (package.json, package-lock.json) pairs given as text.
 * Returns `{ same: true }` or `{ same: false, what }` with the name of the file that differs.
 */
export function compareInstall(mounted, baked) {
  const left = JSON.parse(mounted.packageJson);
  const right = JSON.parse(baked.packageJson);
  if (canonical(dependencySections(left)) !== canonical(dependencySections(right))) {
    return { same: false, what: 'the dependency sections of package.json' };
  }
  const leftLock = lockWithoutRootVersion(JSON.parse(mounted.lock));
  const rightLock = lockWithoutRootVersion(JSON.parse(baked.lock));
  if (canonical(leftLock) !== canonical(rightLock)) return { same: false, what: 'package-lock.json' };
  return { same: true };
}

function read(folder) {
  return {
    packageJson: readFileSync(join(folder, 'package.json'), 'utf8'),
    lock: readFileSync(join(folder, 'package-lock.json'), 'utf8'),
  };
}

function main(argv) {
  const [lane, image] = [argv[2], argv[3]];
  if (lane === undefined || image === undefined) throw new Error('usage: image-sync.mjs <lane folder> <image folder>');
  const result = compareInstall(read(lane), read(image));
  if (!result.same) {
    console.error(`desktop: ${result.what} differs from the copy baked into the image; run 'make -C desktop image'`);
    return 2;
  }
  return 0;
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  try {
    process.exit(main(process.argv));
  } catch (error) {
    console.error(`desktop: cannot compare the install files: ${String(error instanceof Error ? error.message : error)}`);
    process.exit(2);
  }
}
