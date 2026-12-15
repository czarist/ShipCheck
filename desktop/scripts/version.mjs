// Propagates the root VERSION to the desktop lane (`make -C desktop version SHIPCHECK_VERSION=...`,
// run in Docker with only package.json and build-info.json mounted writable):
//   package.json   "version" = the first three parts (npm allows no fourth part)
//   build-info.json "version" = the full four-part version (About dialog; electron-builder takes
//                   it as buildVersion in D3)
// Files are rewritten in place, so a single-file bind mount keeps working.
import { readFileSync, writeFileSync } from 'node:fs';
import { pathToFileURL } from 'node:url';

const FOUR_PARTS = /^(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)$/;

export function isFourPartVersion(version) {
  return FOUR_PARTS.test(version);
}

/** `0.1.0.0` gives `0.1.0`. */
export function npmVersion(version) {
  if (!isFourPartVersion(version)) throw new Error(`not a MAJOR.MINOR.PATCH.BUILD version: ${version}`);
  return version.split('.').slice(0, 3).join('.');
}

export function updatePackageJson(text, version) {
  const pkg = JSON.parse(text);
  pkg.version = npmVersion(version);
  return `${JSON.stringify(pkg, null, 2)}\n`;
}

export function buildInfoText(version) {
  npmVersion(version);
  return `${JSON.stringify({ version }, null, 2)}\n`;
}

function main(argv) {
  const version = argv[2];
  if (version === undefined) throw new Error('usage: version.mjs <MAJOR.MINOR.PATCH.BUILD>');
  writeFileSync('package.json', updatePackageJson(readFileSync('package.json', 'utf8'), version));
  writeFileSync('build-info.json', buildInfoText(version));
  console.log(`desktop: package.json ${npmVersion(version)}, build-info.json ${version}`);
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  try {
    main(process.argv);
  } catch (error) {
    console.error(String(error instanceof Error ? error.message : error));
    process.exit(1);
  }
}
