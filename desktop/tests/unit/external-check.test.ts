import * as fs from 'node:fs';
import * as http from 'node:http';
import type { AddressInfo } from 'node:net';
import * as path from 'node:path';
import { afterAll, beforeAll, describe, expect, it } from 'vitest';
import {
  BUDGET_MAX_MS,
  BUDGET_MIN_MS,
  CHROMIUM_FLAGS,
  CONTRACT,
  DEFAULTS,
  EXIT,
  ORIGIN,
  RESULTS,
  VAR_APP_DIR,
  VAR_COMMAND,
  VAR_LAUNCH_MS,
  VAR_PAGE_MS,
  VAR_READY_MS,
  VAR_RENDERER_DIR,
  VAR_TOKEN,
  VAR_URL,
  checkApp,
  classifyHealthProbe,
  classifyPreflight,
  createRedactingWriter,
  createReporter,
  describeAnswer,
  guardOutput,
  httpRequest,
  installCrashHandlers,
  isHealthUrl,
  isValidToken,
  lastLines,
  main,
  originOfPage,
  parseBackendUrl,
  parseConfig,
  probeHealth,
  probePreflight,
  reasonOf,
  redact,
  runCheck,
  runCli,
  verdict,
  verdictForPage,
  verdictForShell,
  type Answer,
  type BackendStatus,
  type CheckConfig,
  type Driver,
  type HealthProbe,
  type HttpResult,
  type PageOutcome,
  type PreflightProbe,
  type Requester,
  type ResultKey,
  type ShellOutcome,
  type WritableLike,
} from '../../scripts/external-check.mjs';
import { resolveBackendConfig } from '../../src/main/backend/config';
import {
  EXIT_CONFIG,
  EXIT_DATABASE,
  EXTERNAL_TOKEN_MAX_CHARS,
  ORIGIN as CONTRACT_ORIGIN,
  PORT_MAX,
  START_TIMEOUT_MS,
  URL_MAX_CHARS,
} from '../../src/main/constants';

// The headless `external` entry (task D2b): everything with a decision in it, without Electron.
// The part that starts Electron is proved in tests/functional/external-run.spec.ts.

const TOKEN = 'ext-Token_0123456789-abcdefghijklmnopqrstuvwxyz'; // printable ASCII, 46 characters
const laneFile = (...parts: string[]) => fs.readFileSync(path.resolve(import.meta.dirname, '../..', ...parts), 'utf8');
const unticked = (cell: string) => cell.replaceAll('`', '');

/** The data rows (cells trimmed) of the README table that follows the line starting with `heading`. */
function readmeRows(heading: string): string[][] {
  const lines = laneFile('README.md').split('\n');
  const start = lines.findIndex((line) => line.startsWith(heading));
  expect(start, `"${heading}" is not in desktop/README.md`).toBeGreaterThanOrEqual(0);
  const rows: string[][] = [];
  for (const line of lines.slice(start + 1)) {
    if (line.startsWith('|')) rows.push(line.split('|').slice(1, -1).map((cell) => cell.trim()));
    else if (rows.length > 0) break;
  }
  return rows.slice(2); // the header and its separator
}

const config = (over: Partial<CheckConfig> = {}): CheckConfig => ({
  origin: 'http://backend:8080',
  hostname: 'backend',
  port: 8080,
  token: TOKEN,
  appDir: '/work/app',
  rendererDir: '/work/app/renderer',
  readyMs: 1000,
  pageMs: 1000,
  launchMs: 1000,
  electronEnv: {},
  ...over,
});

const env = (over: Record<string, string | undefined> = {}) => ({
  [VAR_URL]: 'http://backend:8080',
  [VAR_TOKEN]: TOKEN,
  ...over,
});

const answer = (status: number, body?: unknown, headers: Record<string, string> = {}): HttpResult => ({
  ok: true,
  status,
  headers,
  body: body === undefined ? '' : JSON.stringify(body),
});
const refused: HttpResult = { ok: false, reason: 'refused' };

describe('the results: one key and one exit code each', () => {
  it('has unique keys and unique exit codes, 0 only for ok', () => {
    expect(new Set(RESULTS.map((result) => result.key)).size).toBe(RESULTS.length);
    expect(new Set(RESULTS.map((result) => result.exit)).size).toBe(RESULTS.length);
    expect(RESULTS.filter((result) => result.exit === 0).map((result) => result.key)).toEqual(['ok']);
    expect(EXIT).toEqual(Object.fromEntries(RESULTS.map((result) => [result.key, result.exit])));
  });

  it('keeps clear of the exit codes other parts use: the backend (69, 78), usage (64), the shell (126 and up)', () => {
    const taken = [2, 64, EXIT_DATABASE, EXIT_CONFIG];
    for (const { key, exit } of RESULTS) {
      expect(taken, key).not.toContain(exit);
      expect(exit, key).toBeLessThan(126);
    }
    expect(EXIT.internal_error).toBe(1);
  });

  it('is documented in desktop/README.md: the same code, key and meaning per row, no extra row, none missing', () => {
    const documented = readmeRows('**Exit codes**').map(([code, key, meaning]) => ({
      exit: Number(code),
      key: unticked(key),
      meaning: unticked(meaning),
    }));
    const defined = RESULTS.map(({ exit, key, meaning }) => ({ exit, key, meaning }));
    const byExit = (a: { exit: number }, b: { exit: number }) => a.exit - b.exit;
    // The same set first, so a code only one side knows is named; then row by row, the words included.
    expect(documented.map((row) => row.exit).sort((a, b) => a - b)).toEqual(defined.map((row) => row.exit).sort((a, b) => a - b));
    expect([...documented].sort(byExit)).toEqual([...defined].sort(byExit));
  });

  it('documents the exit codes of the container outside the check in a table of their own', () => {
    const rows = readmeRows('**Exit codes outside the check');
    expect(rows.map(([code]) => code)).toEqual(['1', '2', '64', '126 and above']);
    const meanings = Object.fromEntries(rows.map(([code, meaning]) => [code, unticked(meaning)]));
    expect(meanings['1']).toContain('build');
    expect(meanings['1']).toContain('internal_error');
    expect(meanings['2']).toContain('image');
    expect(meanings['64']).toContain('unknown mode');
    expect(meanings['126 and above']).toContain('did not report');
    // none of them is a code of the check, except 1, which the container table names as the shared one
    const codes = RESULTS.map((result) => result.exit);
    expect(codes).toContain(1);
    expect(codes).not.toContain(2);
    expect(codes).not.toContain(64);
    // and each one is what the container script really does
    const script = laneFile('scripts', 'container-run.sh');
    expect(script).toContain('exit 64');
    expect(script).toMatch(/image-sync\.mjs[^\n]*\|\| return 2/);
    expect(script).toMatch(/prepare \|\| exit \$\?/);
  });

  it('says in the README that the page-level 401 and 403 reuse codes 25 and 26 on purpose', () => {
    const readme = laneFile('README.md');
    expect(readme).toContain("the page's own call got the same refusal");
    expect(RESULTS.find((result) => result.key === 'token_rejected')?.meaning).toContain("the page's own call got the same refusal");
    expect(RESULTS.find((result) => result.key === 'host_refused')?.meaning).toContain("the page's own call");
  });

  it('copies the numbers of the contract exactly: each one equals src/main/constants.ts', () => {
    expect(ORIGIN).toBe(CONTRACT_ORIGIN);
    expect(CONTRACT).toEqual({ PORT_MAX, START_TIMEOUT_MS, URL_MAX_CHARS, EXTERNAL_TOKEN_MAX_CHARS });
    expect(DEFAULTS.readyMs).toBeGreaterThan(START_TIMEOUT_MS);
    expect(DEFAULTS.readyMs - START_TIMEOUT_MS).toBe(10_000);
    expect(CHROMIUM_FLAGS).toContain('--no-sandbox');
  });

  it('verdict() refuses a key that is not in the table', () => {
    expect(verdict('ok', 'x')).toEqual({ key: 'ok', exit: 0, detail: 'x' });
    expect(() => verdict('nope' as ResultKey, 'x')).toThrow('unknown result key nope');
  });
});

describe('the URL and the token are valid exactly when Electron accepts them (docs/desktop.md 2.1)', () => {
  const urls = [
    'http://backend:8080',
    'http://127.0.0.1:8080',
    'http://localhost:1',
    'http://[::1]:8080',
    'http://a.b-c_d:65535',
    'http://backend:65536',
    'http://backend:0',
    'http://backend:08',
    'http://backend',
    'https://backend:8080',
    'http://backend:8080/',
    'http://backend:8080/api',
    'http://user@backend:8080',
    'http://-bad:8080',
    'http://backend:8080?x=1',
    '',
    ' http://backend:8080',
    `http://${'a'.repeat(URL_MAX_CHARS)}:8080`,
  ];
  const tokens = [
    TOKEN,
    'x',
    'x'.repeat(EXTERNAL_TOKEN_MAX_CHARS),
    'x'.repeat(EXTERNAL_TOKEN_MAX_CHARS + 1),
    '',
    'has space',
    'tab\there',
    'new\nline',
    'accénted',
  ];

  it.each(urls)('URL %j', (url) => {
    const electron = resolveBackendConfig({ [VAR_URL]: url, [VAR_TOKEN]: TOKEN }, false);
    expect(parseBackendUrl(url) !== undefined).toBe(electron.mode === 'external');
  });

  it.each(tokens)('token %j', (token) => {
    const electron = resolveBackendConfig({ [VAR_URL]: 'http://backend:8080', [VAR_TOKEN]: token }, false);
    expect(isValidToken(token)).toBe(electron.mode === 'external');
  });

  it('splits the URL like Electron does, an IPv6 literal without brackets', () => {
    expect(parseBackendUrl('http://backend:8080')).toEqual({ origin: 'http://backend:8080', hostname: 'backend', port: 8080 });
    expect(parseBackendUrl('http://[::1]:8080')).toEqual({ origin: 'http://[::1]:8080', hostname: '::1', port: 8080 });
    expect(parseBackendUrl(undefined)).toBeUndefined();
    expect(isValidToken(undefined)).toBe(false);
  });
});

describe('parseConfig', () => {
  const defaults = { appDir: '/opt/app' };

  it('reads the two required variables and defaults the rest', () => {
    const parsed = parseConfig(env(), defaults);
    expect(parsed.ok).toBe(true);
    if (!parsed.ok) return;
    expect(parsed.config).toMatchObject({
      origin: 'http://backend:8080',
      hostname: 'backend',
      port: 8080,
      token: TOKEN,
      readyMs: DEFAULTS.readyMs,
      pageMs: DEFAULTS.pageMs,
      launchMs: DEFAULTS.launchMs,
    });
    expect(parsed.config.appDir).toBe(path.resolve('/opt/app'));
    expect(parsed.config.rendererDir).toBe(path.resolve('/opt/app', 'renderer'));
  });

  it('takes the app folder, the renderer folder and the budgets from the environment', () => {
    const parsed = parseConfig(
      env({ [VAR_APP_DIR]: '/srv/app', [VAR_RENDERER_DIR]: '/srv/build', [VAR_READY_MS]: '5000', [VAR_PAGE_MS]: '700', [VAR_LAUNCH_MS]: '9000' }),
      defaults,
    );
    expect(parsed.ok && parsed.config).toMatchObject({
      appDir: path.resolve('/srv/app'),
      rendererDir: path.resolve('/srv/build'),
      readyMs: 5000,
      pageMs: 700,
      launchMs: 9000,
    });
  });

  it('treats an empty variable as unset (Compose passes an empty string for an unset optional variable)', () => {
    const parsed = parseConfig(env({ [VAR_READY_MS]: '', [VAR_APP_DIR]: '', [VAR_RENDERER_DIR]: '' }), defaults);
    expect(parsed.ok && parsed.config.readyMs).toBe(DEFAULTS.readyMs);
    expect(parsed.ok && parsed.config.appDir).toBe(path.resolve('/opt/app'));
    const missing = parseConfig({ [VAR_URL]: '', [VAR_TOKEN]: '' }, defaults);
    expect(missing.ok).toBe(false);
  });

  it('starts Electron with the whole environment except a spawn-dev command', () => {
    const parsed = parseConfig(env({ [VAR_COMMAND]: '["x"]', DISPLAY: ':99', PATH: '/bin' }), defaults);
    expect(parsed.ok && parsed.config.electronEnv).toEqual({
      [VAR_URL]: 'http://backend:8080',
      [VAR_TOKEN]: TOKEN,
      DISPLAY: ':99',
      PATH: '/bin',
    });
  });

  it('names every problem and never repeats a value', () => {
    const secret = 'bad token with spaces';
    const parsed = parseConfig(
      { [VAR_URL]: 'ftp://leak.example:1', [VAR_TOKEN]: secret, [VAR_READY_MS]: 'soon', [VAR_PAGE_MS]: String(BUDGET_MIN_MS - 1), [VAR_LAUNCH_MS]: String(BUDGET_MAX_MS + 1) },
      defaults,
    );
    expect(parsed.ok).toBe(false);
    if (parsed.ok) return;
    expect(parsed.problems).toHaveLength(5);
    expect(parsed.problems.join('\n')).toContain(VAR_URL);
    expect(parsed.problems.join('\n')).toContain(VAR_TOKEN);
    expect(parsed.problems.join('\n')).toContain(VAR_READY_MS);
    expect(parsed.problems.join('\n')).not.toContain(secret);
    expect(parsed.problems.join('\n')).not.toContain('leak.example');
  });

  it('says what is missing when nothing is set', () => {
    const parsed = parseConfig({}, defaults);
    expect(parsed.ok).toBe(false);
    expect(!parsed.ok && parsed.problems).toEqual([expect.stringContaining(`${VAR_URL} is not set`), expect.stringContaining(`${VAR_TOKEN} is not set`)]);
  });
});

describe('checkApp: what the app folder must hold', () => {
  const present = (files: string[]) => ({ existsSync: (file: string) => files.includes(file) });
  const base = config({ appDir: path.join('/a'), rendererDir: path.join('/r') });
  const all = [
    path.join('/a', 'package.json'),
    path.join('/a', 'dist', 'main.js'),
    path.join('/a', 'dist', 'preload.js'),
    path.join('/r', 'index.html'),
  ];

  it('is satisfied by the shipped layout', () => {
    expect(checkApp(base, present(all))).toEqual([]);
  });

  it('names each missing file with the command that makes it', () => {
    const problems = checkApp(base, present([]));
    expect(problems).toHaveLength(4);
    expect(problems.join('\n')).toContain('node scripts/build.mjs');
    expect(problems.join('\n')).toContain('make -C frontend build');
  });

  it('uses the real file system by default', () => {
    expect(checkApp(config({ appDir: '/definitely/not/here', rendererDir: '/definitely/not/here' }))).toHaveLength(4);
  });
});

describe('redaction and the reporter', () => {
  it('removes the token wherever it appears, a header, an assignment, or inside a longer line', () => {
    expect(redact(`a ${TOKEN} b ${TOKEN}`, TOKEN)).toBe('a [redacted] b [redacted]');
    expect(redact('Authorization: Bearer abc.def', undefined)).toBe('Authorization: Bearer [redacted]');
    expect(redact('SHIPCHECK_SESSION_TOKEN=whatever more', undefined)).toBe('SHIPCHECK_SESSION_TOKEN=[redacted] more');
    expect(redact('nothing to hide', TOKEN)).toBe('nothing to hide');
  });

  it('removes the percent-encoded and the JSON-escaped spellings of a token too', () => {
    const odd = 'p@ss/w"rd\\+x=y%z';
    const encoded = encodeURIComponent(odd);
    const jsonInside = JSON.stringify(odd).slice(1, -1);
    expect(encoded).not.toBe(odd);
    expect(jsonInside).not.toBe(odd);
    expect(redact(`GET /x?token=${encoded} HTTP/1.1`, odd)).toBe('GET /x?token=[redacted] HTTP/1.1');
    expect(redact(`{"token":"${jsonInside}"}`, odd)).toBe('{"token":"[redacted]"}');
    expect(redact(`${odd} ${encoded} ${jsonInside}`, odd)).toBe('[redacted] [redacted] [redacted]');
    // a token that needs no encoding has one spelling, and nothing breaks
    expect(redact(`x ${TOKEN} y`, TOKEN)).toBe('x [redacted] y');
  });

  it('prefixes every line, sends progress to stdout and the verdict and the tail to stderr, all redacted', () => {
    const out: string[] = [];
    const err: string[] = [];
    const reporter = createReporter({ out: (text) => out.push(text), err: (text) => err.push(text), token: TOKEN });
    reporter.info(`hello ${TOKEN}`);
    reporter.fail(`bad Bearer ${TOKEN}`);
    reporter.tail([`line ${TOKEN}`, 'second']);
    expect(out).toEqual(['external-check: hello [redacted]\n']);
    expect(err).toEqual([
      'external-check: bad Bearer [redacted]\n',
      'external-check: log> line [redacted]\n',
      'external-check: log> second\n',
    ]);
  });
});

const fakeStream = (): { calls: string[]; stream: WritableLike } => {
  const calls: string[] = [];
  return {
    calls,
    stream: {
      write: (chunk) => {
        calls.push(String(chunk));
        return true;
      },
    },
  };
};

describe('the redacting writer, the output guard and the crash handlers', () => {
  it('redacts a token split across two chunks, because text waits for the end of the line', () => {
    const written: string[] = [];
    const writer = createRedactingWriter((text) => written.push(text), TOKEN);
    const cut = 17;
    writer.write(`line one ${TOKEN.slice(0, cut)}`);
    expect(written).toEqual([]); // nothing is passed on before a newline
    writer.write(`${TOKEN.slice(cut)} and the rest\nsecond `);
    writer.write('line\n');
    expect(written.join('')).toBe('line one [redacted] and the rest\nsecond line\n');
    expect(written.join('')).not.toContain(TOKEN.slice(0, 10));
  });

  it('redacts a token split across the percent-encoded boundary and across Buffer chunks', () => {
    const odd = 'a/b+c=d';
    const encoded = encodeURIComponent(odd);
    const written: string[] = [];
    const writer = createRedactingWriter((text) => written.push(text), odd);
    writer.write(Buffer.from(`url ?t=${encoded.slice(0, 4)}`));
    writer.write(Buffer.from(`${encoded.slice(4)} end\n`));
    expect(written.join('')).toBe('url ?t=[redacted] end\n');
  });

  it('keeps a multi-byte character that is split between two Buffer chunks whole', () => {
    const written: string[] = [];
    const writer = createRedactingWriter((text) => written.push(text), TOKEN);
    const bytes = Buffer.from('café\n');
    writer.write(bytes.subarray(0, 4)); // the first byte of the two-byte character
    writer.write(bytes.subarray(4));
    expect(written.join('')).toBe('café\n');
  });

  it('flush passes on the open line, redacted; an empty buffer writes nothing', () => {
    const written: string[] = [];
    const writer = createRedactingWriter((text) => written.push(text), TOKEN);
    writer.flush();
    expect(written).toEqual([]);
    writer.write(`no newline ${TOKEN}`);
    expect(written).toEqual([]);
    writer.flush();
    expect(written).toEqual(['no newline [redacted]']);
    writer.flush();
    expect(written).toHaveLength(1);
  });

  it('passes a very long open line on in parts, holding back the tail that could start a token', () => {
    const written: string[] = [];
    const writer = createRedactingWriter((text) => written.push(text), TOKEN);
    writer.write('x'.repeat(70_000));
    const passed = written.join('').length;
    expect(passed).toBeGreaterThan(60_000);
    expect(passed).toBeLessThan(70_000);
    writer.flush();
    expect(written.join('')).toBe('x'.repeat(70_000));
  });

  it('guardOutput puts the writer in front of stdout and stderr, calls the callback, and hands back the raw writers', () => {
    const stdout = fakeStream();
    const stderr = fakeStream();
    const proc = { stdout: stdout.stream, stderr: stderr.stream };
    const guard = guardOutput(proc, TOKEN);
    let called = 0;
    const done = () => {
      called += 1;
    };
    // what Node itself writes (a warning) is redacted, and a token in two pieces too
    expect(proc.stderr.write(`(node:1) Warning ${TOKEN.slice(0, 9)}`)).toBe(true);
    expect(proc.stderr.write(`${TOKEN.slice(9)}\n`, 'utf8', done)).toBe(true);
    expect(proc.stdout.write(Buffer.from(`out ${TOKEN}\n`), done)).toBe(true);
    expect(called).toBe(2);
    expect(stderr.calls.join('')).toBe('(node:1) Warning [redacted]\n');
    expect(stdout.calls.join('')).toBe('out [redacted]\n');
    // the script's own, already redacted lines go through the original writers
    guard.out('external-check: a\n');
    guard.err('external-check: b\n');
    expect(stdout.calls.at(-1)).toBe('external-check: a\n');
    expect(stderr.calls.at(-1)).toBe('external-check: b\n');
    // an open line is flushed, redacted
    proc.stderr.write(`partial ${TOKEN}`);
    guard.flush();
    expect(stderr.calls.at(-1)).toBe('partial [redacted]');
  });

  const crashSetup = () => {
    const handlers = new Map<string, (error: unknown) => void>();
    const out: string[] = [];
    const err: string[] = [];
    const exits: number[] = [];
    const proc = { on: (event: string, listener: (error: unknown) => void) => handlers.set(event, listener) };
    const reporter = createReporter({ out: (text) => out.push(text), err: (text) => err.push(text), token: TOKEN });
    installCrashHandlers({ proc, reporter, exit: (code) => exits.push(code) });
    return { handlers, out, err, exits };
  };

  it('an uncaught exception is an internal_error with exit 1, printed through the redaction', () => {
    const { handlers, err, exits } = crashSetup();
    expect([...handlers.keys()].sort()).toEqual(['uncaughtException', 'unhandledRejection']);
    handlers.get('uncaughtException')?.(new Error(`boom with ${TOKEN} inside`));
    expect(exits).toEqual([EXIT.internal_error]);
    expect(EXIT.internal_error).toBe(1);
    expect(err[0]).toBe('external-check: FAILED internal_error (exit 1): uncaught exception: boom with [redacted] inside\n');
    expect(err.join('')).not.toContain(TOKEN);
    expect(err.length).toBeGreaterThan(1); // the first lines of the stack, also redacted
  });

  it('an unhandled rejection is an internal_error with exit 1, also for a value that is not an Error', () => {
    const { handlers, err, exits } = crashSetup();
    handlers.get('unhandledRejection')?.(`rejected with Bearer ${TOKEN}`);
    expect(exits).toEqual([1]);
    expect(err).toEqual(['external-check: FAILED internal_error (exit 1): unhandled rejection: rejected with Bearer [redacted]\n']);
  });

  it('reports the first crash only: a second one during the exit is ignored', () => {
    const { handlers, err, exits } = crashSetup();
    handlers.get('uncaughtException')?.(new Error('first'));
    handlers.get('unhandledRejection')?.(new Error('second'));
    expect(exits).toEqual([1]);
    expect(err.join('')).not.toContain('second');
  });

  it('exits even when printing fails', () => {
    const handlers = new Map<string, (error: unknown) => void>();
    const exits: number[] = [];
    const reporter = {
      info: () => undefined,
      fail: () => {
        throw new Error('stderr is closed');
      },
      tail: () => undefined,
    };
    installCrashHandlers({ proc: { on: (event, listener) => handlers.set(event, listener) }, reporter, exit: (code) => exits.push(code) });
    expect(() => handlers.get('uncaughtException')?.(new Error('x'))).toThrow('stderr is closed');
    expect(exits).toEqual([1]);
  });
});

describe('runCli: the command line with its guards', () => {
  const fakeProc = () => {
    const out = fakeStream();
    const err = fakeStream();
    const exits: number[] = [];
    const handlers = new Map<string, (error: unknown) => void>();
    const proc: Parameters<typeof runCli>[0] = {
      stdout: out.stream,
      stderr: err.stream,
      exit: (code) => exits.push(code),
      on: (event, listener) => handlers.set(event, listener),
    };
    return { proc, out: out.calls, err: err.calls, exits, handlers };
  };

  it('exits with the code of the run, after the output was flushed', async () => {
    const { proc, out, exits } = fakeProc();
    await runCli(proc, env(), async (_env, io) => {
      io.out?.('external-check: running\n');
      return EXIT.token_rejected;
    });
    expect(out.join('')).toBe('external-check: running\n');
    expect(exits).toEqual([EXIT.token_rejected]);
  });

  it('turns a rejected run into internal_error through the redaction', async () => {
    const { proc, err, exits } = fakeProc();
    await runCli(proc, env(), async () => {
      throw new Error(`failed with ${TOKEN}`);
    });
    expect(exits).toEqual([1]);
    expect(err.join('')).toBe('external-check: FAILED internal_error (exit 1): failed with [redacted]\n');
  });

  it('turns an exception nobody caught into internal_error, and an unhandled rejection too', async () => {
    for (const event of ['uncaughtException', 'unhandledRejection']) {
      const { proc, err, exits, handlers } = fakeProc();
      await runCli(proc, env(), async () => {
        handlers.get(event)?.(new Error(`crash ${TOKEN}`));
        return 0;
      });
      expect(exits[0], event).toBe(1);
      expect(err.join(''), event).not.toContain(TOKEN);
      expect(err.join(''), event).toContain('FAILED internal_error (exit 1)');
    }
  });

  it('puts the guard on the process streams: a stray write is redacted', async () => {
    const { proc, out } = fakeProc();
    await runCli(proc, env(), async () => {
      proc.stdout.write(`stray ${TOKEN}\n`);
      return 0;
    });
    expect(out.join('')).toBe('stray [redacted]\n');
  });

  it('runs the real main by default: a missing variable is config_invalid, printed redacted', async () => {
    const { proc, err, exits } = fakeProc();
    await runCli(proc, { [VAR_TOKEN]: TOKEN });
    expect(exits).toEqual([EXIT.config_invalid]);
    expect(err.join('')).toContain(`${VAR_URL} is not set`);
    expect(err.join('')).not.toContain(TOKEN);
  });
});

describe('httpRequest against a real loopback server', () => {
  let server: http.Server;
  let port = 0;
  const seen: Array<{ method: string | undefined; url: string | undefined; host: string | undefined; origin: string | undefined }> = [];

  beforeAll(async () => {
    server = http.createServer((request, response) => {
      seen.push({ method: request.method, url: request.url, host: request.headers.host, origin: request.headers.origin });
      if (request.url === '/silent') return; // never answers
      if (request.url === '/big') {
        response.writeHead(200, { 'Content-Type': 'text/plain' });
        response.end('x'.repeat(100_000));
        return;
      }
      if (request.url === '/cut') {
        response.writeHead(200, { 'Content-Length': '100' });
        response.write('partial');
        setTimeout(() => request.socket.destroy(), 20);
        return;
      }
      response.writeHead(204, { 'Access-Control-Allow-Origin': 'app://shipcheck' });
      response.end();
    });
    await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
    port = (server.address() as AddressInfo).port;
  });
  afterAll(async () => {
    server.closeAllConnections();
    await new Promise<void>((resolve) => server.close(() => resolve()));
  });

  it('sends the method, the path, the Host of the URL and the Origin, and reads status and headers', async () => {
    const result = await httpRequest({ hostname: '127.0.0.1', port, method: 'OPTIONS', path: '/api/v1/settings', headers: { Origin: ORIGIN } });
    expect(result).toMatchObject({ ok: true, status: 204, headers: { 'access-control-allow-origin': ORIGIN }, body: '' });
    expect(seen.at(-1)).toEqual({ method: 'OPTIONS', url: '/api/v1/settings', host: `127.0.0.1:${port}`, origin: ORIGIN });
  });

  it('reads at most a small part of a large body', async () => {
    const result = await httpRequest({ hostname: '127.0.0.1', port, method: 'GET', path: '/big' });
    expect(result.ok && result.body.length).toBeLessThanOrEqual(8192);
  });

  it('reports a refused connection, a timeout and a cut answer, without touching the network beyond loopback', async () => {
    const closed = await new Promise<number>((resolve) => {
      const probe = http.createServer().listen(0, '127.0.0.1', () => {
        const closedPort = (probe.address() as AddressInfo).port;
        probe.close(() => resolve(closedPort));
      });
    });
    expect(await httpRequest({ hostname: '127.0.0.1', port: closed, method: 'GET', path: '/' })).toEqual({ ok: false, reason: 'refused' });
    expect(await httpRequest({ hostname: '127.0.0.1', port, method: 'GET', path: '/silent', timeoutMs: 100 })).toEqual({ ok: false, reason: 'timeout' });
    const cut = await httpRequest({ hostname: '127.0.0.1', port, method: 'GET', path: '/cut' });
    expect(cut.ok).toBe(false);
  });

  it('names the reason of a network error by its code (an unknown host name is dns, and no resolver is asked)', () => {
    const coded = (code: string) => Object.assign(new Error(code), { code });
    expect(reasonOf(coded('ECONNREFUSED'))).toBe('refused');
    expect(reasonOf(coded('ENOTFOUND'))).toBe('dns');
    expect(reasonOf(coded('EAI_AGAIN'))).toBe('dns');
    expect(reasonOf(coded('ECONNRESET'))).toBe('reset');
    expect(reasonOf(coded('EHOSTUNREACH'))).toBe('unreachable');
    expect(reasonOf(coded('ENETUNREACH'))).toBe('unreachable');
    expect(reasonOf(coded('EPIPE'))).toBe('error:EPIPE');
    expect(reasonOf(new Error('no code'))).toBe('error');
    expect(reasonOf('a string')).toBe('error');
    expect(reasonOf(undefined)).toBe('error');
  });
});

describe('describeAnswer', () => {
  it('reads the status, the error code, the health state and the CORS headers, and nothing else', () => {
    expect(describeAnswer(answer(401, { code: 'auth.token_missing', params: {} }))).toEqual({
      kind: 'http',
      status: 401,
      code: 'auth.token_missing',
      state: undefined,
      allowOrigin: undefined,
      allowMethods: undefined,
      allowHeaders: undefined,
    });
    expect(describeAnswer(answer(200, { status: 'UP' }))).toMatchObject({ status: 200, state: 'UP', code: undefined });
    expect(describeAnswer(answer(204, undefined, { 'access-control-allow-origin': 'a', 'access-control-allow-methods': 'GET' }))).toMatchObject({
      allowOrigin: 'a',
      allowMethods: 'GET',
    });
  });

  it('survives a body that is not JSON, a JSON that is not an object, and no answer at all', () => {
    expect(describeAnswer({ ok: true, status: 502, headers: {}, body: '<html>' })).toMatchObject({ status: 502, code: undefined, state: undefined });
    expect(describeAnswer({ ok: true, status: 200, headers: {}, body: '"UP"' })).toMatchObject({ state: undefined });
    expect(describeAnswer({ ok: true, status: 200, headers: {}, body: '{"code":5}' })).toMatchObject({ code: undefined });
    expect(describeAnswer(refused)).toEqual({ kind: 'network', reason: 'refused' });
  });

  it('joins a header that came as a list', () => {
    const result = describeAnswer({ ok: true, status: 204, headers: { 'access-control-allow-methods': ['GET', 'PATCH'] }, body: '' });
    expect(result).toMatchObject({ allowMethods: 'GET, PATCH' });
  });
});

describe('probeHealth: the two phases of section 3, for a diagnosis', () => {
  const recording = (responses: HttpResult[]) => {
    const sent: Array<{ authorization: string | undefined }> = [];
    const request: Requester = async (options) => {
      sent.push({ authorization: options.headers?.['Authorization'] });
      return responses[sent.length - 1] as HttpResult;
    };
    return { request, sent };
  };

  it('sends the token only after the 401 auth.token_missing', async () => {
    const { request, sent } = recording([answer(401, { code: 'auth.token_missing' }), answer(200, { status: 'UP' })]);
    const probe = await probeHealth(config(), request);
    expect(sent).toEqual([{ authorization: undefined }, { authorization: `Bearer ${TOKEN}` }]);
    expect(probe.phase1).toMatchObject({ status: 401 });
    expect(probe.phase2).toMatchObject({ status: 200, state: 'UP' });
  });

  it.each([
    ['a refused connection', refused],
    ['a 200 without credentials', answer(200, { status: 'UP' })],
    ['a 404 from something else', answer(404, { error: 'not here' })],
    ['a 403', answer(403, { code: 'request.host_not_allowed' })],
    ['a 401 with another code', answer(401, { code: 'auth.token_invalid' })],
    ['a 503', answer(503, { status: 'DOWN' })],
  ])('never sends the token after %s', async (_name, first) => {
    const { request, sent } = recording([first]);
    const probe = await probeHealth(config(), request);
    expect(sent).toEqual([{ authorization: undefined }]);
    expect(probe.phase2).toBeUndefined();
  });
});

describe('probePreflight: CP7', () => {
  const good = answer(204, undefined, {
    'access-control-allow-origin': ORIGIN,
    'access-control-allow-methods': 'GET, POST, PATCH, DELETE, OPTIONS',
    'access-control-allow-headers': 'Authorization, Content-Type',
  });

  it('asks as the browser does for PATCH /api/v1/settings and accepts the answer of docs/api.md', async () => {
    let asked: Parameters<Requester>[0] | undefined;
    const pre = await probePreflight(config(), async (options) => {
      asked = options;
      return good;
    });
    expect(pre.ok).toBe(true);
    expect(asked).toMatchObject({
      hostname: 'backend',
      port: 8080,
      method: 'OPTIONS',
      path: '/api/v1/settings',
      headers: {
        Origin: 'app://shipcheck',
        'Access-Control-Request-Method': 'PATCH',
        'Access-Control-Request-Headers': 'authorization,content-type',
      },
    });
    expect(asked?.headers).not.toHaveProperty('Authorization');
  });

  it.each([
    ['403 and no CORS headers', answer(403)],
    ['200 instead of 204', answer(200, undefined, { 'access-control-allow-origin': ORIGIN, 'access-control-allow-methods': 'PATCH', 'access-control-allow-headers': 'authorization, content-type' })],
    ['a wildcard origin', answer(204, undefined, { 'access-control-allow-origin': '*', 'access-control-allow-methods': 'PATCH', 'access-control-allow-headers': 'authorization, content-type' })],
    ['another origin', answer(204, undefined, { 'access-control-allow-origin': 'http://localhost:4200', 'access-control-allow-methods': 'PATCH', 'access-control-allow-headers': 'authorization, content-type' })],
    ['no PATCH', answer(204, undefined, { 'access-control-allow-origin': ORIGIN, 'access-control-allow-methods': 'GET, POST', 'access-control-allow-headers': 'authorization, content-type' })],
    ['no content-type', answer(204, undefined, { 'access-control-allow-origin': ORIGIN, 'access-control-allow-methods': 'PATCH', 'access-control-allow-headers': 'authorization' })],
    ['no authorization', answer(204, undefined, { 'access-control-allow-origin': ORIGIN, 'access-control-allow-methods': 'PATCH', 'access-control-allow-headers': 'content-type' })],
    ['no answer', refused],
  ])('is not ok for %s', async (_name, response) => {
    expect((await probePreflight(config(), async () => response)).ok).toBe(false);
  });
});

describe('classifyHealthProbe: what a diagnosis of the backend says', () => {
  const http1 = (status: number, extra: Partial<Extract<Answer, { kind: 'http' }>> = {}): Answer => ({
    kind: 'http',
    status,
    code: undefined,
    state: undefined,
    allowOrigin: undefined,
    allowMethods: undefined,
    allowHeaders: undefined,
    ...extra,
  });
  const missing = http1(401, { code: 'auth.token_missing' });
  const up = http1(200, { state: 'UP' });
  const keyOf = (probe: HealthProbe) => classifyHealthProbe(probe, config())?.key;

  it('is satisfied by a backend that enforces the token and is UP', () => {
    expect(classifyHealthProbe({ phase1: missing, phase2: up }, config())).toBeUndefined();
  });

  it.each([
    ['nothing answers', { phase1: { kind: 'network', reason: 'refused' } }, 'backend_unreachable'],
    ['the token request is lost', { phase1: missing, phase2: { kind: 'network', reason: 'reset' } }, 'backend_unreachable'],
    ['Host refused before the token', { phase1: http1(403, { code: 'request.host_not_allowed' }) }, 'host_refused'],
    ['Host refused with the token', { phase1: missing, phase2: http1(403, { code: 'request.host_not_allowed' }) }, 'host_refused'],
    ['the token is wrong', { phase1: missing, phase2: http1(401, { code: 'auth.token_invalid' }) }, 'token_rejected'],
    ['a 503 before anything', { phase1: http1(503) }, 'backend_not_ready'],
    ['DOWN with the token', { phase1: missing, phase2: http1(503, { state: 'DOWN' }) }, 'backend_not_ready'],
    ['a 500 with the token', { phase1: missing, phase2: http1(500) }, 'backend_not_ready'],
    ['200 without credentials', { phase1: up }, 'backend_mismatch'],
    ['a 404 squatter', { phase1: http1(404) }, 'backend_mismatch'],
    ['a 401 with another code', { phase1: http1(401, { code: 'auth.token_invalid' }) }, 'backend_mismatch'],
    ['a 403 without a code', { phase1: http1(403) }, 'backend_mismatch'],
    ['a 403 with another code', { phase1: http1(403, { code: 'request.origin_not_allowed' }) }, 'backend_mismatch'],
    ['a 403 with another code, with the token', { phase1: missing, phase2: http1(403, { code: 'something.else' }) }, 'backend_mismatch'],
    ['a 403 without a code, with the token', { phase1: missing, phase2: http1(403) }, 'backend_mismatch'],
    ['a 401 without a code, with the token', { phase1: missing, phase2: http1(401) }, 'backend_mismatch'],
    ['a 401 auth.token_missing again, with the token', { phase1: missing, phase2: http1(401, { code: 'auth.token_missing' }) }, 'backend_mismatch'],
    ['a 302', { phase1: http1(302) }, 'backend_mismatch'],
    ['a 404 with the token', { phase1: missing, phase2: http1(404) }, 'backend_mismatch'],
    ['200 that is not UP with the token', { phase1: missing, phase2: http1(200, { state: 'OTHER' }) }, 'backend_mismatch'],
  ] as Array<[string, HealthProbe, ResultKey]>)('%s -> %s', (_name, probe, key) => {
    expect(keyOf(probe)).toBe(key);
  });

  it('puts the status code, the code and what to change in the detail, never the token', () => {
    const wrongToken = classifyHealthProbe({ phase1: missing, phase2: http1(401, { code: 'auth.token_invalid' }) }, config());
    expect(wrongToken?.detail).toContain('401 auth.token_invalid');
    expect(wrongToken?.detail).toContain(VAR_TOKEN);
    expect(wrongToken?.detail).not.toContain(TOKEN);
    const host = classifyHealthProbe({ phase1: http1(403, { code: 'request.host_not_allowed' }) }, config());
    expect(host?.detail).toContain('SHIPCHECK_ALLOWED_HOSTS');
    expect(host?.detail).toContain('backend');
    const gone = classifyHealthProbe({ phase1: { kind: 'network', reason: 'dns' } }, config());
    expect(gone?.detail).toContain('does not resolve');
    expect(classifyHealthProbe({ phase1: { kind: 'network', reason: 'odd' } }, config())?.detail).toContain('odd');
  });
});

describe('classifyPreflight', () => {
  const pre = (over: Partial<Extract<Answer, { kind: 'http' }>> & { ok?: boolean }): PreflightProbe =>
    ({
      kind: 'http',
      status: 204,
      code: undefined,
      state: undefined,
      allowOrigin: undefined,
      allowMethods: undefined,
      allowHeaders: undefined,
      ok: false,
      ...over,
    }) as PreflightProbe;

  it('is satisfied by a good preflight', () => {
    expect(classifyPreflight(pre({ ok: true }), config())).toBeUndefined();
  });

  it('a 403 without CORS headers is the origin being refused, and says which variable to change', () => {
    const found = classifyPreflight(pre({ status: 403 }), config());
    expect(found).toMatchObject({ key: 'origin_refused', exit: EXIT.origin_refused });
    expect(found?.detail).toContain('403');
    expect(found?.detail).toContain('SHIPCHECK_ALLOWED_ORIGINS');
    expect(found?.detail).toContain(ORIGIN);
  });

  it('a 403 request.host_not_allowed is the Host being refused', () => {
    expect(classifyPreflight(pre({ status: 403, code: 'request.host_not_allowed' }), config())?.key).toBe('host_refused');
  });

  it('a wrong answer names what it saw', () => {
    const found = classifyPreflight(pre({ status: 204, allowOrigin: '*', allowMethods: 'GET' }), config());
    expect(found?.key).toBe('origin_refused');
    expect(found?.detail).toContain('allow-origin *');
    expect(found?.detail).toContain('allow-methods GET');
    expect(found?.detail).toContain('allow-headers none');
  });

  const allowed = { allowOrigin: ORIGIN, allowMethods: 'GET, PATCH', allowHeaders: 'authorization, content-type' };

  it.each([
    ['204 without an Access-Control-Allow-Origin', { status: 204 }, 'origin_refused'],
    ['200 without an Access-Control-Allow-Origin', { status: 200 }, 'origin_refused'],
    ['204 for another origin', { status: 204, allowOrigin: 'http://localhost:4200' }, 'origin_refused'],
    ['204 with the wildcard', { status: 204, allowOrigin: '*' }, 'origin_refused'],
    ['a 403 for any reason', { status: 403, code: 'something.else' }, 'origin_refused'],
    ['204 for the origin but PATCH missing', { status: 204, ...allowed, allowMethods: 'GET' }, 'preflight_mismatch'],
    ['204 for the origin but authorization missing', { status: 204, ...allowed, allowHeaders: 'content-type' }, 'preflight_mismatch'],
    ['204 for the origin but content-type missing', { status: 204, ...allowed, allowHeaders: 'authorization' }, 'preflight_mismatch'],
    ['200 for the origin, everything allowed (not the documented 204)', { status: 200, ...allowed }, 'preflight_mismatch'],
    ['a 404', { status: 404 }, 'preflight_mismatch'],
    ['a 404 that carries the right origin', { status: 404, ...allowed }, 'preflight_mismatch'],
    ['a 500', { status: 500 }, 'preflight_mismatch'],
    ['a 302', { status: 302 }, 'preflight_mismatch'],
  ] as Array<[string, Partial<Extract<Answer, { kind: 'http' }>>, ResultKey]>)('%s -> %s', (_name, over, key) => {
    expect(classifyPreflight(pre(over), config())).toMatchObject({ key, exit: EXIT[key] });
  });

  it('a preflight that is not the documented one is code 30 and names what was seen and what was expected', () => {
    const found = classifyPreflight(pre({ status: 404 }), config());
    expect(found).toMatchObject({ key: 'preflight_mismatch', exit: 30 });
    expect(found?.detail).toContain('status 404');
    expect(found?.detail).toContain('204');
    expect(found?.detail).toContain('PATCH');
    expect(found?.detail).toContain('content-type');
  });

  it('no answer is the backend being unreachable', () => {
    expect(classifyPreflight({ kind: 'network', reason: 'timeout', ok: false } as PreflightProbe, config())?.key).toBe('backend_unreachable');
  });
});

describe('verdictForShell: the shell failed, or never finished', () => {
  const failed = (code: string, params: Record<string, string | number | boolean> = {}): ShellOutcome => ({
    kind: 'status',
    status: { state: 'failed', code, params },
  });
  const healthy: HealthProbe = {
    phase1: { kind: 'http', status: 401, code: 'auth.token_missing', state: undefined, allowOrigin: undefined, allowMethods: undefined, allowHeaders: undefined },
    phase2: { kind: 'http', status: 200, code: undefined, state: 'UP', allowOrigin: undefined, allowMethods: undefined, allowHeaders: undefined },
  };
  const gone: HealthProbe = { phase1: { kind: 'network', reason: 'refused' } };
  const hostRefused: HealthProbe = {
    phase1: { kind: 'http', status: 403, code: 'request.host_not_allowed', state: undefined, allowOrigin: undefined, allowMethods: undefined, allowHeaders: undefined },
  };

  it('start_timeout with nothing listening is backend_unreachable', () => {
    expect(verdictForShell(failed('backend.start_timeout', { seconds: 60 }), gone, config())).toMatchObject({ key: 'backend_unreachable', exit: EXIT.backend_unreachable });
  });

  it('start_timeout while the backend answers 503 is backend_not_ready', () => {
    const down: HealthProbe = { phase1: { ...(healthy.phase1 as object), status: 503, code: undefined } as Answer };
    expect(verdictForShell(failed('backend.start_timeout', { seconds: 60 }), down, config()).key).toBe('backend_not_ready');
  });

  it('start_timeout while the backend is fine now falls back to what the shell saw', () => {
    const found = verdictForShell(failed('backend.start_timeout', { seconds: 60 }), healthy, config());
    expect(found.key).toBe('backend_not_ready');
    expect(found.detail).toContain('60 s');
    expect(verdictForShell(failed('backend.start_timeout'), healthy, config()).detail).toContain('? s');
  });

  it.each([
    ['403 from the backend', hostRefused, { status: 403 }, 'host_refused'],
    ['401 for the token', { phase1: healthy.phase1, phase2: { ...(healthy.phase2 as object), status: 401, state: undefined, code: 'auth.token_invalid' } as Answer }, { status: 401 }, 'token_rejected'],
    ['a 404 squatter', { phase1: { ...(healthy.phase1 as object), status: 404, code: undefined } as Answer }, { status: 404 }, 'backend_mismatch'],
  ] as Array<[string, HealthProbe, { status: number }, ResultKey]>)('contract_mismatch: %s', (_name, probe, params, key) => {
    expect(verdictForShell(failed('backend.contract_mismatch', params), probe, config()).key).toBe(key);
  });

  it.each([403, 401, 404])(
    'contract_mismatch %i with a healthy backend now names no cause (the shell reports no error code): backend_mismatch with the status',
    (status) => {
      const found = verdictForShell(failed('backend.contract_mismatch', { status }), healthy, config());
      expect(found.key).toBe('backend_mismatch');
      expect(found.detail).toContain(`status ${status}`);
    },
  );

  it('contract_mismatch without a status parameter is a mismatch', () => {
    expect(verdictForShell(failed('backend.contract_mismatch'), healthy, config())).toMatchObject({ key: 'backend_mismatch' });
  });

  it('config_invalid is the configuration of this run', () => {
    expect(verdictForShell(failed('backend.config_invalid'), healthy, config()).key).toBe('config_invalid');
  });

  it('any other failure code is the shell failing', () => {
    expect(verdictForShell(failed('backend.not_found'), healthy, config())).toMatchObject({ key: 'electron_failed' });
    expect(verdictForShell(failed('backend.not_found'), healthy, config()).detail).toContain('backend.not_found');
  });

  it('no final status inside the budget: the backend decides, or the shell is blamed', () => {
    expect(verdictForShell({ kind: 'timeout', last: { state: 'starting' } }, gone, config()).key).toBe('backend_unreachable');
    expect(verdictForShell({ kind: 'timeout' }, hostRefused, config()).key).toBe('host_refused');
    const blamed = verdictForShell({ kind: 'timeout', last: { state: 'starting' } }, healthy, config({ readyMs: 4321 }));
    expect(blamed.key).toBe('electron_failed');
    expect(blamed.detail).toContain('4321 ms');
    expect(blamed.detail).toContain('last status: starting');
    expect(verdictForShell({ kind: 'timeout' }, healthy, config()).detail).toContain('last status: none');
  });
});

describe('verdictForPage: the real page and the preflight, together', () => {
  const goodPre = { kind: 'http', ok: true, status: 204 } as PreflightProbe;
  const refusedPre = { kind: 'http', ok: false, status: 403, code: undefined } as PreflightProbe;
  const mismatchPre = { kind: 'http', ok: false, status: 404, code: undefined } as PreflightProbe;
  const noPre = { kind: 'network', ok: false, reason: 'refused' } as PreflightProbe;
  const response = (status: number, code?: string, pageOrigin = ORIGIN): PageOutcome => ({ kind: 'response', status, pageOrigin, code });

  it('is ok only for 200 from app://shipcheck with a good preflight', () => {
    const found = verdictForPage(response(200), goodPre, config());
    expect(found).toMatchObject({ key: 'ok', exit: 0 });
    expect(found.detail).toContain('answered 200');
  });

  it('a 200 with a bad preflight is not ok: the origin refused is 27, any other deviation is 30', () => {
    expect(verdictForPage(response(200), refusedPre, config()).key).toBe('origin_refused');
    expect(verdictForPage(response(200), mismatchPre, config())).toMatchObject({ key: 'preflight_mismatch', exit: 30 });
    expect(verdictForPage(response(200), noPre, config()).key).toBe('backend_unreachable');
  });

  it('a page that is not app://shipcheck is not the real app', () => {
    const found = verdictForPage(response(200, undefined, 'http://evil.test'), goodPre, config());
    expect(found.key).toBe('page_call_failed');
    expect(found.detail).toContain('http://evil.test');
    // also when the page's call was refused: the origin is wrong first
    expect(verdictForPage(response(401, 'auth.token_invalid', 'http://evil.test'), goodPre, config()).key).toBe('page_call_failed');
  });

  it.each([
    // the page's own refusals keep the codes of the probes (25 and 26) only with the documented error code
    [401, 'auth.token_invalid', goodPre, 'token_rejected'],
    [401, 'auth.token_invalid', refusedPre, 'token_rejected'],
    [401, 'auth.token_missing', goodPre, 'page_call_failed'],
    [401, undefined, goodPre, 'page_call_failed'],
    [403, 'request.host_not_allowed', goodPre, 'host_refused'],
    [403, 'request.host_not_allowed', refusedPre, 'host_refused'],
    // another 403 is the origin when the preflight shows it, else the page's failure
    [403, undefined, refusedPre, 'origin_refused'],
    [403, 'something.else', goodPre, 'page_call_failed'],
    [403, undefined, goodPre, 'page_call_failed'],
    // any other status is the page's failure, unless the preflight shows a refusal or no backend
    [404, undefined, goodPre, 'page_call_failed'],
    [500, undefined, goodPre, 'page_call_failed'],
    [404, undefined, mismatchPre, 'page_call_failed'],
    [404, undefined, refusedPre, 'origin_refused'],
    [500, undefined, noPre, 'backend_unreachable'],
  ] as Array<[number, string | undefined, PreflightProbe, ResultKey]>)('the page got %i %s with this preflight -> %s', (status, code, pre, key) => {
    expect(verdictForPage(response(status, code), pre, config()).key).toBe(key);
  });

  it('the page-level refusals say they are the same refusal the probes see, with the status and the code', () => {
    const token = verdictForPage(response(401, 'auth.token_invalid'), goodPre, config());
    expect(token).toMatchObject({ key: 'token_rejected', exit: 25 });
    expect(token.detail).toContain('401 auth.token_invalid');
    const host = verdictForPage(response(403, 'request.host_not_allowed'), goodPre, config());
    expect(host).toMatchObject({ key: 'host_refused', exit: 26 });
    expect(host.detail).toContain('403 request.host_not_allowed');
    expect(host.detail).toContain('SHIPCHECK_ALLOWED_HOSTS');
    const other = verdictForPage(response(418, 'tea.pot'), goodPre, config());
    expect(other).toMatchObject({ key: 'page_call_failed', exit: 28 });
    expect(other.detail).toContain('418 tea.pot');
  });

  it('a call that failed in the browser is explained by the preflight when it is wrong, else a page failure', () => {
    const failedCall: PageOutcome = { kind: 'failed', error: 'net::ERR_FAILED' };
    expect(verdictForPage(failedCall, refusedPre, config()).key).toBe('origin_refused');
    expect(verdictForPage(failedCall, mismatchPre, config()).key).toBe('preflight_mismatch');
    const other = verdictForPage(failedCall, goodPre, config());
    expect(other.key).toBe('page_call_failed');
    expect(other.detail).toContain('net::ERR_FAILED');
  });

  it('no call at all is page_call_missing, with the budget', () => {
    const found = verdictForPage({ kind: 'none' }, goodPre, config({ pageMs: 777 }));
    expect(found).toMatchObject({ key: 'page_call_missing', exit: EXIT.page_call_missing });
    expect(found.detail).toContain('777 ms');
  });
});

describe('runCheck: the whole check with a fake app', () => {
  const healthyAnswers: Record<string, HttpResult> = {
    'GET anonymous': answer(401, { code: 'auth.token_missing' }),
    'GET token': answer(200, { status: 'UP' }),
    OPTIONS: answer(204, undefined, {
      'access-control-allow-origin': ORIGIN,
      'access-control-allow-methods': 'GET, POST, PATCH, DELETE, OPTIONS',
      'access-control-allow-headers': 'Authorization, Content-Type',
    }),
  };
  const backend =
    (answers: Record<string, HttpResult> = healthyAnswers): Requester =>
    async (options) => {
      const key = options.method === 'OPTIONS' ? 'OPTIONS' : options.headers?.['Authorization'] ? 'GET token' : 'GET anonymous';
      return answers[key] as HttpResult;
    };

  interface FakeDriver extends Driver {
    closed: number;
    waits: number[];
    pages: number[];
  }
  const driver = (shell: ShellOutcome, page: PageOutcome, over: Partial<Driver> = {}): FakeDriver => {
    const fake: FakeDriver = {
      closed: 0,
      waits: [],
      pages: [],
      async waitForShell(ms) {
        fake.waits.push(ms);
        return shell;
      },
      async observePageHealth(ms) {
        fake.pages.push(ms);
        return page;
      },
      async logTail() {
        return [`started with ${TOKEN}`, 'state starting'];
      },
      async close() {
        fake.closed += 1;
      },
      ...over,
    };
    return fake;
  };

  const run = async (fake: FakeDriver | Error, request: Requester = backend()) => {
    const out: string[] = [];
    const err: string[] = [];
    const reporter = createReporter({ out: (text) => out.push(text), err: (text) => err.push(text), token: TOKEN });
    const code = await runCheck(config(), {
      open: async () => {
        if (fake instanceof Error) throw fake;
        return fake;
      },
      request,
      reporter,
    });
    return { code, out: out.join(''), err: err.join('') };
  };

  const ready: ShellOutcome = { kind: 'status', status: { state: 'ready' } };
  const okPage: PageOutcome = { kind: 'response', status: 200, pageOrigin: ORIGIN };

  it('exits 0 only when the shell is ready and the page got 200, and says so on stdout', async () => {
    const fake = driver(ready, okPage);
    const { code, out, err } = await run(fake);
    expect(code).toBe(0);
    expect(err).toBe('');
    expect(out).toContain('shell status ready');
    expect(out).toContain('page call GET http://backend:8080/api/v1/health -> 200 from app://shipcheck');
    expect(out).toContain('CORS preflight OPTIONS /api/v1/settings from app://shipcheck -> 204, allow-origin app://shipcheck');
    expect(out).toContain('ok (exit 0)');
    expect(fake.waits).toEqual([1000]);
    expect(fake.pages).toEqual([1000]);
    expect(fake.closed).toBe(1);
  });

  it('does not look at the page when the shell is not ready, and exits with the key of the diagnosis', async () => {
    const fake = driver({ kind: 'status', status: { state: 'failed', code: 'backend.start_timeout', params: { seconds: 60 } } }, okPage);
    const { code, err } = await run(fake, async () => refused);
    expect(code).toBe(EXIT.backend_unreachable);
    expect(err).toContain(`FAILED backend_unreachable (exit ${EXIT.backend_unreachable})`);
    expect(err).toContain('connection refused');
    expect(fake.pages).toEqual([]);
    expect(fake.closed).toBe(1);
  });

  it.each([
    ['the page call is fine but the preflight carries no CORS headers', ready, okPage, { ...healthyAnswers, OPTIONS: answer(204) }, 'origin_refused'],
    ['the origin is refused in the browser', ready, { kind: 'failed', error: 'net::ERR_FAILED' } as PageOutcome, { ...healthyAnswers, OPTIONS: answer(403) }, 'origin_refused'],
    ['the page never calls', ready, { kind: 'none' } as PageOutcome, healthyAnswers, 'page_call_missing'],
    ['the page call is fine but the preflight answers 404', ready, okPage, { ...healthyAnswers, OPTIONS: answer(404) }, 'preflight_mismatch'],
    [
      'the page call is fine but the preflight does not allow PATCH',
      ready,
      okPage,
      { ...healthyAnswers, OPTIONS: answer(204, undefined, { 'access-control-allow-origin': ORIGIN, 'access-control-allow-methods': 'GET', 'access-control-allow-headers': 'authorization, content-type' }) },
      'preflight_mismatch',
    ],
    ['the page gets 401 auth.token_invalid', ready, { kind: 'response', status: 401, pageOrigin: ORIGIN, code: 'auth.token_invalid' } as PageOutcome, healthyAnswers, 'token_rejected'],
    ['the page gets a 401 with another code', ready, { kind: 'response', status: 401, pageOrigin: ORIGIN, code: 'auth.token_missing' } as PageOutcome, healthyAnswers, 'page_call_failed'],
    ['the page gets 403 request.host_not_allowed', ready, { kind: 'response', status: 403, pageOrigin: ORIGIN, code: 'request.host_not_allowed' } as PageOutcome, healthyAnswers, 'host_refused'],
    ['the page gets a 500', ready, { kind: 'response', status: 500, pageOrigin: ORIGIN } as PageOutcome, healthyAnswers, 'page_call_failed'],
    ['the shell times out while the backend answers', { kind: 'timeout' } as ShellOutcome, okPage, healthyAnswers, 'electron_failed'],
    ['the shell has no preload', { kind: 'no_api' } as ShellOutcome, okPage, healthyAnswers, 'electron_failed'],
  ] as Array<[string, ShellOutcome, PageOutcome, Record<string, HttpResult>, ResultKey]>)('%s -> %s', async (_name, shell, page, answers, key) => {
    const { code, err } = await run(driver(shell, page), backend(answers));
    expect(code).toBe(EXIT[key]);
    expect(err).toContain(`FAILED ${key} (exit ${EXIT[key]})`);
  });

  it('reports a page that failed in the browser, and a preflight nobody answers', async () => {
    const failedPage = await run(driver(ready, { kind: 'failed', error: 'net::ERR_FAILED' }));
    expect(failedPage.out).toContain('failed in the browser: net::ERR_FAILED');
    expect(failedPage.code).toBe(EXIT.page_call_failed);
    const missing = await run(driver(ready, { kind: 'none' }), backend({ ...healthyAnswers, OPTIONS: refused }));
    expect(missing.out).toContain('not seen within 1000 ms');
    expect(missing.out).toContain('no answer (connection refused)');
    expect(missing.code).toBe(EXIT.page_call_missing);
  });

  it('exits electron_failed when Electron does not start, with nothing to close', async () => {
    const { code, err } = await run(new Error(`launch failed for ${TOKEN}`));
    expect(code).toBe(EXIT.electron_failed);
    expect(err).toContain('FAILED electron_failed');
    expect(err).toContain('launch failed for [redacted]');
    expect(err).not.toContain(TOKEN);
  });

  it('blames the app when it stops answering the check, and still closes it', async () => {
    const fake = driver(ready, okPage, {
      async waitForShell() {
        throw new Error('the page could not be read: closed');
      },
    });
    const { code, err } = await run(fake);
    expect(code).toBe(EXIT.electron_failed);
    expect(err).toContain('the app stopped answering the check: the page could not be read: closed');
    expect(fake.closed).toBe(1);
  });

  it('prints the tail of the app log on a failure, never on success, redacted', async () => {
    const failing = await run(driver({ kind: 'timeout' }, okPage), async () => refused);
    expect(failing.err).toContain('log> started with [redacted]');
    expect(failing.err).toContain('log> state starting');
    const passing = await run(driver(ready, okPage));
    expect(passing.err).not.toContain('log>');
  });

  it('survives a log that cannot be read and a close that fails', async () => {
    const fake = driver({ kind: 'timeout' }, okPage, {
      async logTail() {
        throw new Error('no log');
      },
      async close() {
        throw new Error('already gone');
      },
    });
    const { code, err } = await run(fake, async () => refused);
    expect(code).toBe(EXIT.backend_unreachable);
    expect(err).toContain('FAILED backend_unreachable');
  });

  it('never writes the token to stdout or stderr, whatever happens', async () => {
    const cases: Array<[ShellOutcome, PageOutcome, Record<string, HttpResult>]> = [
      [ready, okPage, healthyAnswers],
      [ready, { kind: 'none' }, healthyAnswers],
      [ready, { kind: 'response', status: 401, pageOrigin: ORIGIN, code: 'auth.token_invalid' }, { ...healthyAnswers, OPTIONS: answer(404, { echo: TOKEN }) }],
      [{ kind: 'timeout' }, okPage, { ...healthyAnswers, 'GET token': answer(401, { code: 'auth.token_invalid', echo: TOKEN }) }],
      [{ kind: 'status', status: { state: 'failed', code: 'backend.contract_mismatch', params: { status: 401 } } }, okPage, { ...healthyAnswers, 'GET token': answer(401, { code: `bad ${TOKEN}` }) }],
    ];
    for (const [shell, page, answers] of cases) {
      const { out, err } = await run(driver(shell, page), backend(answers));
      expect(out + err).not.toContain(TOKEN);
    }
  });
});

describe('main: the entry with its pieces injected', () => {
  const lane = path.resolve(import.meta.dirname, '../..');
  const everything = { existsSync: () => true };
  const capture = () => {
    const out: string[] = [];
    const err: string[] = [];
    return { io: { out: (text: string) => out.push(text), err: (text: string) => err.push(text) }, out, err };
  };

  it('exits config_invalid, naming each variable and never its value, when the environment is wrong', async () => {
    const { io, out, err } = capture();
    const code = await main({ [VAR_URL]: 'nonsense', [VAR_TOKEN]: 'with space' }, io);
    expect(code).toBe(EXIT.config_invalid);
    expect(out).toEqual([]);
    expect(err.join('')).toContain(`FAILED config_invalid (exit ${EXIT.config_invalid}): ${VAR_URL}`);
    expect(err.join('')).toContain(`${VAR_TOKEN} is not a valid token`);
    expect(err.join('')).not.toContain('with space');
  });

  it('exits config_invalid when the app folder is not built or the frontend build is missing, before starting anything', async () => {
    const { io, err } = capture();
    let opened = false;
    const code = await main(env({ [VAR_APP_DIR]: '/nowhere', [VAR_RENDERER_DIR]: '/nowhere/build' }), {
      ...io,
      fs: { existsSync: () => false },
      open: async () => {
        opened = true;
        throw new Error('must not start');
      },
    });
    expect(code).toBe(EXIT.config_invalid);
    expect(opened).toBe(false);
    expect(err.join('')).toContain('make -C frontend build');
  });

  it('defaults the app folder to the lane folder', async () => {
    const { io } = capture();
    let given: CheckConfig | undefined;
    await main(env(), {
      ...io,
      fs: everything,
      request: async () => refused,
      open: async (config) => {
        given = config;
        throw new Error('stop here');
      },
    });
    expect(given?.appDir).toBe(lane);
  });

  it('runs the check with the injected app and backend', async () => {
    const { io, out } = capture();
    const code = await main(env(), {
      ...io,
      fs: everything,
      request: async (options) =>
        options.method === 'OPTIONS'
          ? answer(204, undefined, {
              'access-control-allow-origin': ORIGIN,
              'access-control-allow-methods': 'PATCH',
              'access-control-allow-headers': 'authorization, content-type',
            })
          : answer(200),
      open: async () => ({
        waitForShell: async () => ({ kind: 'status', status: { state: 'ready' } as BackendStatus }),
        observePageHealth: async () => ({ kind: 'response', status: 200, pageOrigin: ORIGIN }),
        logTail: async () => [],
        close: async () => undefined,
      }),
    });
    expect(code).toBe(0);
    expect(out.join('')).toContain('ok (exit 0)');
  });
});

describe('helpers of the Electron side', () => {
  it('isHealthUrl matches the backend health URL and nothing else', () => {
    const origin = 'http://backend:8080';
    expect(isHealthUrl('http://backend:8080/api/v1/health', origin)).toBe(true);
    expect(isHealthUrl('http://backend:8080/api/v1/health?x=1', origin)).toBe(true);
    expect(isHealthUrl('http://backend:8080/api/v1/healthz', origin)).toBe(false);
    expect(isHealthUrl('http://backend:8080/api/v1/settings', origin)).toBe(false);
    expect(isHealthUrl('http://other:8080/api/v1/health', origin)).toBe(false);
    expect(isHealthUrl('http://backend:9090/api/v1/health', origin)).toBe(false);
    expect(isHealthUrl('app://shipcheck/api/v1/health', origin)).toBe(false);
    expect(isHealthUrl('not a url', origin)).toBe(false);
  });

  it('isHealthUrl compares parsed origins: the case of the host and a default port do not matter', () => {
    expect(isHealthUrl('http://BACKEND:8080/api/v1/health', 'http://backend:8080')).toBe(true);
    expect(isHealthUrl('http://backend:8080/api/v1/health', 'http://BACKEND:8080')).toBe(true);
    expect(isHealthUrl('http://backend/api/v1/health', 'http://backend:80')).toBe(true);
    expect(isHealthUrl('http://backend:80/api/v1/health', 'http://backend:80')).toBe(true);
    expect(isHealthUrl('http://backend:80/api/v1/health', 'http://backend:8080')).toBe(false);
    expect(isHealthUrl('http://127.0.0.1:8080/api/v1/health', 'http://127.0.0.1:8080')).toBe(true);
    expect(isHealthUrl('http://[::1]:8080/api/v1/health', 'http://[::1]:8080')).toBe(true);
    expect(isHealthUrl('http://[::1]:8080/api/v1/health', 'http://127.0.0.1:8080')).toBe(false);
    // the scheme is part of the origin, and the path is exact (a trailing slash is another path)
    expect(isHealthUrl('https://backend:8080/api/v1/health', 'http://backend:8080')).toBe(false);
    expect(isHealthUrl('http://backend:8080/api/v1/health/', 'http://backend:8080')).toBe(false);
    expect(isHealthUrl('http://backend:8080/api/v1/health', 'not an origin')).toBe(false);
    // user info does not change the host the request goes to, nor does it match another one
    expect(isHealthUrl('http://backend:8080@evil:8080/api/v1/health', 'http://backend:8080')).toBe(false);
  });

  it('originOfPage reads the origin of a custom scheme (URL.origin is "null" for it)', () => {
    expect(new URL('app://shipcheck/index.html').origin).toBe('null');
    expect(originOfPage('app://shipcheck/index.html')).toBe('app://shipcheck');
    expect(originOfPage('http://localhost:4200/')).toBe('http://localhost:4200');
    expect(originOfPage('garbage')).toBe('garbage');
  });

  it('starts Electron through @playwright/test, the package the functional harness uses, not playwright-core', () => {
    const script = laneFile('scripts', 'external-check.mjs');
    expect(script).toContain("import('@playwright/test')");
    expect(script).not.toContain('playwright-core');
    expect(laneFile('tests', 'support', 'launch.ts')).toContain("from '@playwright/test'");
  });

  it('lastLines keeps the end of a log without blank lines', () => {
    expect(lastLines('a\n\nb\n  \nc\nd\n', 2)).toEqual(['c', 'd']);
    expect(lastLines('', 5)).toEqual([]);
  });
});

describe('the container pieces of the entry (content checks; the run itself is in the functional tests)', () => {
  const compose = laneFile('docker-compose.external.yml');
  const serviceBlock = (): string => {
    const start = compose.indexOf('  desktop-external:');
    expect(start, 'service desktop-external').toBeGreaterThan(-1);
    const end = compose.slice(start).search(/\n\S/); // the next top-level key
    return end === -1 ? compose.slice(start) : compose.slice(start, start + end);
  };

  it('defines desktop-external: no published port, read-only root, no new privileges, no capabilities, non-root', () => {
    const block = serviceBlock();
    expect(block).not.toMatch(/^\s+ports:/m);
    expect(block).not.toMatch(/network_mode/);
    expect(block).toMatch(/^\s+read_only: true$/m);
    expect(block).toContain('no-new-privileges:true');
    expect(block).toMatch(/cap_drop: \[ALL\]/);
    expect(block).toMatch(/^\s+user: "1000:1000"$/m);
    expect(block).toMatch(/^\s+command: \["external"\]$/m);
  });

  it('joins the project network that already exists and never creates one', () => {
    expect(compose).toMatch(/networks:\n {2}default:\n {4}name: \$\{SHIPCHECK_EXTERNAL_NETWORK:-shipcheck_default\}\n {4}external: true/);
  });

  it('takes the URL (default http://backend:8080) and the token from interpolation, the token required and never written', () => {
    const block = serviceBlock();
    expect(block).toContain('SHIPCHECK_DESKTOP_BACKEND_URL: ${SHIPCHECK_DESKTOP_BACKEND_URL:-http://backend:8080}');
    expect(block).toMatch(/SHIPCHECK_SESSION_TOKEN: "\$\{SHIPCHECK_SESSION_TOKEN:\?[^}]+\}"/);
    expect(block).not.toMatch(/SHIPCHECK_SESSION_TOKEN: [^"]/);
    expect(block).not.toMatch(/command:.*TOKEN/);
  });

  it('passes the three budgets through, empty meaning the default, and the README lists every optional variable', () => {
    const block = serviceBlock();
    for (const name of [VAR_READY_MS, VAR_PAGE_MS, VAR_LAUNCH_MS]) {
      expect(block, name).toContain(`${name}: \${${name}:-}`);
    }
    const readme = laneFile('README.md');
    const optional = [
      'SHIPCHECK_DESKTOP_LOG_LEVEL',
      'SHIPCHECK_EXTERNAL_PROJECT',
      'SHIPCHECK_EXTERNAL_NETWORK',
      VAR_READY_MS,
      VAR_PAGE_MS,
      VAR_LAUNCH_MS,
      VAR_APP_DIR,
      'SHIPCHECK_EXTERNAL_WORK',
    ];
    for (const name of optional) expect(readme, `${name} is not in desktop/README.md`).toContain(`\`${name}\``);
    expect(laneFile('scripts', 'container-run.sh')).toContain('SHIPCHECK_EXTERNAL_WORK');
  });

  it('mounts the lane folder and the frontend build read-only, and nothing else writable but memory', () => {
    const block = serviceBlock();
    expect(block).toMatch(/source: \.\n\s+target: \/src\n\s+read_only: true/);
    expect(block).toMatch(/source: \.\.\/frontend\/dist\/shipcheck\/browser\n\s+target: \/frontend-build\n\s+read_only: true/);
    expect(block).toMatch(/create_host_path: false/);
    expect(block).toMatch(/tmpfs:/);
    expect(block).toMatch(/\/work/);
    expect(block).toMatch(/\/tmp/);
  });

  it('container-run.sh has the external mode: a private work folder, a build, Xvfb, the script, its exit code', () => {
    const script = laneFile('scripts', 'container-run.sh');
    expect(script).toMatch(/^\s+external\)/m);
    expect(script).toContain('scripts/external-check.mjs');
    expect(script).toContain('xvfb-run');
    expect(script).toContain('echo $? > external.exit'); // the script's code survives xvfb-run's own cleanup error
    expect(script).toMatch(/ln -sfn "\$IMAGE\/node_modules"/);
    expect(script).not.toMatch(/SESSION_TOKEN/);
  });

  it('the Makefile has the external target, checks the network before running, and never puts the token on a command line', () => {
    const makefile = laneFile('Makefile');
    expect(makefile).toMatch(/^\.PHONY:.*\bexternal\b/m);
    expect(makefile).toMatch(/^external:/m);
    expect(makefile).toContain('docker network ls');
    expect(makefile).toContain('docker-compose.external.yml');
    expect(makefile).not.toMatch(/-e\s+SHIPCHECK_SESSION_TOKEN/);
    expect(makefile).not.toMatch(/SHIPCHECK_SESSION_TOKEN=/);
  });
});
