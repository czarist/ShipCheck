// Static checks of the built installers and their unpacked trees (task D3; docs/desktop.md 14.8).
// Runs in the test image (packaging/smoke-entry.sh check, service pkg-test): no network, read-only /release.
// Everything here is something a wrong build config would silently break; the start-up behaviour is the
// smoke test (smoke.mjs).
import { createHash } from 'node:crypto';
import { execFileSync } from 'node:child_process';
import { createRequire } from 'node:module';
import { existsSync, mkdtempSync, readdirSync, readFileSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { asarHeaderHash, backendJarProblem, readWinIntegrity, verifyAsarIntegrity } from './lib.mjs';

const require = createRequire('/opt/desktop/');
const asar = require('@electron/asar');
const resedit = require('resedit');

const RELEASE = process.env.SHIPCHECK_RELEASE ?? '/release';
const info = JSON.parse(readFileSync(process.env.SHIPCHECK_BUILD_INFO ?? '/build-info.json', 'utf8'));
const version = info.version;
const SENTINEL = 'dL7pKGdnNz796PbbjQWNKmHXBZaB9tsX';
// Order of the fuses in the binary (@electron/fuses, FuseV1Options).
const FUSE_INDEX = {
  runAsNode: 0,
  enableNodeOptionsEnvironmentVariable: 2,
  enableNodeCliInspectArguments: 3,
  enableEmbeddedAsarIntegrityValidation: 4,
  onlyLoadAppFromAsar: 5,
  grantFileProtocolExtraPrivileges: 7,
};
// The integrity fuse is the one that differs by platform: Electron supports it on macOS and Windows only,
// so it is on in the Windows build and explicitly off (unsupported) in the Linux one (docs/desktop.md 14.7).
const expectedFuses = (os) => ({
  runAsNode: false,
  enableNodeOptionsEnvironmentVariable: false,
  enableNodeCliInspectArguments: false,
  enableEmbeddedAsarIntegrityValidation: os === 'windows',
  onlyLoadAppFromAsar: true,
  grantFileProtocolExtraPrivileges: false,
});

let failures = 0;
const ok = (message) => console.log(`ok   ${message}`);
const bad = (message) => {
  failures += 1;
  console.error(`FAIL ${message}`);
};
const check = (condition, message) => (condition ? ok(message) : bad(message));

const file = (path) => existsSync(path) && statSync(path).isFile() && statSync(path).size > 0;

function fuses(binary) {
  const data = readFileSync(binary);
  const at = data.indexOf(SENTINEL);
  if (at < 0) return undefined;
  const wireLength = data[at + SENTINEL.length + 1];
  const wire = data.subarray(at + SENTINEL.length + 2, at + SENTINEL.length + 2 + wireLength);
  return Object.fromEntries(Object.entries(FUSE_INDEX).map(([key, index]) => [key, wire[index] === 0x31]));
}

function tree(label, root, exe, javaExe, postgresExe, os) {
  const resources = join(root, 'resources');
  check(file(join(root, exe)), `${label}: ${exe} present`);
  check(file(join(root, 'LICENSES.chromium.html')), `${label}: LICENSES.chromium.html shipped`);
  check(file(join(resources, 'backend', 'jre', 'bin', javaExe)), `${label}: Java runtime shipped`);
  check(file(join(resources, 'backend', 'quarkus-app', 'quarkus-run.jar')), `${label}: backend fast-jar shipped`);
  const appJars = readdirSync(join(resources, 'backend', 'quarkus-app', 'app')).filter((name) => name.endsWith('.jar'));
  const jarProblem = backendJarProblem(appJars, version);
  check(jarProblem === undefined, `${label}: backend jar is shipcheck-backend-${version}.jar${jarProblem ? ` (${jarProblem})` : ''}`);
  for (const program of ['initdb', 'pg_ctl', 'postgres']) {
    check(file(join(resources, 'backend', 'postgres', 'bin', program + postgresExe)), `${label}: PostgreSQL ${program} shipped`);
  }
  check(existsSync(join(resources, 'backend', 'postgres', 'share')), `${label}: PostgreSQL share shipped`);
  for (const legal of ['LICENSE.txt', 'THIRD_PARTY_NOTICES.md', 'README.txt', 'POSTGRESQL-LICENSE.txt']) {
    check(file(join(resources, 'legal', legal)), `${label}: legal/${legal} shipped`);
  }
  check(existsSync(join(resources, 'backend', 'jre', 'legal')), `${label}: Java runtime license texts shipped`);
  for (const text of ['LICENSE', 'ASSEMBLY_EXCEPTION']) {
    check(file(join(resources, 'backend', 'jre', 'legal', 'java.base', text)), `${label}: Java runtime legal/java.base/${text} (GPL and Classpath exception) shipped`);
  }
  check(!existsSync(join(resources, 'app-update.yml')), `${label}: no auto-update configuration`);
  check(!existsSync(join(resources, 'elevate.exe')) || os === 'windows', `${label}: no stray helper`);

  const archive = join(resources, 'app.asar');
  check(file(archive), `${label}: app.asar present`);
  const entries = asar.listPackage(archive, { isPack: false }).map((entry) => entry.replaceAll('\\', '/'));
  for (const wanted of ['/dist/main.js', '/dist/preload.js', ...['en', 'es', 'ja', 'ko', 'pt-BR', 'zh-CN', 'zh-TW'].map((tag) => `/locales/${tag}.json`), '/renderer/index.html', '/build-info.json', '/package.json']) {
    check(entries.includes(wanted), `${label}: app.asar has ${wanted}`);
  }
  check(!entries.some((entry) => entry.includes('/node_modules/electron-builder')), `${label}: no packaging tool inside app.asar`);
  check(!entries.some((entry) => entry.includes('electron-updater')), `${label}: no updater inside app.asar`);
  const packageJson = JSON.parse(asar.extractFile(archive, 'package.json').toString('utf8'));
  check(packageJson.version === version.split('.').slice(0, 3).join('.'), `${label}: package.json version is the first three parts of ${version}`);
  const embedded = JSON.parse(asar.extractFile(archive, 'build-info.json').toString('utf8'));
  check(embedded.version === version, `${label}: build-info.json carries ${version}`);

  const found = fuses(join(root, exe));
  check(found !== undefined, `${label}: fuse wire found`);
  if (found) {
    for (const [name, expected] of Object.entries(expectedFuses(os))) check(found[name] === expected, `${label}: fuse ${name} = ${expected}`);
  }
}

// The Windows executable carries the asar header hash that the fuse makes Electron compare, the hash is
// the one of the shipped app.asar, and a changed asar no longer matches it (a packaging-level proof: the
// executable itself cannot run in this container).
async function windowsIntegrity(root) {
  const entries = readWinIntegrity(readFileSync(join(root, 'ShipCheck.exe')), resedit);
  check(entries !== undefined, 'windows: ShipCheck.exe carries the asar integrity resource (ELECTRONASAR)');
  if (entries === undefined) return;
  check(entries.length === 1 && entries[0].file === 'resources\\app.asar' && entries[0].alg === 'SHA256', 'windows: the integrity resource covers resources\\app.asar only, with SHA256');
  const archive = join(root, 'resources', 'app.asar');
  const original = readFileSync(archive);
  for (const result of verifyAsarIntegrity(entries, root, (path) => readFileSync(path))) {
    check(result.ok, `windows: integrity of ${result.file}: ${result.reason}`);
  }
  check(asarHeaderHash(original) === entries[0]?.value, 'windows: the embedded hash is the SHA-256 of the app.asar header');
  const against = (buffer) => verifyAsarIntegrity(entries, root, () => buffer)[0].ok;

  // 1. a flipped byte inside the header (a changed file name or file hash)
  const flipped = Buffer.from(original);
  flipped[20] ^= 0x01;
  check(!against(flipped), 'windows: a flipped byte in the asar header is detected');
  // 2. the same archive repacked with another dist/main.js (the file hashes live in the header)
  const dir = mkdtempSync(join(tmpdir(), 'asar-tamper-'));
  try {
    asar.extractAll(archive, join(dir, 'tree'));
    const main = join(dir, 'tree', 'dist', 'main.js');
    writeFileSync(main, `${readFileSync(main, 'utf8')}\n// tampered\n`);
    await asar.createPackage(join(dir, 'tree'), join(dir, 'tampered.asar'));
    check(!against(readFileSync(join(dir, 'tampered.asar'))), 'windows: a repacked asar with a changed dist/main.js is detected');
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
  check(against(original), 'windows: the untouched asar still matches (the check does not always fail)');
}

function sums() {
  const text = readFileSync(join(RELEASE, 'SHA256SUMS.txt'), 'utf8');
  const lines = text.split('\n').filter((line) => line !== '');
  const names = [];
  for (const line of lines) {
    const match = /^([0-9a-f]{64}) {2}(\S+)$/.exec(line);
    if (!match) {
      bad(`SHA256SUMS.txt: malformed line ${JSON.stringify(line)}`);
      continue;
    }
    names.push(match[2]);
    const actual = createHash('sha256').update(readFileSync(join(RELEASE, match[2]))).digest('hex');
    check(actual === match[1], `SHA256SUMS.txt: ${match[2]} matches`);
  }
  return names;
}

const NAMES = {
  appImage: `ShipCheck-${version}-linux-x64.AppImage`,
  deb: `ShipCheck-${version}-linux-x64.deb`,
  nsis: `ShipCheck-${version}-win-x64-setup.exe`,
};

const names = existsSync(join(RELEASE, 'SHA256SUMS.txt')) ? sums() : [];
const linux = existsSync(join(RELEASE, 'linux-unpacked'));
const windows = existsSync(join(RELEASE, 'win-unpacked'));
check(linux || windows, 'at least one unpacked tree exists');

if (linux) {
  tree('linux', join(RELEASE, 'linux-unpacked'), 'shipcheck', 'java', '', 'linux');
  for (const name of [NAMES.appImage, NAMES.deb]) {
    check(file(join(RELEASE, name)), `${name} built`);
    check(names.includes(name), `${name} is in SHA256SUMS.txt`);
  }
  if (file(join(RELEASE, NAMES.deb))) {
    const control = execFileSync('dpkg-deb', ['-f', join(RELEASE, NAMES.deb)], { encoding: 'utf8' });
    check(/^Package: shipcheck$/m.test(control), 'deb: package name shipcheck');
    check(new RegExp(`^Version: ${version.split('.').slice(0, 3).join('\\.')}`, 'm').test(control), 'deb: version is the npm version');
    check(/^Architecture: amd64$/m.test(control), 'deb: amd64');
    const listing = execFileSync('dpkg-deb', ['-c', join(RELEASE, NAMES.deb)], { encoding: 'utf8', maxBuffer: 1 << 28 });
    const debJars = [...listing.matchAll(/\/quarkus-app\/app\/([^/\s]+\.jar)$/gm)].map((match) => match[1]);
    const debProblem = backendJarProblem(debJars, version);
    check(debProblem === undefined, `deb: backend jar is shipcheck-backend-${version}.jar${debProblem ? ` (${debProblem})` : ''}`);
    const depends = (/^Depends: (.*)$/m.exec(control)?.[1] ?? '').split(', ');
    for (const dep of [
      'libgtk-3-0', 'libnotify4', 'libnss3', 'libxss1', 'libxtst6', 'xdg-utils', 'libatspi2.0-0', 'libuuid1',
      'libsecret-1-0', 'libasound2t64 | libasound2',
    ]) {
      check(depends.includes(dep), `deb: Depends has ${dep}`);
    }
    check(/^Recommends:.*\blibappindicator3-1\b/m.test(control), 'deb: recommends libappindicator3-1');
  }
}

if (windows) {
  const root = join(RELEASE, 'win-unpacked');
  tree('windows', root, 'ShipCheck.exe', 'java.exe', '.exe', 'windows');
  for (const dll of ['vcruntime140.dll', 'vcruntime140_1.dll', 'msvcp140.dll']) {
    check(file(join(root, 'resources', 'backend', 'postgres', 'bin', dll)), `windows: ${dll} beside postgres.exe`);
  }
  check(file(join(RELEASE, NAMES.nsis)), `${NAMES.nsis} built`);
  check(names.includes(NAMES.nsis), `${NAMES.nsis} is in SHA256SUMS.txt`);
  const utf16 = Buffer.from(version, 'utf16le');
  check(readFileSync(join(root, 'ShipCheck.exe')).includes(utf16), `windows: ShipCheck.exe carries the file version ${version}`);
  await windowsIntegrity(root);
}

console.log(failures === 0 ? 'package check: all good' : `package check: ${failures} failure(s)`);
process.exit(failures === 0 ? 0 : 1);
