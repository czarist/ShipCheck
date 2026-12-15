'use strict';
// A fake of the ShipCheck backend for the desktop container, which has no JRE (docs/desktop.md 10.1,
// DECISIONS.md #25 point 5). It is a plain Node script that honors the observable contract points
// the supervisor relies on, and misbehaves on request so every branch of the lifecycle can be hit:
//
//   CP2/CP3  an invalid token, port or origin list: exit 78 before it listens
//   CP4      binds 127.0.0.1:<SHIPCHECK_PORT> only
//   CP5      GET /api/v1/health: 401 auth.token_missing without a token, 200 UP / 503 DOWN with it
//   CP7      CORS for the exact origin app://shipcheck (preflight methods as docs/api.md 0.2.0)
//   CP8      Host: the host part is exactly 127.0.0.1 or localhost, any port, or a name of
//            SHIPCHECK_ALLOWED_HOSTS (host names without a port, docs/api.md 0.1.1); else 403
//   CP9/CP10 stops on stdin EOF and on SIGTERM; both can be switched off
//   CP13     can print the token on purpose (to prove it is redacted)
//
// Behavior comes from the JSON in FAKE_BACKEND; what the script saw is written to `reportDir`
// (outside <userData>, so the tests may keep the token there). The token is never written to the
// request log.
const http = require('node:http');
const fs = require('node:fs');
const path = require('node:path');
const { spawn } = require('node:child_process');

const config = JSON.parse(process.env.FAKE_BACKEND || '{}');
const marker = process.argv.find((argument) => argument.startsWith('--marker=')) || '--marker=none';
const reportDir = config.reportDir;

function write(name, data) {
  if (reportDir) fs.writeFileSync(path.join(reportDir, name), typeof data === 'string' ? data : JSON.stringify(data));
}
function append(name, line) {
  if (reportDir) fs.appendFileSync(path.join(reportDir, name), `${line}\n`);
}

// ---- the PostgreSQL stand-in: a long-lived member of the backend's process group ----------------
if (process.argv.includes('--role=postgres')) {
  if (config.postgresIgnoresTerm) process.on('SIGTERM', () => undefined);
  else process.on('SIGTERM', () => process.exit(0));
  setInterval(() => undefined, 1000);
  return;
}

// ---- which spawn is this? (restarts and retries share the report folder) -------------------------
let spawnNumber = 1;
if (reportDir) {
  const counter = path.join(reportDir, 'spawns');
  try {
    spawnNumber = Number(fs.readFileSync(counter, 'utf8')) + 1;
  } catch {
    spawnNumber = 1;
  }
  fs.writeFileSync(counter, String(spawnNumber));
}

const token = process.env.SHIPCHECK_SESSION_TOKEN;
const portText = process.env.SHIPCHECK_PORT || '';
const port = Number(portText);
const origins = (process.env.SHIPCHECK_ALLOWED_ORIGINS || '')
  .split(',')
  .map((origin) => origin.trim())
  .filter(Boolean);
// Extra host names of the Docker development environment; 127.0.0.1 and localhost always match.
const allowedHosts = ['127.0.0.1', 'localhost'].concat(
  (process.env.SHIPCHECK_ALLOWED_HOSTS || '')
    .split(',')
    .map((host) => host.trim())
    .filter(Boolean),
);
// 127.0.0.1 unless a test needs another loopback address (127.0.0.2 stands for a Compose service
// name, D2b); nothing here listens on all interfaces.
const listenHost = config.listenHost || '127.0.0.1';

function describeProcess(address) {
  return {
    spawn: spawnNumber,
    pid: process.pid,
    ppid: process.ppid,
    argv: process.argv,
    cwd: process.cwd(),
    address,
    envNames: Object.keys(process.env).sort(),
    env: {
      SHIPCHECK_PORT: process.env.SHIPCHECK_PORT ?? null,
      SHIPCHECK_ALLOWED_ORIGINS: process.env.SHIPCHECK_ALLOWED_ORIGINS ?? null,
      SHIPCHECK_ALLOWED_HOSTS: process.env.SHIPCHECK_ALLOWED_HOSTS ?? null,
      SHIPCHECK_DATA_DIR: process.env.SHIPCHECK_DATA_DIR ?? null,
      QUARKUS_PROFILE: process.env.QUARKUS_PROFILE ?? null,
      HOME: process.env.HOME ?? null,
    },
    tokenLength: token ? token.length : 0,
    token: token ?? null,
  };
}

// ---- CP2, CP3: validate before anything is served ----------------------------------------------
if (!token || !/^[1-9][0-9]{0,4}$/.test(portText) || port < 1024 || port > 65535 || origins.length === 0 || origins.includes('*')) {
  write(`info-${spawnNumber}.json`, describeProcess(null));
  process.stderr.write('invalid configuration\n');
  process.exit(78);
}

if (config.failFirstSpawns && spawnNumber <= config.failFirstSpawns) {
  write(`info-${spawnNumber}.json`, describeProcess(null));
  process.stderr.write('simulated failure before the port is bound\n');
  process.exit(config.failExitCode ?? 1);
}

// ---- output, on purpose --------------------------------------------------------------------------
if (config.printToken) {
  console.log(`starting with token ${token}`);
  console.error(`Authorization: Bearer ${token}`);
  console.log(`SHIPCHECK_SESSION_TOKEN=${token}`);
  process.stdout.write(`no newline after ${token.slice(0, 20)}`);
  process.stdout.write(`${token.slice(20)} and then the rest\n`);
  console.log('héllo ünïcode ✓');
}
if (config.floodBytes) {
  const line = `${'x'.repeat(1023)}\n`;
  for (let written = 0; written < config.floodBytes; written += line.length) process.stdout.write(line);
}
console.log(`fake backend ${process.pid} started`);

// ---- a child of the backend, like PostgreSQL ------------------------------------------------------
let postgres;
if (config.postgres) {
  postgres = spawn(process.execPath, [__filename, '--role=postgres', marker], {
    stdio: 'ignore',
    env: process.env,
  });
  write(`postgres-${spawnNumber}.pid`, String(postgres.pid));
}

// ---- the server -----------------------------------------------------------------------------------
let upSince;
const cacheControl = config.cacheable ? 'public, max-age=3600' : 'no-store';

function respond(request, response, status, body, extra) {
  const headers = { 'Content-Type': 'application/json', 'Cache-Control': cacheControl, ...extra };
  const origin = request.headers.origin;
  if (origin && origins.includes(origin)) {
    headers['Access-Control-Allow-Origin'] = origin;
    headers['Vary'] = 'Origin';
  }
  response.writeHead(status, headers);
  response.end(body === undefined ? '' : JSON.stringify(body));
}

const server = http.createServer((request, response) => {
  const authorization = request.headers.authorization;
  const auth = authorization === undefined ? 'none' : authorization === `Bearer ${token}` ? 'valid' : 'invalid';
  append(
    'requests.jsonl',
    JSON.stringify({
      spawn: spawnNumber,
      method: request.method,
      url: request.url,
      host: request.headers.host,
      origin: request.headers.origin ?? null,
      auth,
      remote: request.socket.remoteAddress,
      local: request.socket.localAddress,
    }),
  );

  // docs/api.md 0.1.1: the host part of `Host` is exactly `127.0.0.1` or `localhost`, on any port,
  // or one of SHIPCHECK_ALLOWED_HOSTS (compared on the host part only).
  const host = String(request.headers.host || '');
  const hostPart = host.replace(/:[0-9]*$/, '');
  if (!allowedHosts.includes(hostPart)) {
    respond(request, response, 403, { code: 'request.host_not_allowed', params: {} });
    return;
  }
  if (request.method === 'OPTIONS') {
    const origin = request.headers.origin;
    if (origin && origins.includes(origin)) {
      response.writeHead(204, {
        'Access-Control-Allow-Origin': origin,
        'Access-Control-Allow-Methods': 'GET, POST, PATCH, DELETE, OPTIONS',
        'Access-Control-Allow-Headers': 'Authorization, Content-Type',
        'Access-Control-Max-Age': '600',
        'Cache-Control': 'no-store',
      });
    } else {
      response.writeHead(403, { 'Cache-Control': 'no-store' });
    }
    response.end();
    return;
  }

  const isHealth = request.url === '/api/v1/health';
  if (config.squatter && auth === 'none') {
    // An unrelated web server on the port: it answers anything, with a 404.
    respond(request, response, 404, { error: 'not here' });
    return;
  }
  if (config.healthWithoutToken && isHealth && auth === 'none') {
    respond(request, response, 200, { status: 'UP', checks: { database: 'UP' } });
    return;
  }
  if (auth === 'none') {
    respond(request, response, 401, { code: 'auth.token_missing', params: {} }, { 'WWW-Authenticate': 'Bearer' });
    return;
  }
  if (auth === 'invalid' || (config.rejectValidToken && isHealth)) {
    respond(request, response, 401, { code: 'auth.token_invalid', params: {} }, { 'WWW-Authenticate': 'Bearer' });
    return;
  }
  if (isHealth) {
    const down = config.neverUp || (upSince !== undefined && Date.now() - upSince < (config.healthDownMs || 0));
    if (down) {
      respond(request, response, 503, { status: 'DOWN', checks: { database: 'DOWN' } });
      return;
    }
    respond(request, response, 200, { status: 'UP', checks: { database: 'UP' } });
    if (config.crashSpawns && config.crashSpawns.includes(spawnNumber)) {
      setTimeout(() => crash(), config.crashAfterReadyMs ?? 50);
    }
    return;
  }
  if (request.url === '/api/v1/settings') {
    respond(request, response, 200, {
      language: 'en',
      ai: { enabled: false, baseUrl: null, model: null, apiKeyConfigured: false },
      settingsMarker: config.settingsMarker || 'SETTINGS-BODY-MARKER',
    });
    return;
  }
  respond(request, response, 404, { code: 'resource.not_found', params: {} });
});

function crash() {
  if (config.crashMode === 'exit0') process.exit(0);
  else if (config.crashMode === 'exit1') process.exit(1);
  else if (config.crashMode === 'exit78') process.exit(78);
  else if (config.crashMode === 'exit69') process.exit(69);
  else process.kill(process.pid, 'SIGKILL');
}

let stopping = false;
function shutdown(why) {
  if (stopping) return;
  stopping = true;
  append('events.log', `shutdown ${why} spawn=${spawnNumber}`);
  server.close();
  server.closeAllConnections();
  if (postgres) postgres.kill('SIGTERM');
  process.exit(0);
}

process.stdin.resume();
if (!config.ignoreStdinEof) {
  process.stdin.on('end', () => shutdown('stdin-eof'));
  process.stdin.on('close', () => shutdown('stdin-close'));
}
process.stdin.on('error', () => undefined);
if (config.ignoreSigterm) process.on('SIGTERM', () => append('events.log', `sigterm ignored spawn=${spawnNumber}`));
else process.on('SIGTERM', () => shutdown('sigterm'));

server.on('error', (error) => {
  process.stderr.write(`cannot bind: ${error.code}\n`);
  process.exit(1);
});
setTimeout(() => {
  server.listen(port, listenHost, () => {
    upSince = Date.now();
    write(`info-${spawnNumber}.json`, describeProcess(server.address()));
    console.log(`listening on ${listenHost}:${port}`);
  });
}, config.startDelayMs || 0);
