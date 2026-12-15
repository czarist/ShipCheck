// The headless `external` entry (task D2b, docs/desktop.md 2.1 and 10): it starts the real
// Electron app (`dist/main.js`, the production entry) in `external` mode against a backend that
// someone else runs (the Compose backend of X2), and exits 0 only when both of these hold:
//
//   1. the shell's supervisor reached `ready` (the two-phase health wait of section 3 passed), and
//   2. the real page, served as `app://shipcheck`, made its own `GET /api/v1/health` to the backend
//      and got 200 (so the CORS preflight passed: CP5 and CP7 with the real UI), and a preflight
//      for `PATCH /api/v1/settings` from that origin gets the answer of docs/api.md.
//
// Anything else exits with a code that names the reason (see EXIT below); the line on stderr
// carries the key, the status code and what to change. The session token is read from the
// environment only, handed to Electron through its environment only, and every line this script
// prints goes through `redact`, so it never appears in an output.
//
//   node scripts/external-check.mjs        (inside the desktop image, under Xvfb: `desktop-run external`)
//
// Everything with a decision in it is a plain function, tested without Electron
// (tests/unit/external-check.test.ts); the Electron and Playwright part is `openWithPlaywright`,
// proved against the fake backend (tests/functional/external-run.spec.ts).
import * as fs from 'node:fs';
import * as http from 'node:http';
import * as os from 'node:os';
import * as path from 'node:path';
import { StringDecoder } from 'node:string_decoder';
import { fileURLToPath, pathToFileURL } from 'node:url';

// The numbers of the contract this script shares with the shell (docs/desktop.md "Constants"). The
// script is plain Node outside the bundle and cannot import src/main/constants.ts without a warning on
// every run, so they are copied here, and tests/unit/external-check.test.ts compares each one with
// src/main/constants.ts.
export const ORIGIN = 'app://shipcheck';
export const CONTRACT = Object.freeze({
  PORT_MAX: 65535,
  START_TIMEOUT_MS: 60000,
  URL_MAX_CHARS: 2048,
  EXTERNAL_TOKEN_MAX_CHARS: 256,
});
const { PORT_MAX, START_TIMEOUT_MS, URL_MAX_CHARS, EXTERNAL_TOKEN_MAX_CHARS } = CONTRACT;

export const VAR_URL = 'SHIPCHECK_DESKTOP_BACKEND_URL';
export const VAR_TOKEN = 'SHIPCHECK_SESSION_TOKEN';
export const VAR_COMMAND = 'SHIPCHECK_DESKTOP_BACKEND_COMMAND';
export const VAR_RENDERER_DIR = 'SHIPCHECK_DESKTOP_RENDERER_DIR';
export const VAR_APP_DIR = 'SHIPCHECK_EXTERNAL_APP_DIR';
export const VAR_READY_MS = 'SHIPCHECK_EXTERNAL_READY_MS';
export const VAR_PAGE_MS = 'SHIPCHECK_EXTERNAL_PAGE_MS';
export const VAR_LAUNCH_MS = 'SHIPCHECK_EXTERNAL_LAUNCH_MS';

/**
 * The results, one key, one exit code and one cause each; the codes avoid 1 (an unexpected failure
 * of this script), 2, 64 (usage in container-run.sh), 69 and 78 (the backend's own exit codes), and
 * the shell's 126 and above. The meanings are plain text: desktop/README.md prints the same words
 * (with code formatting around identifiers) and a unit test compares the two.
 *
 * 25 and 26 are also what the page's own health call reports when it got the same refusal as the
 * probes (401 auth.token_invalid, 403 request.host_not_allowed): the cause is the same, so the code is.
 */
export const RESULTS = Object.freeze([
  { key: 'ok', exit: 0, meaning: 'the shell reached ready and the real page got 200 from GET /api/v1/health' },
  { key: 'internal_error', exit: 1, meaning: 'this script failed unexpectedly' },
  { key: 'config_invalid', exit: 20, meaning: 'the environment or the app folder of this run is unusable (nothing was started)' },
  { key: 'electron_failed', exit: 21, meaning: 'Electron did not start, closed early, or did not report a status' },
  { key: 'backend_unreachable', exit: 22, meaning: 'no HTTP answer from the backend (refused, host name unknown, timeout)' },
  { key: 'backend_not_ready', exit: 23, meaning: 'the backend answers but never reported UP (5xx or 503 DOWN) within the budget' },
  {
    key: 'backend_mismatch',
    exit: 24,
    meaning: 'what answers is not the ShipCheck backend of docs/api.md: a status or code the contract does not allow, such as a 403 other than request.host_not_allowed',
  },
  {
    key: 'token_rejected',
    exit: 25,
    meaning: "401 auth.token_invalid for the session token, also when the page's own call got the same refusal: SHIPCHECK_SESSION_TOKEN differs from the backend token",
  },
  {
    key: 'host_refused',
    exit: 26,
    meaning: "403 request.host_not_allowed, also when the page's own call or the preflight got the same refusal: the service name is not in SHIPCHECK_ALLOWED_HOSTS of the backend",
  },
  {
    key: 'origin_refused',
    exit: 27,
    meaning: 'the CORS preflight from app://shipcheck is refused (403, or a 2xx without exactly that Access-Control-Allow-Origin): the origin is not in SHIPCHECK_ALLOWED_ORIGINS of the backend',
  },
  {
    key: 'page_call_failed',
    exit: 28,
    meaning: "the page's own health call got another status or code, ran at another origin than app://shipcheck, or failed in the browser while the preflight probe passes",
  },
  { key: 'page_call_missing', exit: 29, meaning: 'the page made no health call within the budget' },
  {
    key: 'preflight_mismatch',
    exit: 30,
    meaning: 'the CORS preflight answer is not the documented one (another status than 204, or PATCH, authorization or content-type not allowed) although the origin is not refused',
  },
]);

/** key -> exit code. */
export const EXIT = Object.freeze(Object.fromEntries(RESULTS.map((result) => [result.key, result.exit])));

export const DEFAULTS = Object.freeze({
  /** From the start of the app until the shell reports `ready` or `failed`: the start budget of the contract plus a margin. */
  readyMs: START_TIMEOUT_MS + 10_000,
  /** After `ready`: reload the window and wait for the page's own health call. */
  pageMs: 20_000,
  /** Until Electron has created its first window. */
  launchMs: 60_000,
});
export const BUDGET_MIN_MS = 500;
export const BUDGET_MAX_MS = 600_000;

const PROBE_TIMEOUT_MS = 3000;
const BODY_LIMIT = 8192;
const HEALTH_PATH = '/api/v1/health';
const PREFLIGHT_PATH = '/api/v1/settings';

// ---- configuration ---------------------------------------------------------------------------

// `http://<host>:<port>` and nothing else: the pattern of src/main/backend/config.ts (a unit test
// keeps the two in agreement).
const URL_PATTERN = /^http:\/\/([A-Za-z0-9](?:[A-Za-z0-9._-]*[A-Za-z0-9])?|\[[0-9A-Fa-f:.]+\]):([1-9][0-9]{0,4})$/;

export function parseBackendUrl(raw) {
  if (typeof raw !== 'string' || raw.length > URL_MAX_CHARS) return undefined;
  const match = URL_PATTERN.exec(raw);
  if (match === null) return undefined;
  const port = Number(match[2]);
  if (port < 1 || port > PORT_MAX) return undefined;
  const host = match[1];
  return { origin: raw, hostname: host.startsWith('[') ? host.slice(1, -1) : host, port };
}

export function isValidToken(token) {
  return typeof token === 'string' && token.length > 0 && token.length <= EXTERNAL_TOKEN_MAX_CHARS && /^[\x21-\x7e]+$/.test(token);
}

function readBudget(env, name, fallback, problems) {
  const raw = env[name];
  if (raw === undefined || raw === '') return fallback;
  const value = /^[0-9]{1,9}$/.test(raw) ? Number(raw) : Number.NaN;
  if (!(value >= BUDGET_MIN_MS && value <= BUDGET_MAX_MS)) {
    problems.push(`${name} must be a whole number of milliseconds from ${BUDGET_MIN_MS} to ${BUDGET_MAX_MS}`);
    return fallback;
  }
  return value;
}

/**
 * Reads the run's configuration from the environment. Problems name variables, never their values.
 * An unset variable and an empty one are the same (Compose passes an empty string for an unset
 * optional one).
 *
 * @returns {{ ok: true, config: object } | { ok: false, problems: string[] }}
 */
export function parseConfig(env, defaults) {
  const problems = [];
  const read = (name) => (env[name] === undefined || env[name] === '' ? undefined : env[name]);

  const rawUrl = read(VAR_URL);
  let target;
  if (rawUrl === undefined) problems.push(`${VAR_URL} is not set (http://<host>:<port>, e.g. http://backend:8080)`);
  else {
    target = parseBackendUrl(rawUrl);
    if (target === undefined) problems.push(`${VAR_URL} is not http://<host>:<port> (no path, query, user info or trailing slash)`);
  }

  const token = read(VAR_TOKEN);
  if (token === undefined) problems.push(`${VAR_TOKEN} is not set (the token the backend runs with)`);
  else if (!isValidToken(token)) {
    problems.push(`${VAR_TOKEN} is not a valid token (1 to ${EXTERNAL_TOKEN_MAX_CHARS} printable ASCII characters, no spaces)`);
  }

  const readyMs = readBudget(env, VAR_READY_MS, DEFAULTS.readyMs, problems);
  const pageMs = readBudget(env, VAR_PAGE_MS, DEFAULTS.pageMs, problems);
  const launchMs = readBudget(env, VAR_LAUNCH_MS, DEFAULTS.launchMs, problems);

  const appDir = path.resolve(read(VAR_APP_DIR) ?? defaults.appDir);
  const rendererDir = path.resolve(read(VAR_RENDERER_DIR) ?? path.join(appDir, 'renderer'));

  if (problems.length > 0 || target === undefined || token === undefined) return { ok: false, problems };

  // The app is always started in `external` mode: a stray spawn-dev command would be a conflict.
  const electronEnv = {};
  for (const [name, value] of Object.entries(env)) {
    if (value !== undefined && name !== VAR_COMMAND) electronEnv[name] = value;
  }
  return { ok: true, config: { ...target, token, appDir, rendererDir, readyMs, pageMs, launchMs, electronEnv } };
}

/** What the app folder must hold to start; problems name paths, never secrets. */
export function checkApp(config, fsApi = fs) {
  const problems = [];
  const need = (file, hint) => {
    if (!fsApi.existsSync(file)) problems.push(`${file} is missing (${hint})`);
  };
  need(path.join(config.appDir, 'package.json'), 'the app folder is not the desktop lane folder');
  need(path.join(config.appDir, 'dist', 'main.js'), 'run node scripts/build.mjs');
  need(path.join(config.appDir, 'dist', 'preload.js'), 'run node scripts/build.mjs');
  need(path.join(config.rendererDir, 'index.html'), 'the frontend production build: run make -C frontend build');
  return problems;
}

// ---- output ----------------------------------------------------------------------------------

/**
 * Every spelling of the token an output could carry: as it is, percent-encoded (a URL or a query
 * string), and as the inside of a JSON string (escaped quotes and backslashes); longest first, so a
 * longer spelling is not left half replaced by a shorter one.
 */
function tokenForms(token) {
  if (!token) return [];
  const forms = new Set([token, encodeURIComponent(token), JSON.stringify(token).slice(1, -1)]);
  return [...forms].sort((a, b) => b.length - a.length);
}

/**
 * The session token (in the forms of `tokenForms`), `Bearer <anything>` and
 * `SHIPCHECK_SESSION_TOKEN=<anything>` never leave this script.
 */
export function redact(text, token) {
  let out = String(text);
  for (const form of tokenForms(token)) out = out.split(form).join('[redacted]');
  return out
    .replace(/Bearer\s+\S+/gi, 'Bearer [redacted]')
    .replace(/SHIPCHECK_SESSION_TOKEN=\S*/g, 'SHIPCHECK_SESSION_TOKEN=[redacted]');
}

/** Lines to stdout (progress) and stderr (the verdict and the log tail), all redacted. */
export function createReporter({ out, err, token }) {
  const clean = (line) => redact(line, token);
  return {
    info: (line) => out(`external-check: ${clean(line)}\n`),
    fail: (line) => err(`external-check: ${clean(line)}\n`),
    tail: (lines) => {
      for (const line of lines) err(`external-check: log> ${clean(line)}\n`);
    },
  };
}

/** Text with no newline for this long is passed on anyway, keeping `PENDING_KEEP` characters back. */
const PENDING_LIMIT = 65_536;
const PENDING_KEEP = 2048;

/**
 * A writer that redacts across chunk boundaries: text is held back until a newline, so a token
 * split between two writes is whole when it is redacted. `flush` passes the rest on. A line that
 * stays open past `PENDING_LIMIT` characters is passed on up to its last `PENDING_KEEP` characters
 * (more than any token form), which stay in the buffer.
 */
export function createRedactingWriter(write, token) {
  const decoder = new StringDecoder('utf8');
  let pending = '';
  const emit = (text) => {
    if (text !== '') write(redact(text, token));
  };
  return {
    write(chunk) {
      pending += typeof chunk === 'string' ? chunk : decoder.write(Buffer.from(chunk));
      const cut = pending.lastIndexOf('\n');
      if (cut >= 0) {
        emit(pending.slice(0, cut + 1));
        pending = pending.slice(cut + 1);
      }
      if (pending.length > PENDING_LIMIT) {
        emit(pending.slice(0, pending.length - PENDING_KEEP));
        pending = pending.slice(pending.length - PENDING_KEEP);
      }
    },
    flush() {
      pending += decoder.end();
      emit(pending);
      pending = '';
    },
  };
}

/**
 * Puts a redacting writer in front of `proc.stdout` and `proc.stderr`, so whatever else writes
 * there (a Node warning, an error that reaches the top) is redacted too. Returns the original
 * writers for this script's own, already redacted, lines, and `flush`.
 */
export function guardOutput(proc, token) {
  const guarded = ['stdout', 'stderr'].map((name) => {
    const stream = proc[name];
    const original = stream.write.bind(stream);
    const writer = createRedactingWriter((text) => original(text), token);
    stream.write = (chunk, encoding, callback) => {
      writer.write(chunk);
      const done = typeof encoding === 'function' ? encoding : callback;
      if (typeof done === 'function') done();
      return true;
    };
    return { original: (text) => original(text), writer };
  });
  return {
    out: guarded[0].original,
    err: guarded[1].original,
    flush() {
      for (const { writer } of guarded) writer.flush();
    },
  };
}

/**
 * An exception or a rejected promise nobody handled is an `internal_error` (exit 1), printed through
 * the redacting reporter, never Node's own dump of the error and its stack.
 */
export function installCrashHandlers({ proc, reporter, exit }) {
  let crashed = false;
  const crash = (kind) => (error) => {
    if (crashed) return;
    crashed = true;
    try {
      reporter.fail(`FAILED internal_error (exit ${EXIT.internal_error}): ${kind}: ${message(error)}`);
      if (error instanceof Error && typeof error.stack === 'string') reporter.tail(lastLines(error.stack, 6));
    } finally {
      exit(EXIT.internal_error);
    }
  };
  proc.on('uncaughtException', crash('uncaught exception'));
  proc.on('unhandledRejection', crash('unhandled rejection'));
}

// ---- talking to the backend ------------------------------------------------------------------

/** A short word for what a failed request says (`error.code` of Node's network errors). */
export function reasonOf(error) {
  const code = error && typeof error === 'object' && 'code' in error ? String(error.code) : '';
  if (code === 'ECONNREFUSED') return 'refused';
  if (code === 'ENOTFOUND' || code === 'EAI_AGAIN') return 'dns';
  if (code === 'ECONNRESET') return 'reset';
  if (code === 'EHOSTUNREACH' || code === 'ENETUNREACH') return 'unreachable';
  return code === '' ? 'error' : `error:${code}`;
}

/**
 * One request: `{ ok: true, status, headers, body }`, or `{ ok: false, reason }` when nothing
 * answered. Redirects are not followed and no connection is reused.
 */
export function httpRequest({ hostname, port, method, path: requestPath, headers = {}, timeoutMs = PROBE_TIMEOUT_MS }) {
  return new Promise((resolve) => {
    let settled = false;
    const settle = (value) => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      resolve(value);
    };
    const request = http.request({ host: hostname, port, method, path: requestPath, headers, agent: false });
    const timer = setTimeout(() => {
      request.destroy();
      settle({ ok: false, reason: 'timeout' });
    }, timeoutMs);
    request.on('response', (response) => {
      const chunks = [];
      let size = 0;
      response.on('data', (chunk) => {
        size += chunk.length;
        if (size <= BODY_LIMIT) chunks.push(chunk);
      });
      response.on('end', () =>
        settle({ ok: true, status: response.statusCode ?? 0, headers: response.headers, body: Buffer.concat(chunks).toString('utf8') }),
      );
      response.on('error', (error) => settle({ ok: false, reason: reasonOf(error) }));
    });
    request.on('error', (error) => settle({ ok: false, reason: reasonOf(error) }));
    request.end();
  });
}

function header(headers, name) {
  const value = headers?.[name];
  return Array.isArray(value) ? value.join(', ') : value;
}

/** What an answer says, without its body: the status, the error code, the health state, the CORS headers. */
export function describeAnswer(result) {
  if (!result.ok) return { kind: 'network', reason: result.reason };
  let json;
  try {
    json = JSON.parse(result.body);
  } catch {
    json = undefined;
  }
  const field = (name) => (json && typeof json === 'object' && typeof json[name] === 'string' ? json[name] : undefined);
  return {
    kind: 'http',
    status: result.status,
    code: field('code'),
    state: field('status'),
    allowOrigin: header(result.headers, 'access-control-allow-origin'),
    allowMethods: header(result.headers, 'access-control-allow-methods'),
    allowHeaders: header(result.headers, 'access-control-allow-headers'),
  };
}

/**
 * The two-phase probe of section 3, for a diagnosis: first without credentials, and only when the
 * server showed it enforces the token (401 `auth.token_missing`) with the token.
 */
export async function probeHealth(config, request) {
  const base = { hostname: config.hostname, port: config.port, method: 'GET', path: HEALTH_PATH };
  const phase1 = describeAnswer(await request({ ...base, headers: { Accept: 'application/json' } }));
  if (phase1.kind === 'http' && phase1.status === 401 && phase1.code === 'auth.token_missing') {
    const phase2 = describeAnswer(
      await request({ ...base, headers: { Accept: 'application/json', Authorization: `Bearer ${config.token}` } }),
    );
    return { phase1, phase2 };
  }
  return { phase1 };
}

const csv = (value) =>
  String(value ?? '')
    .split(',')
    .map((part) => part.trim().toLowerCase())
    .filter((part) => part !== '');

/**
 * CP7: `OPTIONS /api/v1/settings` from `app://shipcheck` asking for PATCH with `authorization,content-type`
 * must get 204 with `Access-Control-Allow-Origin` exactly the origin, and the method and headers allowed.
 */
export async function probePreflight(config, request) {
  const answer = describeAnswer(
    await request({
      hostname: config.hostname,
      port: config.port,
      method: 'OPTIONS',
      path: PREFLIGHT_PATH,
      headers: {
        Origin: ORIGIN,
        'Access-Control-Request-Method': 'PATCH',
        'Access-Control-Request-Headers': 'authorization,content-type',
      },
    }),
  );
  if (answer.kind !== 'http') return { ...answer, ok: false };
  const methods = csv(answer.allowMethods).map((method) => method.toUpperCase());
  const headers = csv(answer.allowHeaders);
  const ok =
    answer.status === 204 &&
    answer.allowOrigin === ORIGIN &&
    methods.includes('PATCH') &&
    headers.includes('authorization') &&
    headers.includes('content-type');
  return { ...answer, ok };
}

// ---- verdicts --------------------------------------------------------------------------------

export function verdict(key, detail) {
  const result = RESULTS.find((entry) => entry.key === key);
  if (result === undefined) throw new Error(`unknown result key ${key}`);
  return { key, exit: result.exit, detail };
}

const REASONS = {
  refused: 'connection refused',
  dns: 'the host name does not resolve',
  timeout: 'no answer before the timeout',
  reset: 'connection reset',
  unreachable: 'host or network unreachable',
};
const reasonText = (reason) => REASONS[reason] ?? reason;
const codeText = (answer) => (answer.code === undefined ? '' : ` ${answer.code}`);

// The error codes of docs/api.md the verdicts rest on. Only these exact answers name a cause: a 401
// or a 403 with any other code is a backend that is not the one of the contract (24).
const CODE_TOKEN_MISSING = 'auth.token_missing';
const CODE_TOKEN_INVALID = 'auth.token_invalid';
const CODE_HOST_REFUSED = 'request.host_not_allowed';

const hostAdvice = (config) => `add the host name ${config.hostname} to SHIPCHECK_ALLOWED_HOSTS of the backend`;

/**
 * Reads a health probe like the two phases of section 3 do: `undefined` when the backend is
 * healthy for this token, otherwise the verdict that names what is wrong. One code, one cause:
 * 25 is a 401 `auth.token_invalid` and 26 a 403 `request.host_not_allowed`, nothing else; every
 * other unexpected status or code is 24.
 */
export function classifyHealthProbe(probe, config) {
  const { phase1, phase2 } = probe;
  const where = `${config.origin}${HEALTH_PATH}`;
  if (phase1.kind === 'network') {
    return verdict('backend_unreachable', `no answer from ${where}: ${reasonText(phase1.reason)}`);
  }
  if (phase1.status === 403 && phase1.code === CODE_HOST_REFUSED) {
    return verdict('host_refused', `${where} answered 403 ${phase1.code}: ${hostAdvice(config)}`);
  }
  if (phase1.status >= 500) {
    return verdict('backend_not_ready', `${where} answered ${phase1.status} without credentials: the backend is not up`);
  }
  if (phase1.status === 401 && phase1.code === CODE_TOKEN_MISSING && phase2 !== undefined) {
    if (phase2.kind === 'network') {
      return verdict('backend_unreachable', `no answer from ${where} with the token: ${reasonText(phase2.reason)}`);
    }
    if (phase2.status === 200 && phase2.state === 'UP') return undefined;
    if (phase2.status === 401 && phase2.code === CODE_TOKEN_INVALID) {
      return verdict(
        'token_rejected',
        `${where} answered 401 ${phase2.code} to the session token: ${VAR_TOKEN} here is not the token the backend runs with`,
      );
    }
    if (phase2.status === 403 && phase2.code === CODE_HOST_REFUSED) {
      return verdict('host_refused', `${where} answered 403 ${phase2.code} with the token: ${hostAdvice(config)}`);
    }
    if (phase2.status >= 500) {
      return verdict('backend_not_ready', `${where} answered ${phase2.status}${phase2.state ? ` ${phase2.state}` : ''} with the token: the backend is not up`);
    }
    return verdict('backend_mismatch', `${where} answered ${phase2.status}${codeText(phase2)} with the token (expected 200 UP)`);
  }
  return verdict(
    'backend_mismatch',
    `${where} answered ${phase1.status}${codeText(phase1)} without credentials (expected 401 ${CODE_TOKEN_MISSING}): this is not the ShipCheck backend`,
  );
}

/**
 * `undefined` when the preflight is as CP7 says, otherwise the verdict. 27 is the origin refused
 * (403, or a 2xx without exactly `app://shipcheck` in Access-Control-Allow-Origin); an answer that is
 * not refusing but not the documented one either (another status, not 204, PATCH, authorization or
 * content-type missing) is 30.
 */
export function classifyPreflight(pre, config) {
  if (pre.ok) return undefined;
  const where = `OPTIONS ${config.origin}${PREFLIGHT_PATH}`;
  if (pre.kind === 'network') {
    return verdict('backend_unreachable', `no answer to the CORS preflight ${where}: ${reasonText(pre.reason)}`);
  }
  if (pre.status === 403 && pre.code === CODE_HOST_REFUSED) {
    return verdict('host_refused', `the CORS preflight ${where} answered 403 ${pre.code}: ${hostAdvice(config)}`);
  }
  const seen = `status ${pre.status}, allow-origin ${pre.allowOrigin ?? 'none'}, allow-methods ${pre.allowMethods ?? 'none'}, allow-headers ${pre.allowHeaders ?? 'none'}`;
  const succeeded = pre.status >= 200 && pre.status < 300;
  if (pre.status === 403 || (succeeded && pre.allowOrigin !== ORIGIN)) {
    return verdict(
      'origin_refused',
      `the CORS preflight from ${ORIGIN} to ${where} does not allow the origin (${seen}): add ${ORIGIN} to SHIPCHECK_ALLOWED_ORIGINS of the backend`,
    );
  }
  return verdict(
    'preflight_mismatch',
    `the CORS preflight from ${ORIGIN} to ${where} is not what docs/api.md says (204, allow-origin exactly ${ORIGIN}, PATCH, authorization and content-type): ${seen}`,
  );
}

/** The shell reported `failed`, or never reported a final status: what does the backend say? */
export function verdictForShell(shell, probe, config) {
  if (shell.kind === 'status' && shell.status.state === 'failed') {
    const { code, params } = shell.status;
    if (code === 'backend.config_invalid') {
      return verdict('config_invalid', `the shell rejected the configuration (${code}): check ${VAR_URL} and ${VAR_TOKEN}`);
    }
    if (code === 'backend.start_timeout' || code === 'backend.contract_mismatch') {
      const found = classifyHealthProbe(probe, config);
      if (found !== undefined) return found;
      // The backend looks healthy now: fall back to what the shell saw. Only the shell's status is
      // known here (no error code), which names no cause, so a contract mismatch is 24.
      if (code === 'backend.start_timeout') {
        return verdict('backend_not_ready', `the shell gave up after ${params?.seconds ?? '?'} s (${code}) but the backend answers now`);
      }
      return verdict('backend_mismatch', `the shell saw status ${params?.status ?? '?'} from the backend (${code}) but the backend answers now`);
    }
    return verdict('electron_failed', `the shell reported an unexpected failure: ${code}`);
  }
  // No final status inside the budget.
  const found = classifyHealthProbe(probe, config);
  if (found !== undefined) return found;
  const last = shell.kind === 'timeout' && shell.last ? shell.last.state : 'none';
  return verdict('electron_failed', `the shell did not report ready within ${config.readyMs} ms (last status: ${last}) although the backend answers`);
}

/** The preflight verdict when it names a refusal that explains a failed page call (unreachable, host, origin). */
function refusalOfPreflight(pre, config) {
  const found = classifyPreflight(pre, config);
  return found !== undefined && ['backend_unreachable', 'host_refused', 'origin_refused'].includes(found.key) ? found : undefined;
}

/**
 * What the real page's health call and the CP7 probe say together. The page's own 401
 * `auth.token_invalid` and 403 `request.host_not_allowed` are the same refusals as the probes' and
 * keep their codes (25, 26); any other status or code of the page's call is 28, unless the preflight
 * probe shows a refusal that explains it.
 */
export function verdictForPage(page, pre, config) {
  const target = `GET ${config.origin}${HEALTH_PATH}`;
  if (page.kind === 'response') {
    if (page.pageOrigin !== ORIGIN) {
      return verdict('page_call_failed', `the page that made the call ran at ${page.pageOrigin}, not ${ORIGIN}`);
    }
    if (page.status === 401 && page.code === CODE_TOKEN_INVALID) {
      return verdict(
        'token_rejected',
        `the page's own ${target} got 401 ${page.code}: the token the shell gave the page is not the one the backend runs with`,
      );
    }
    if (page.status === 403 && page.code === CODE_HOST_REFUSED) {
      return verdict('host_refused', `the page's own ${target} got 403 ${page.code}: ${hostAdvice(config)}`);
    }
    if (page.status === 200) return classifyPreflight(pre, config) ?? verdict('ok', `${target} answered 200 to the page at ${ORIGIN}`);
    return (
      refusalOfPreflight(pre, config) ??
      verdict('page_call_failed', `the page's own ${target} got ${page.status}${codeText(page)}, not 200`)
    );
  }
  if (page.kind === 'failed') {
    return (
      classifyPreflight(pre, config) ??
      verdict('page_call_failed', `the page's own ${target} failed in the browser (${page.error}) although the preflight probe passes`)
    );
  }
  return verdict('page_call_missing', `the page made no ${target} within ${config.pageMs} ms after the shell was ready`);
}

// ---- the run ---------------------------------------------------------------------------------

const message = (error) => (error instanceof Error ? error.message : String(error));

/**
 * The whole check, with the three things that touch the world injected: `open(config)` returns the
 * driver of a started app, `request` talks HTTP to the backend, `reporter` prints.
 * Resolves with the exit code; never rejects.
 *
 * A driver has: `waitForShell(ms)` -> `{ kind: 'status', status } | { kind: 'timeout', last } | { kind: 'no_api' }`,
 * `observePageHealth(ms)` -> `{ kind: 'response', status, pageOrigin, code? } | { kind: 'failed', error } | { kind: 'none' }`
 * (`code` is the error code of a 401 or 403 body),
 * `logTail()` -> string[], `close()`.
 */
export async function runCheck(config, deps) {
  const { reporter } = deps;
  reporter.info(`backend ${config.origin}, app ${config.appDir}`);

  let driver;
  try {
    driver = await deps.open(config);
  } catch (error) {
    return finish(verdict('electron_failed', `Electron did not start: ${message(error)}`), undefined, reporter);
  }

  let result;
  try {
    result = await check(config, driver, deps);
  } catch (error) {
    result = verdict('electron_failed', `the app stopped answering the check: ${message(error)}`);
  }
  return finish(result, driver, reporter);
}

async function check(config, driver, deps) {
  const { reporter, request } = deps;

  const shell = await driver.waitForShell(config.readyMs);
  if (shell.kind === 'no_api') return verdict('electron_failed', 'the page has no window.shipcheckDesktop: the preload did not run');
  if (shell.kind === 'status') {
    reporter.info(`shell status ${shell.status.state}${shell.status.state === 'failed' ? ` ${shell.status.code}` : ''}`);
  }
  if (!(shell.kind === 'status' && shell.status.state === 'ready')) {
    const probe = await probeHealth(config, request);
    return verdictForShell(shell, probe, config);
  }

  const page = await driver.observePageHealth(config.pageMs);
  reporter.info(
    page.kind === 'response'
      ? `page call GET ${config.origin}${HEALTH_PATH} -> ${page.status}${codeText(page)} from ${page.pageOrigin}`
      : page.kind === 'failed'
        ? `page call GET ${config.origin}${HEALTH_PATH} failed in the browser: ${page.error}`
        : `page call GET ${config.origin}${HEALTH_PATH} not seen within ${config.pageMs} ms`,
  );
  const pre = await probePreflight(config, request);
  reporter.info(
    pre.kind === 'http'
      ? `CORS preflight OPTIONS ${PREFLIGHT_PATH} from ${ORIGIN} -> ${pre.status}, allow-origin ${pre.allowOrigin ?? 'none'}`
      : `CORS preflight OPTIONS ${PREFLIGHT_PATH} from ${ORIGIN}: no answer (${reasonText(pre.reason)})`,
  );
  return verdictForPage(page, pre, config);
}

async function finish(result, driver, reporter) {
  if (result.key === 'ok') {
    reporter.info(`ok (exit ${result.exit}): the shell reached ready and ${result.detail}`);
  } else {
    reporter.fail(`FAILED ${result.key} (exit ${result.exit}): ${result.detail}`);
    if (driver !== undefined) {
      try {
        reporter.tail(await driver.logTail());
      } catch {
        // the log is a courtesy
      }
    }
  }
  if (driver !== undefined) {
    try {
      await driver.close();
    } catch {
      // the process is killed by the caller's exit
    }
  }
  return result.exit;
}

// ---- Electron through Playwright -------------------------------------------------------------

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

/**
 * `<origin>/api/v1/health` of the backend, however the URL was spelled: both are parsed, so the
 * case of the host and a default port (`:80`) do not matter.
 */
export function isHealthUrl(url, origin) {
  try {
    const parsed = new URL(url);
    return parsed.protocol === 'http:' && parsed.origin === new URL(origin).origin && parsed.pathname === HEALTH_PATH;
  } catch {
    return false;
  }
}

/** The `code` of an error body (401, 403), bounded in time and size; `undefined` when there is none. */
async function codeOfResponse(response) {
  try {
    const text = await Promise.race([response.text(), sleep(2000).then(() => '')]);
    const json = JSON.parse(text.slice(0, BODY_LIMIT));
    return json !== null && typeof json === 'object' && typeof json.code === 'string' ? json.code : undefined;
  } catch {
    return undefined;
  }
}

/** `app://shipcheck` for `app://shipcheck/index.html` (`URL.origin` is "null" for a custom scheme). */
export function originOfPage(url) {
  try {
    const parsed = new URL(url);
    return `${parsed.protocol}//${parsed.host}`;
  } catch {
    return String(url);
  }
}

/** The last `count` non-empty lines of a text. */
export function lastLines(text, count) {
  return text
    .split('\n')
    .filter((line) => line.trim() !== '')
    .slice(-count);
}

/** Chromium flags a container needs; the `webPreferences` of the window stay as production sets them. */
export const CHROMIUM_FLAGS = ['--no-sandbox', '--disable-gpu', '--disable-dev-shm-usage'];

/**
 * Starts `dist/main.js` of `config.appDir` with the real Electron, attaches Playwright and returns
 * the driver `runCheck` uses. The token travels in the environment only; the user-data folder is a
 * private temporary one, so no other instance's lock or profile is involved.
 */
export async function openWithPlaywright(config) {
  const { _electron } = await import('@playwright/test');
  const userData = fs.mkdtempSync(path.join(os.tmpdir(), 'shipcheck-external-'));
  let app;
  try {
    app = await _electron.launch({
      args: [config.appDir, ...CHROMIUM_FLAGS, `--user-data-dir=${userData}`],
      env: config.electronEnv,
      cwd: config.appDir,
      timeout: config.launchMs,
    });
  } catch (error) {
    fs.rmSync(userData, { recursive: true, force: true });
    throw error;
  }
  const child = app.process();
  const page = await app.firstWindow({ timeout: config.launchMs });
  await page.waitForLoadState('domcontentloaded');

  return {
    async waitForShell(ms) {
      const waiting = page
        .evaluate(
          () =>
            new Promise((resolve) => {
              const api = window.shipcheckDesktop;
              if (!api) {
                resolve({ kind: 'no_api' });
                return;
              }
              const off = api.onBackendStatus((status) => {
                window.__externalCheckLast = status;
                if (status.state === 'ready' || status.state === 'failed') {
                  off();
                  resolve({ kind: 'status', status });
                }
              });
            }),
        )
        .catch((error) => {
          throw new Error(`the page could not be read: ${message(error)}`);
        });
      waiting.catch(() => undefined); // when the timer wins, a later reload must not become an unhandled rejection
      const outcome = await Promise.race([waiting, sleep(ms).then(() => ({ kind: 'timeout' }))]);
      if (outcome.kind !== 'timeout') return outcome;
      const last = await page.evaluate(() => window.__externalCheckLast).catch(() => undefined);
      return { kind: 'timeout', last };
    },

    async observePageHealth(ms) {
      let settle;
      const seen = new Promise((resolve) => {
        settle = resolve;
      });
      const onResponse = (response) => {
        if (!isHealthUrl(response.url(), config.origin)) return;
        const status = response.status();
        const pageOrigin = originOfPage(page.url());
        // The error code of a refusal tells a rejected token or host from any other 401 or 403.
        const code = status === 401 || status === 403 ? codeOfResponse(response) : Promise.resolve(undefined);
        code.then((value) => settle({ kind: 'response', status, pageOrigin, code: value }));
      };
      const onFailed = (failedRequest) => {
        const error = failedRequest.failure()?.errorText ?? 'unknown';
        // The reload below aborts what the old document still had in flight: that is not the page's verdict.
        if (isHealthUrl(failedRequest.url(), config.origin) && !/ERR_ABORTED/.test(error)) settle({ kind: 'failed', error });
      };
      page.on('response', onResponse);
      page.on('requestfailed', onFailed);
      try {
        // The first load may have made its call before this check was listening: load the page once
        // more, armed, so the page's own call is observed from its very beginning.
        await page.reload({ waitUntil: 'domcontentloaded' });
        return await Promise.race([seen, sleep(ms).then(() => ({ kind: 'none' }))]);
      } finally {
        page.off('response', onResponse);
        page.off('requestfailed', onFailed);
      }
    },

    async logTail() {
      const file = path.join(userData, 'logs', 'desktop.log');
      return fs.existsSync(file) ? lastLines(fs.readFileSync(file, 'utf8'), 25) : [];
    },

    async close() {
      try {
        await Promise.race([app.close().catch(() => undefined), sleep(10_000)]);
        if (child.exitCode === null && child.signalCode === null) child.kill('SIGKILL');
      } finally {
        fs.rmSync(userData, { recursive: true, force: true });
      }
    },
  };
}

// ---- entry -----------------------------------------------------------------------------------

/** Runs the check with the process environment; resolves with the exit code. */
export async function main(env, io = {}) {
  const out = io.out ?? ((text) => process.stdout.write(text));
  const err = io.err ?? ((text) => process.stderr.write(text));
  const defaultAppDir = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
  const parsed = parseConfig(env, { appDir: defaultAppDir });
  const reporter = createReporter({ out, err, token: env[VAR_TOKEN] });
  if (!parsed.ok) {
    for (const problem of parsed.problems) reporter.fail(`FAILED config_invalid (exit ${EXIT.config_invalid}): ${problem}`);
    return EXIT.config_invalid;
  }
  const problems = checkApp(parsed.config, io.fs ?? fs);
  if (problems.length > 0) {
    for (const problem of problems) reporter.fail(`FAILED config_invalid (exit ${EXIT.config_invalid}): ${problem}`);
    return EXIT.config_invalid;
  }
  return runCheck(parsed.config, {
    open: io.open ?? openWithPlaywright,
    request: io.request ?? httpRequest,
    reporter,
  });
}

/**
 * The command line: redacting writers in front of stdout and stderr, handlers that turn a crash
 * into `internal_error` (through the redaction), the run, and the exit with the buffered text
 * flushed. `proc` is `process`; `run` is `main`; both are injectable for the tests.
 */
export function runCli(proc, env, run = main) {
  const token = env[VAR_TOKEN];
  const guard = guardOutput(proc, token);
  const reporter = createReporter({ out: guard.out, err: guard.err, token });
  const leave = (code) => {
    guard.flush();
    proc.exit(code);
  };
  installCrashHandlers({ proc, reporter, exit: leave });
  return run(env, { out: guard.out, err: guard.err }).then(leave, (error) => {
    reporter.fail(`FAILED internal_error (exit ${EXIT.internal_error}): ${message(error)}`);
    leave(EXIT.internal_error);
  });
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  void runCli(process, process.env);
}
