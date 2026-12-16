// Starts a packaged ShipCheck for real, under Xvfb, with its own Java runtime, its own PostgreSQL 19 and
// the real backend, and proves what a package must do (task D3; docs/desktop.md 14.9):
//   - the shell reaches `ready` (the two-phase health wait with the session token passed),
//   - the backend and the database run from the files of the package (not from the image),
//   - one SIGTERM ends everything: exit code 0 and no java or postgres process left.
//
//   node smoke.mjs <name> <executable> [--read-only <package root>] [--appimage]
//
// It runs in the test image (packaging/smoke-entry.sh, service pkg-test), as a normal user, in a
// memory-backed /tmp. Chromium's sandbox is off (`--no-sandbox`): a container cannot offer the SUID helper
// or user namespaces; the OS sandbox is one of the things only a real desktop proves (docs/desktop.md 12).
import { spawn, spawnSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, readFileSync, writeFileSync } from 'node:fs';
import { crc32 } from 'node:zlib';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

const [, , name, executable, ...rest] = process.argv;
if (name === undefined || executable === undefined) {
  console.error('usage: smoke.mjs <name> <executable> [--read-only <root>] [--appimage]');
  process.exit(64);
}
const readOnlyRoot = rest.includes('--read-only') ? rest[rest.indexOf('--read-only') + 1] : undefined;
const appImage = rest.includes('--appimage');

const READY_TIMEOUT_MS = Number(process.env.SMOKE_READY_TIMEOUT_MS ?? 240_000);
const STOP_TIMEOUT_MS = 30_000;

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
const fail = (message) => {
  console.error(`FAIL ${name}: ${message}`);
  throw new Error(message);
};

/** A zip with one stored entry; `entryName` is a Buffer so that a name that is not UTF-8 can be written (no UTF-8 flag). */
function tinyZip(entryName, content) {
  const data = Buffer.from(content);
  const crc = crc32(data);
  const local = Buffer.alloc(30);
  local.writeUInt32LE(0x04034b50, 0);
  local.writeUInt16LE(20, 4);
  local.writeUInt32LE(crc, 14);
  local.writeUInt32LE(data.length, 18);
  local.writeUInt32LE(data.length, 22);
  local.writeUInt16LE(entryName.length, 26);
  const central = Buffer.alloc(46);
  central.writeUInt32LE(0x02014b50, 0);
  central.writeUInt16LE(20, 4);
  central.writeUInt16LE(20, 6);
  central.writeUInt32LE(crc, 16);
  central.writeUInt32LE(data.length, 20);
  central.writeUInt32LE(data.length, 24);
  central.writeUInt16LE(entryName.length, 28);
  const localPart = Buffer.concat([local, entryName, data]);
  const centralPart = Buffer.concat([central, entryName]);
  const end = Buffer.alloc(22);
  end.writeUInt32LE(0x06054b50, 0);
  end.writeUInt16LE(1, 8);
  end.writeUInt16LE(1, 10);
  end.writeUInt32LE(centralPart.length, 12);
  end.writeUInt32LE(localPart.length, 16);
  return Buffer.concat([localPart, centralPart, end]);
}

function read(file) {
  try {
    return readFileSync(file, 'utf8');
  } catch {
    return '';
  }
}

/** Every process as `pid<TAB>ppid<TAB>args` from /proc (Linux only; procps would also do). */
function processes() {
  const out = spawnSync('ps', ['-eo', 'pid=,args='], { encoding: 'utf8' });
  return out.stdout
    .split('\n')
    .map((line) => line.trim())
    .filter(Boolean)
    .map((line) => {
      const space = line.indexOf(' ');
      return { pid: Number(line.slice(0, space)), args: line.slice(space + 1) };
    });
}

const userData = mkdtempSync(join(tmpdir(), 'shipcheck-smoke-'));
mkdirSync(join(userData, 'home'), { recursive: true });
const logs = join(userData, 'logs');

const env = {};
for (const [key, value] of Object.entries(process.env)) {
  if (value !== undefined && !key.startsWith('SHIPCHECK_')) env[key] = value;
}
env.HOME = join(userData, 'home');
if (appImage) env.APPIMAGE_EXTRACT_AND_RUN = '1';

if (readOnlyRoot !== undefined) {
  // An installed package is not writable by its user (deb: /opt owned by root).
  spawnSync('chmod', ['-R', 'a-w', readOnlyRoot]);
}

console.log(`smoke ${name}: ${executable}`);
const started = Date.now();
const child = spawn(executable, ['--no-sandbox', '--disable-gpu', '--disable-dev-shm-usage', `--user-data-dir=${userData}`], {
  env,
  stdio: ['ignore', 'pipe', 'pipe'],
});
let output = '';
child.stdout.on('data', (chunk) => (output += chunk));
child.stderr.on('data', (chunk) => (output += chunk));
let exitCode;
const exited = new Promise((resolve) =>
  child.once('exit', (code, signal) => {
    exitCode = code ?? `signal ${signal}`;
    resolve();
  }),
);

try {
  // 1. ready
  let ready = false;
  while (Date.now() - started < READY_TIMEOUT_MS) {
    const log = read(join(logs, 'desktop.log'));
    if (/ supervisor status state=ready/.test(log)) {
      ready = true;
      break;
    }
    const failed = log.split('\n').find((line) => / supervisor status state=failed/.test(line));
    if (failed !== undefined) fail(`the backend failed: ${failed}`);
    if (exitCode !== undefined) fail(`the app exited with ${exitCode} before ready`);
    await sleep(500);
  }
  if (!ready) fail(`not ready after ${READY_TIMEOUT_MS / 1000} s`);
  console.log(`ok   ready after ${((Date.now() - started) / 1000).toFixed(1)} s`);

  // 2. the backend and the database run from the package
  const running = processes();
  const java = running.filter((p) => /\/backend\/jre\/bin\/java /.test(p.args) && /quarkus-run\.jar/.test(p.args));
  if (java.length !== 1) fail(`expected one java of the package, found ${java.length}`);
  const postgres = running.filter((p) => /\/backend\/postgres\/bin\/postgres( |$)/.test(p.args));
  if (postgres.length < 1) fail('no postgres of the package is running');
  if (!postgres.some((p) => p.args.includes(join(userData, 'data', 'postgres', 'data')))) fail('postgres does not run on the data folder');
  const backendLog = read(join(logs, 'backend.log'));
  if (!/embedded PostgreSQL 19/.test(backendLog)) fail('backend.log does not say the embedded PostgreSQL 19 started');
  const root = java[0].args.slice(0, java[0].args.indexOf('/backend/jre/bin/java'));
  console.log(`ok   java and postgres run from ${root}/backend`);

  // 2b. a real API path through the token: a project and a run over a folder, a zip and a zip whose entry
  //     name is not UTF-8, each until `completed`. The smoke is the same user as the app, so it reads the
  //     token and the port from the backend's own environment (/proc), as docs/desktop.md 12 says any
  //     same-user process can; the token is never printed.
  const env = Object.fromEntries(
    readFileSync(`/proc/${java[0].pid}/environ`, 'utf8')
      .split('\0')
      .filter(Boolean)
      .map((entry) => [entry.slice(0, entry.indexOf('=')), entry.slice(entry.indexOf('=') + 1)]),
  );
  const base = `http://127.0.0.1:${env.SHIPCHECK_PORT}/api/v1`;
  const call = async (method, path, body) => {
    const response = await fetch(base + path, {
      method,
      headers: { Authorization: `Bearer ${env.SHIPCHECK_SESSION_TOKEN}`, ...(body ? { 'Content-Type': 'application/json' } : {}) },
      body: body ? JSON.stringify(body) : undefined,
    });
    const text = await response.text();
    return { status: response.status, json: text ? JSON.parse(text) : undefined };
  };
  const inputs = join(userData, 'inputs');
  mkdirSync(join(inputs, 'folder'), { recursive: true });
  writeFileSync(join(inputs, 'folder', 'readme.txt'), 'a tiny build\n');
  writeFileSync(join(inputs, 'plain.zip'), tinyZip(Buffer.from('readme.txt'), 'a tiny build\n'));
  writeFileSync(join(inputs, 'latin1.zip'), tinyZip(Buffer.from([0x63, 0x61, 0x66, 0xe9, 0x2e, 0x74, 0x78, 0x74]), 'a tiny build\n'));
  const project = await call('POST', '/projects', { name: 'smoke' });
  if (project.status !== 201) fail(`POST /projects answered ${project.status}`);
  for (const [kind, file] of [['folder', 'folder'], ['zip', 'plain.zip'], ['zip', 'latin1.zip']]) {
    const created = await call('POST', `/projects/${project.json.id}/runs`, { input: { kind, path: join(inputs, file) } });
    if (created.status !== 202) fail(`POST runs (${file}) answered ${created.status} ${JSON.stringify(created.json?.code)}`);
    let status = created.json.status;
    for (let i = 0; i < 120 && status !== 'completed' && status !== 'failed'; i += 1) {
      await sleep(500);
      status = (await call('GET', `/runs/${created.json.id}`)).json.status;
    }
    if (status !== 'completed') fail(`the run over ${file} ended ${status}`);
    console.log(`ok   run over ${file} completed`);
  }
  if (!/Successfully applied \d+ migrations/.test(backendLog)) fail('backend.log does not show the Flyway migrations');

  // 3. one SIGTERM stops everything
  const stopAt = Date.now();
  // The AppImage runtime is a wrapper that does not forward signals: the signal goes to the Electron main process
  // inside the extracted tree, as the operating system would send it to the application.
  const main = appImage ? running.find((p) => p.args.startsWith(`${root.replace(/\/resources$/, "")}/shipcheck`) && !p.args.includes('--type=')) : undefined;
  if (appImage && main === undefined) fail('the Electron main process of the AppImage was not found');
  if (main !== undefined) process.kill(main.pid, 'SIGTERM');
  else child.kill('SIGTERM');
  await Promise.race([exited, sleep(STOP_TIMEOUT_MS)]);
  if (exitCode === undefined) fail(`the app did not exit within ${STOP_TIMEOUT_MS / 1000} s of SIGTERM`);
  if (exitCode !== 0) fail(`exit code ${exitCode} after SIGTERM`);
  console.log(`ok   exit 0 ${((Date.now() - stopAt) / 1000).toFixed(1)} s after SIGTERM`);
  await sleep(1000);
  const left = processes().filter(
    (p) => /\/backend\/jre\/bin\/java /.test(p.args) || /\/backend\/postgres\/bin\/postgres/.test(p.args),
  );
  if (left.length > 0) fail(`processes left after the exit: ${left.map((p) => `${p.pid} ${p.args}`).join('; ')}`);
  console.log('ok   no java and no postgres left');
  const logText = read(join(logs, 'desktop.log'));
  // SIGTERM reaches the stop ladder as a graceful quit (docs/desktop.md 6.2): reason=quit, backend exit 143.
  if (!/shutting down reason=quit/.test(logText)) fail('desktop.log does not show the graceful shutdown');
  if (!/the backend stopped by itself .*exitCode=(0|143)/.test(logText)) fail('desktop.log does not show the backend stopping with its stop request');
  console.log(`PASS ${name}`);
} catch (error) {
  console.error(`--- output of the app (last 4000 characters) ---\n${output.slice(-4000)}`);
  console.error(`--- desktop.log (tail) ---\n${read(join(logs, 'desktop.log')).split('\n').slice(-25).join('\n')}`);
  console.error(`--- backend.log (tail) ---\n${read(join(logs, 'backend.log')).split('\n').slice(-25).join('\n')}`);
  if (child.exitCode === null && child.signalCode === null) child.kill('SIGKILL');
  process.exitCode = 1;
}
