// Stages what the installers carry besides the Electron app (task D3; docs/desktop.md 14). Runs in
// the packaging image, from the lane folder mounted at /work (read-write: build/ and renderer/).
//
//   node packaging/stage.mjs init       create build/stage, build/cache and release/ as the host user
//   node packaging/stage.mjs fetch      download the pinned archives (SHA-256 checked) and unpack the
//                                       Windows JDK's jmods, which jlink needs for the Windows runtime
//   node packaging/stage.mjs postgres   build/stage/postgres-{linux,windows}: the zonky binaries, pruned
//   node packaging/stage.mjs renderer   build/stage/renderer: the frontend production build
//   node packaging/stage.mjs legal      build/stage/legal: licenses and notices that ship
//   node packaging/stage.mjs icon       build/stage/icons/icon.png from logos/logo-principal.svg
//
// Every step is idempotent and starts from an empty target folder.
import { spawnSync } from 'node:child_process';
import { copyFileSync, cpSync, existsSync, mkdirSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { pathToFileURL } from 'node:url';
import { dllClosure, download, parseDllNames, verifyFile } from './lib.mjs';

const ROOT = resolve(process.env.SHIPCHECK_PKG_ROOT ?? '.');
const BUILD = join(ROOT, 'build');
const CACHE = join(BUILD, 'cache');
const STAGE = join(BUILD, 'stage');
const REPO = process.env.SHIPCHECK_REPO_ROOT ?? '/repo';
const FRONTEND_BUILD = process.env.SHIPCHECK_FRONTEND_BUILD ?? '/frontend-build';

export const pins = JSON.parse(readFileSync(join(ROOT, 'packaging', 'versions.json'), 'utf8'));

function run(command, args, options = {}) {
  const result = spawnSync(command, args, { encoding: 'utf8', maxBuffer: 64 * 1024 * 1024, ...options });
  if (result.status !== 0) {
    throw new Error(`${command} ${args.join(' ')} failed (${result.status}): ${result.stderr || result.stdout}`);
  }
  return result.stdout;
}

function fresh(dir) {
  rmSync(dir, { recursive: true, force: true });
  mkdirSync(dir, { recursive: true });
}

async function ensureDownload(pin) {
  const dest = join(CACHE, 'dl', pin.file);
  mkdirSync(join(CACHE, 'dl'), { recursive: true });
  if (existsSync(dest)) {
    try {
      await verifyFile(dest, pin);
      console.log(`cached  ${pin.file}`);
      return dest;
    } catch (error) {
      console.log(`stale   ${pin.file}: ${error.message}`);
      rmSync(dest, { force: true });
    }
  }
  console.log(`fetch   ${pin.url}`);
  await download(pin.url, dest, pin);
  console.log(`ok      ${pin.file} (SHA-256 ${pin.sha256})`);
  return dest;
}

async function fetchAll() {
  await ensureDownload(pins.postgres.linux);
  await ensureDownload(pins.postgres.windows);
  const jdk = await ensureDownload(pins.zulu.windows);
  // Only the modules and the release file: jlink reads nothing else of a JDK it does not run.
  const target = join(CACHE, 'jdk-windows');
  fresh(target);
  run('unzip', ['-q', jdk, `${pins.zulu.windows.root}/jmods/*`, `${pins.zulu.windows.root}/release`, '-d', target]);
  const jmods = join(target, pins.zulu.windows.root, 'jmods');
  if (!existsSync(join(jmods, 'java.base.jmod'))) throw new Error('the Windows JDK has no java.base.jmod');
  console.log(`unpacked ${jmods}`);

  // The JDK that runs jdeps and jlink for both platforms: jlink refuses jmods of another build vendor
  // (its own build string must equal the one of the target java.base), so the Linux tools and the
  // Windows jmods come from the same vendor build.
  const linux = await ensureDownload(pins.zulu.linux);
  const host = join(CACHE, 'jdk-linux');
  fresh(host);
  run('tar', ['-xzf', linux, '-C', host]);
  if (!existsSync(join(host, pins.zulu.linux.root, 'jmods', 'java.base.jmod'))) throw new Error('the Linux JDK has no java.base.jmod');
  console.log(`unpacked ${join(host, pins.zulu.linux.root)}`);
}

/** Files and folders of the zonky archives that no ShipCheck run needs. */
export const PRUNE = {
  linux: ['lib/pkgconfig', 'lib/*.a'],
  // wx*: the GUI toolkit of the StackBuilder tools; testplug.dll: a test plug-in of the PostgreSQL build.
  windows: ['bin/wx*.dll', 'bin/testplug.dll'],
};

function removeMatching(root, pattern) {
  const slash = pattern.lastIndexOf('/');
  const dir = join(root, pattern.slice(0, slash));
  const name = pattern.slice(slash + 1);
  if (!existsSync(dir)) return 0;
  const matcher = new RegExp(`^${name.replace(/[.+^${}()|[\]\\]/g, '\\$&').replace(/\*/g, '.*')}$`);
  let removed = 0;
  for (const entry of readdirSync(dir)) {
    if (matcher.test(entry)) {
      rmSync(join(dir, entry), { recursive: true, force: true });
      removed += 1;
    }
  }
  return removed;
}

async function stagePostgres() {
  for (const platform of ['linux', 'windows']) {
    const pin = pins.postgres[platform];
    const jar = await ensureDownload(pin);
    const target = join(STAGE, `postgres-${platform}`);
    const work = join(CACHE, `postgres-${platform}-jar`);
    fresh(work);
    fresh(target);
    run('unzip', ['-q', jar, pin.archive, '-d', work]);
    run('tar', ['-xJf', join(work, pin.archive), '-C', target]);
    for (const pattern of PRUNE[platform]) removeMatching(target, pattern);
    rmSync(work, { recursive: true, force: true });
    const exe = platform === 'windows' ? '.exe' : '';
    for (const program of ['initdb', 'pg_ctl', 'postgres']) {
      if (!existsSync(join(target, 'bin', program + exe))) throw new Error(`${platform}: bin/${program}${exe} is missing`);
    }
    console.log(`staged  ${target}`);
  }
  checkWindowsClosure();
}

/** The Windows programs must find every DLL they import: the closure is read from the PE headers. */
function checkWindowsClosure() {
  const bin = join(STAGE, 'postgres-windows', 'bin');
  const jreBin = join(STAGE, 'jre-windows', 'bin');
  // The Visual C++ runtime is not in the zonky archive; the jlink'd JRE brings it (docs/desktop.md 14).
  if (existsSync(jreBin)) {
    for (const name of readdirSync(jreBin)) {
      if (/^(vcruntime140|vcruntime140_1|msvcp140)\.dll$/i.test(name)) copyFileSync(join(jreBin, name), join(bin, name));
    }
  } else {
    console.log('note    build/stage/jre-windows is not there yet: the Visual C++ runtime is added by the next run of this step');
  }
  const present = readdirSync(bin).filter((name) => /\.(dll|exe)$/i.test(name));
  const cache = new Map();
  const importsOf = (name) => {
    if (!cache.has(name)) cache.set(name, parseDllNames(run('objdump', ['-p', join(bin, name)])));
    return cache.get(name);
  };
  const result = dllClosure(['initdb.exe', 'pg_ctl.exe', 'postgres.exe'], present, importsOf);
  console.log(`closure ${result.needed.length} DLLs in bin/ are needed by initdb, pg_ctl and postgres`);
  if (result.missing.length > 0) {
    throw new Error(`the Windows PostgreSQL imports DLLs that neither it nor Windows nor the JRE provides: ${result.missing.join(', ')}`);
  }
}

function stageRenderer() {
  if (!existsSync(join(FRONTEND_BUILD, 'index.html'))) {
    throw new Error(`no frontend production build at ${FRONTEND_BUILD}: run 'make -C frontend build'`);
  }
  const target = join(STAGE, 'renderer');
  fresh(target);
  cpSync(FRONTEND_BUILD, target, { recursive: true });
  // The host copy of docs/desktop.md "Staging": desktop/renderer (git-ignored) is what `make -C desktop build`-style
  // runs and a developer's `spawn-dev` read; keep it in step with the package.
  fresh(join(ROOT, 'renderer'));
  cpSync(FRONTEND_BUILD, join(ROOT, 'renderer'), { recursive: true });
  console.log(`staged  ${target}`);
}

function stageLegal() {
  const target = join(STAGE, 'legal');
  fresh(target);
  copyFileSync(join(REPO, 'LICENSE'), join(target, 'LICENSE.txt'));
  copyFileSync(join(REPO, 'THIRD_PARTY_NOTICES.md'), join(target, 'THIRD_PARTY_NOTICES.md'));
  copyFileSync(join(ROOT, 'packaging', 'legal', 'POSTGRESQL-LICENSE.txt'), join(target, 'POSTGRESQL-LICENSE.txt'));
  copyFileSync(join(ROOT, 'packaging', 'legal', 'README.txt'), join(target, 'README.txt'));
  console.log(`staged  ${target}`);
}

/** The logo is wider than tall: the view box becomes square (padding above and below) before it is drawn. */
export function squareViewBox(svg) {
  return svg.replace(/viewBox="([-\d.]+) ([-\d.]+) ([-\d.]+) ([-\d.]+)"/, (_all, x, y, w, h) => {
    const size = Math.max(Number(w), Number(h));
    return `viewBox="${Number(x) - (size - Number(w)) / 2} ${Number(y) - (size - Number(h)) / 2} ${size} ${size}"`;
  });
}

function stageIcon() {
  const source = readFileSync(join(REPO, 'logos', 'logo-principal.svg'), 'utf8');
  const target = join(STAGE, 'icons');
  fresh(target);
  writeFileSync(join(target, 'icon.svg'), squareViewBox(source));
  run('rsvg-convert', ['-w', '512', '-h', '512', '-o', join(target, 'icon.png'), join(target, 'icon.svg')]);
  rmSync(join(target, 'icon.svg'));
  console.log(`staged  ${join(target, 'icon.png')}`);
}

function initFolders() {
  for (const dir of [join(STAGE, 'backend-app'), join(CACHE, 'builder'), join(CACHE, 'electron'), join(ROOT, 'release')]) {
    mkdirSync(dir, { recursive: true });
  }
}

const STEPS = { init: initFolders, fetch: fetchAll, postgres: stagePostgres, renderer: stageRenderer, legal: stageLegal, icon: stageIcon };

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const step = STEPS[process.argv[2]];
  if (step === undefined) {
    console.error(`usage: stage.mjs ${Object.keys(STEPS).join('|')}`);
    process.exit(64);
  }
  try {
    await step();
  } catch (error) {
    console.error(`stage ${process.argv[2]}: ${error instanceof Error ? error.message : String(error)}`);
    process.exit(1);
  }
}
