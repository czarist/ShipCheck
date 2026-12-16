// Runs electron-builder for one platform and writes the checksums file (task D3; docs/desktop.md 14).
// Called by packaging/container-package.sh inside the packaging image, after the app bundles exist.
//
//   node packaging/build.mjs linux|windows
//
// Environment: SHIPCHECK_PKG_PLATFORM, SHIPCHECK_PKG_OUT (set by the entry script), ELECTRON_BUILDER_CACHE
// and ELECTRON_CACHE (the tool downloads), WINEPREFIX.
import { spawnSync } from 'node:child_process';
import { readdirSync, readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { SUMS_FILE, sha256File, sha256Sums } from './lib.mjs';

const OUT = process.env.SHIPCHECK_PKG_OUT ?? 'release';
const INSTALLER = /\.(AppImage|deb|exe)$/;

const platform = process.argv[2];
const targets = {
  linux: ['--linux', 'AppImage', 'deb', '--x64'],
  windows: ['--win', 'nsis', '--x64'],
};
if (targets[platform] === undefined) {
  console.error('usage: build.mjs linux|windows');
  process.exit(64);
}

const env = {
  ...process.env,
  SHIPCHECK_PKG_PLATFORM: platform,
  CSC_IDENTITY_AUTO_DISCOVERY: 'false',
  // No version check of the tool.
  NPM_CONFIG_UPDATE_NOTIFIER: 'false',
};
const result = spawnSync(
  join('node_modules', '.bin', 'electron-builder'),
  ['--config', 'electron-builder.config.cjs', ...targets[platform], '--publish', 'never'],
  { stdio: 'inherit', env },
);
if (result.status !== 0) {
  console.error(`electron-builder failed (${result.status ?? result.signal})`);
  process.exit(result.status ?? 1);
}

// SHA256SUMS.txt covers every installer in the folder (a Linux run and a Windows run share it).
const version = JSON.parse(readFileSync('build-info.json', 'utf8')).version;
const names = readdirSync(OUT).filter((name) => INSTALLER.test(name) && name.includes(`-${version}-`));
const entries = [];
for (const name of names) entries.push({ name, sha256: await sha256File(join(OUT, name)) });
writeFileSync(join(OUT, SUMS_FILE), sha256Sums(entries));
console.log(`${SUMS_FILE}:\n${sha256Sums(entries)}`);
