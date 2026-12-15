// The lifecycle checks CP4, CP5, CP9, CP10, CP13 and CP17 of docs/desktop.md 10.1 against REAL
// processes: the production supervisor (`createSupervisor`) spawns the fake backend
// (tests/fixtures/fake-backend/backend.cjs), which behaves, or misbehaves, as each test asks.
// There is no Electron here; the Electron-level checks (CP18 to CP21) are in backend-electron.spec.ts.
// Nothing starts the real backend or PostgreSQL (DECISIONS.md #25 point 5).
import { expect, test } from '@playwright/test';
import * as fs from 'node:fs';
import * as http from 'node:http';
import * as net from 'node:net';
import * as path from 'node:path';
import { createSupervisor } from '../../src/main/backend/factory';
import { STOP_GRACE_MS, STOP_KILL_WAIT_MS } from '../../src/main/constants';
import type { Timings } from '../../src/main/backend/managed';
import type { BackendStatus } from '../../src/shared/types';
import type { BackendSupervisor } from '../../src/main/supervisor';
import {
  FakeWorkspace,
  filesContaining,
  listProcesses,
  processesWith,
  waitFor,
  type FakeBehavior,
} from '../support/process-fixtures';
import { memoryLogger, type MemoryLogger } from '../support/memory-logger';

interface Rig {
  ws: FakeWorkspace;
  supervisor: BackendSupervisor;
  logger: MemoryLogger;
  statuses: BackendStatus[];
  originChanges: number;
  userData: string;
  logsDir: string;
  dataDir: string;
}

const rigs: Rig[] = [];

/** The host environment without SHIPCHECK_* (a run of the real stack may have left some). */
function hostEnv(): Record<string, string> {
  const env: Record<string, string> = {};
  for (const [name, value] of Object.entries(process.env)) {
    if (value !== undefined && !name.startsWith('SHIPCHECK_')) env[name] = value;
  }
  return env;
}

function rig(
  behavior: FakeBehavior,
  options: { timings?: Partial<Timings>; packaged?: boolean; ignoreSecrets?: boolean } = {},
): Rig {
  const ws = FakeWorkspace.create(behavior);
  const userData = path.join(ws.dir, 'user-data');
  const logsDir = path.join(userData, 'logs');
  fs.mkdirSync(logsDir, { recursive: true });
  const logger = memoryLogger('debug', { ignoreSecrets: options.ignoreSecrets === true });
  const packaged = options.packaged ?? false;
  const supervisor = createSupervisor(
    {
      logger: logger.logger,
      env: packaged ? hostEnv() : { ...hostEnv(), ...ws.devEnv() },
      isPackaged: packaged,
      platform: process.platform,
      resourcesPath: packaged ? ws.packagedResources() : path.join(ws.dir, 'resources'),
      userDataDir: userData,
      logsDir,
    },
    options.timings === undefined ? {} : { timings: options.timings },
  );
  const entry: Rig = {
    ws,
    supervisor,
    logger,
    statuses: [],
    originChanges: 0,
    userData,
    logsDir,
    dataDir: path.join(userData, 'data'),
  };
  supervisor.onStatus((status) => entry.statuses.push(status));
  supervisor.onOriginChange(() => (entry.originChanges += 1));
  rigs.push(entry);
  return entry;
}

async function begin(r: Rig): Promise<void> {
  await r.supervisor.prepare();
  await r.supervisor.start();
}

async function reach(r: Rig, wanted: (status: BackendStatus) => boolean, what: string, timeoutMs = 20_000): Promise<BackendStatus> {
  return waitFor(() => r.statuses.find(wanted), what, timeoutMs);
}

const states = (r: Rig): string[] => r.statuses.map((status) => status.state);
const portOf = (r: Rig): number => Number(new URL(r.supervisor.getOrigin() as string).port);
const gone = (r: Rig): Promise<unknown> => waitFor(() => r.ws.processes().length === 0, 'the backend processes to be gone');

test.afterEach(async () => {
  while (rigs.length > 0) {
    const entry = rigs.pop() as Rig;
    await entry.supervisor.stop('test cleanup').catch(() => undefined);
    entry.ws.dispose();
  }
});

test.describe('the happy path (CP4, CP5, CP13)', () => {
  test('CP4 CP5: the backend gets 127.0.0.1 and the port, the token is sent only after the 401, then it is ready', async () => {
    const r = rig({ postgres: true });
    await begin(r);
    await reach(r, (status) => status.state === 'ready', 'ready');
    const port = portOf(r);

    const info = r.ws.info(1);
    expect(info?.address).toMatchObject({ address: '127.0.0.1', port });
    expect(info?.env['SHIPCHECK_PORT']).toBe(String(port));
    expect(info?.env['SHIPCHECK_ALLOWED_ORIGINS']).toBe('app://shipcheck');
    expect(info?.env['SHIPCHECK_DATA_DIR']).toBe(r.dataDir);
    expect(info?.envNames).not.toContain('SHIPCHECK_ALLOWED_HOSTS');
    expect(info?.tokenLength).toBe(43);

    const requests = r.ws.requests();
    expect(requests.length).toBeGreaterThanOrEqual(2);
    expect(requests.every((q) => q.method === 'GET' && q.url === '/api/v1/health')).toBe(true);
    // CP4: what the backend saw is exactly what Electron is documented to send.
    expect(requests.every((q) => q.host === `127.0.0.1:${port}` && q.local === '127.0.0.1')).toBe(true);
    // CP5: the first request carries no credentials; no request ever carried a wrong token.
    expect(requests[0]?.auth).toBe('none');
    expect(requests.some((q) => q.auth === 'valid')).toBe(true);
    expect(requests.some((q) => q.auth === 'invalid')).toBe(false);
    const firstValid = requests.findIndex((q) => q.auth === 'valid');
    expect(requests.slice(0, firstValid).every((q) => q.auth === 'none')).toBe(true);

    expect(r.supervisor.getConnection()).toEqual({
      baseUrl: `http://127.0.0.1:${port}/api/v1`,
      token: info?.token,
    });
    expect(fs.statSync(r.dataDir).mode & 0o777).toBe(0o700);
    expect(states(r)).toEqual(['starting', 'ready']);
  });

  test('CP13: the token is in no command line, no log and no file of the user-data folder', async () => {
    const r = rig({ printToken: true });
    await begin(r);
    await reach(r, (status) => status.state === 'ready', 'ready');
    const token = r.ws.tokenOf(1);
    // Wait until the backend's printed lines have reached backend.log (the output is read asynchronously).
    const backendLog = path.join(r.logsDir, 'backend.log');
    await waitFor(() => fs.existsSync(backendLog) && fs.readFileSync(backendLog, 'utf8').includes('listening on'), 'backend.log');

    for (const row of listProcesses()) expect(row.args, `command line of pid ${row.pid}`).not.toContain(token);
    expect(r.ws.info(1)?.argv.join(' ')).not.toContain(token);
    expect(r.logger.text()).not.toContain(token);
    await r.supervisor.stop('test');
    expect(filesContaining(r.userData, [token, token.slice(0, 20), token.slice(20)])).toEqual([]);
    const text = fs.readFileSync(backendLog, 'utf8');
    expect(text).toContain('[redacted]');
    expect(text).toContain('héllo ünïcode ✓');
    expect(text).not.toMatch(/\u001b\[/);
  });

  test('CP13: a logger that redacts nothing still never sees the token, from a real start to a real stop', async () => {
    const r = rig({}, { ignoreSecrets: true });
    await begin(r);
    await reach(r, (status) => status.state === 'ready', 'ready');
    const token = r.ws.tokenOf(1);
    await r.supervisor.stop('test');
    expect(r.logger.text().length).toBeGreaterThan(0);
    expect(r.logger.text()).not.toContain(token);
    expect(JSON.stringify(r.statuses)).not.toContain(token);
    expect(fs.readFileSync(path.join(r.logsDir, 'backend.log'), 'utf8')).not.toContain(token);
  });

  test('CP5: a 503 with the token keeps the wait going until the first 200', async () => {
    const r = rig({ healthDownMs: 1200 });
    await begin(r);
    await reach(r, (status) => status.state === 'ready', 'ready');
    const valid = r.ws.requests().filter((q) => q.auth === 'valid');
    expect(valid.length).toBeGreaterThanOrEqual(3); // 503, 503, ..., 200 at the 250 ms interval
    expect(states(r)).toEqual(['starting', 'ready']);
  });
});

test.describe('contract violations and exits before ready', () => {
  const violations: { name: string; behavior: FakeBehavior; status: number; tokenSent: boolean }[] = [
    { name: 'an unrelated web server on the port (404)', behavior: { squatter: true }, status: 404, tokenSent: false },
    { name: 'a 200 without credentials', behavior: { healthWithoutToken: true }, status: 200, tokenSent: false },
    { name: 'a 401 for the right token', behavior: { rejectValidToken: true }, status: 401, tokenSent: true },
  ];
  for (const violation of violations) {
    test(`CP5: ${violation.name} is backend.contract_mismatch and the child is stopped`, async () => {
      const r = rig(violation.behavior);
      await begin(r);
      const failed = await reach(r, (status) => status.state === 'failed', 'failed');
      expect(failed).toEqual({
        state: 'failed',
        code: 'backend.contract_mismatch',
        params: { status: violation.status },
      });
      // The token reaches a process only after the 401 of phase 1.
      const sent = r.ws.requests().filter((q) => q.auth !== 'none');
      expect(sent.length > 0).toBe(violation.tokenSent);
      expect(sent.every((q) => q.auth === 'valid')).toBe(true);
      await gone(r);
    });
  }

  test('exit 78 is backend.config_invalid and exit 69 is backend.database_failed, neither is retried', async () => {
    for (const [exitCode, code] of [
      [78, 'backend.config_invalid'],
      [69, 'backend.database_failed'],
    ] as const) {
      const r = rig({ failFirstSpawns: 1, failExitCode: exitCode });
      await begin(r);
      const failed = await reach(r, (status) => status.state === 'failed', 'failed');
      expect(failed).toEqual({ state: 'failed', code, params: {} });
      expect(r.ws.spawns()).toBe(1);
    }
  });

  test('an early exit is retried with a new spawn: the third one is ready, with the same token', async () => {
    const r = rig({ failFirstSpawns: 2, failExitCode: 1 });
    await begin(r);
    await reach(r, (status) => status.state === 'ready', 'ready');
    expect(r.ws.spawns()).toBe(3);
    expect(r.ws.tokenOf(3)).toBe(r.ws.tokenOf(1));
    expect(r.ws.requests().filter((q) => q.auth === 'valid').every((q) => q.spawn === 3)).toBe(true);
    expect(r.ws.info(3)?.address?.port).toBe(portOf(r));
  });

  test('three early exits are backend.exited_early; a manual restart then starts afresh', async () => {
    const r = rig({ failFirstSpawns: 3, failExitCode: 1 });
    await begin(r);
    const failed = await reach(r, (status) => status.state === 'failed', 'failed');
    expect(failed).toEqual({ state: 'failed', code: 'backend.exited_early', params: { exitCode: 1, attempts: 3 } });
    expect(r.ws.spawns()).toBe(3);

    await r.supervisor.restart();
    await reach(r, (status) => status.state === 'ready', 'ready after the restart');
    expect(states(r)).toEqual(['starting', 'failed', 'starting', 'ready']);
    expect(r.ws.spawns()).toBe(4);
  });

  test('a backend that never gets healthy is backend.start_timeout and is stopped', async () => {
    const r = rig({ neverUp: true }, { timings: { startTimeoutMs: 1500 } });
    await begin(r);
    const failed = await reach(r, (status) => status.state === 'failed', 'failed');
    expect(failed).toEqual({ state: 'failed', code: 'backend.start_timeout', params: { seconds: 1.5 } });
    await gone(r);
  });
});

test.describe('after ready (section 7)', () => {
  test('a crash restarts the backend on the same port and sweeps the PostgreSQL it left behind', async () => {
    const r = rig(
      { crashSpawns: [1], crashMode: 'sigkill', postgres: true, postgresIgnoresTerm: true },
      { timings: { backoffMs: [100] } },
    );
    await begin(r);
    await reach(r, (status) => status.state === 'restarting', 'restarting');
    await waitFor(() => r.statuses.filter((status) => status.state === 'ready').length === 2, 'ready again');

    expect(r.statuses.map((status) => status.state)).toEqual(['starting', 'ready', 'restarting', 'ready']);
    expect(r.statuses[2]).toEqual({ state: 'restarting', attempt: 1 });
    expect(r.ws.info(2)?.address?.port).toBe(r.ws.info(1)?.address?.port);
    expect(r.originChanges).toBe(0);
    const first = r.ws.info(1);
    const stand = r.ws.postgresPid(1);
    expect(stand).toBeDefined();
    const alive = new Set(r.ws.processes().map((row) => row.pid));
    expect(alive.has(first?.pid as number)).toBe(false);
    expect(alive.has(stand as number)).toBe(false);
    // The new backend and its new PostgreSQL stand-in are the only ones.
    expect([...alive]).toContain(r.ws.info(2)?.pid as number);
    expect([...alive]).toContain(r.ws.postgresPid(2) as number);
  });

  test('four crashes in a row are backend.crashed after three restarts, and nothing is left running', async () => {
    const r = rig(
      { crashSpawns: [1, 2, 3, 4], crashMode: 'exit1', crashAfterReadyMs: 20, postgres: true },
      { timings: { backoffMs: [50] } },
    );
    await begin(r);
    const failed = await reach(r, (status) => status.state === 'failed', 'failed');
    expect(failed).toEqual({ state: 'failed', code: 'backend.crashed', params: { exitCode: 1, restarts: 3 } });
    expect(r.statuses.filter((status) => status.state === 'restarting')).toEqual([
      { state: 'restarting', attempt: 1 },
      { state: 'restarting', attempt: 2 },
      { state: 'restarting', attempt: 3 },
    ]);
    expect(r.ws.spawns()).toBe(4);
    await gone(r);
  });

  test('a crash with exit 0 is a crash like any other: it is restarted', async () => {
    const r = rig({ crashSpawns: [1], crashMode: 'exit0', crashAfterReadyMs: 20 }, { timings: { backoffMs: [50] } });
    await begin(r);
    await waitFor(() => r.statuses.filter((status) => status.state === 'ready').length === 2, 'ready again');
    expect(states(r)).toEqual(['starting', 'ready', 'restarting', 'ready']);
    expect(r.ws.spawns()).toBe(2);
  });

  test('a crash with exit 69 is backend.database_failed with no restart', async () => {
    const r = rig({ crashSpawns: [1], crashMode: 'exit69', crashAfterReadyMs: 20 });
    await begin(r);
    const failed = await reach(r, (status) => status.state === 'failed', 'failed');
    expect(failed).toEqual({ state: 'failed', code: 'backend.database_failed', params: {} });
    expect(r.ws.spawns()).toBe(1);
  });

  test('a crash with exit 78 is backend.config_invalid with no restart', async () => {
    const r = rig({ crashSpawns: [1], crashMode: 'exit78', crashAfterReadyMs: 20 });
    await begin(r);
    const failed = await reach(r, (status) => status.state === 'failed', 'failed');
    expect(failed).toEqual({ state: 'failed', code: 'backend.config_invalid', params: {} });
    expect(r.ws.spawns()).toBe(1);
  });
});

test.describe('the stop ladder (CP9, CP10)', () => {
  async function stopped(
    behavior: FakeBehavior,
    timings: Partial<Timings> = {},
  ): Promise<{ r: Rig; elapsedMs: number }> {
    const r = rig({ postgres: true, ...behavior }, { timings });
    await begin(r);
    await reach(r, (status) => status.state === 'ready', 'ready');
    const stand = r.ws.postgresPid(1);
    expect(stand).toBeDefined();
    const started = Date.now();
    await r.supervisor.stop('test');
    const elapsedMs = Date.now() - started;
    await gone(r);
    return { r, elapsedMs };
  }

  test('CP10: stdin EOF alone stops the backend and its PostgreSQL within the grace period', async () => {
    const { r, elapsedMs } = await stopped({ ignoreSigterm: true });
    // The backend stopped because of the end of its stdin; the SIGTERM it ignores (if it arrived at all) changed nothing.
    expect(r.ws.events().filter((line) => line.startsWith('shutdown'))).toEqual(['shutdown stdin-eof spawn=1']);
    expect(elapsedMs).toBeLessThan(5_000);
  });

  test('CP9: SIGTERM alone stops the backend within the grace period', async () => {
    const { r, elapsedMs } = await stopped({ ignoreStdinEof: true });
    expect(r.ws.events()).toContain('shutdown sigterm spawn=1');
    expect(elapsedMs).toBeLessThan(5_000);
  });

  test('CP10: a backend that ignores stdin and SIGTERM is force-killed with its whole process group', async () => {
    const { r, elapsedMs } = await stopped(
      { ignoreStdinEof: true, ignoreSigterm: true, postgresIgnoresTerm: true },
      { graceMs: 700, killWaitMs: 3000 },
    );
    expect(elapsedMs).toBeGreaterThanOrEqual(650); // it did wait for the grace period
    expect(elapsedMs).toBeLessThan(5_000);
    expect(r.ws.events().some((line) => line.startsWith('shutdown'))).toBe(false);
  });

  test('CP10 with the real numbers: the contract grace period of 10 s passes before the kill', async () => {
    test.setTimeout(STOP_GRACE_MS + STOP_KILL_WAIT_MS + 30_000);
    const r = rig({ ignoreStdinEof: true, ignoreSigterm: true, postgres: true, postgresIgnoresTerm: true });
    await begin(r);
    await reach(r, (status) => status.state === 'ready', 'ready');
    const started = Date.now();
    await r.supervisor.stop('test');
    const elapsedMs = Date.now() - started;
    expect(elapsedMs).toBeGreaterThanOrEqual(STOP_GRACE_MS - 100); // the whole grace period passes before the kill
    expect(elapsedMs).toBeLessThan(STOP_GRACE_MS + STOP_KILL_WAIT_MS + 1_000); // and the kill ends it, within the kill wait
    await gone(r);
  });

  test('a stop while the backend is still starting ends the cycle and leaves no process', async () => {
    const r = rig({ startDelayMs: 8000 });
    await begin(r);
    await waitFor(() => r.ws.spawns() === 1, 'the spawn');
    const started = Date.now();
    await r.supervisor.stop('test');
    expect(Date.now() - started).toBeLessThan(6_000);
    await gone(r);
    expect(r.statuses.at(-1)).toEqual({ state: 'stopping' });
    expect(r.ws.requests().some((q) => q.auth !== 'none')).toBe(false);
  });

  test('stop is idempotent: a second call waits for the same ladder', async () => {
    const r = rig({});
    await begin(r);
    await reach(r, (status) => status.state === 'ready', 'ready');
    await Promise.all([r.supervisor.stop('first'), r.supervisor.stop('second')]);
    await gone(r);
    // One ladder ran: the fake was asked to shut down once.
    expect(r.ws.events().filter((line) => line.startsWith('shutdown'))).toHaveLength(1);
    expect(states(r)).toEqual(['starting', 'ready', 'stopping']);
  });
});

test.describe('the packaged layout (CP15)', () => {
  test('the bundled java under <resources>/backend is started with that folder as its working directory', async () => {
    const r = rig({}, { packaged: true });
    await begin(r);
    await reach(r, (status) => status.state === 'ready', 'ready');
    const info = r.ws.info(1);
    expect(fs.realpathSync(info?.cwd as string)).toBe(fs.realpathSync(path.join(r.ws.dir, 'resources', 'backend')));
    expect(info?.env['QUARKUS_PROFILE']).toBe('desktop');
    expect(info?.argv.slice(-3)).toEqual(['-jar', path.join(r.ws.dir, 'resources', 'backend', 'quarkus-app', 'quarkus-run.jar'), r.ws.markerArg]);
    await r.supervisor.stop('test');
    await gone(r);
  });

  test('a missing java or jar is backend.not_found and nothing is spawned', async () => {
    const r = rig({}, { packaged: true });
    fs.rmSync(path.join(r.ws.dir, 'resources', 'backend', 'quarkus-app', 'quarkus-run.jar'));
    await begin(r);
    const failed = await reach(r, (status) => status.state === 'failed', 'failed');
    expect(failed).toEqual({ state: 'failed', code: 'backend.not_found', params: {} });
    expect(r.ws.spawns()).toBe(0);
  });
});

test.describe('CP17: no listening socket besides the probe, no request except health', () => {
  test('while a whole start and stop runs, the process listens only through the probe and connects only to the backend', async () => {
    const listens: unknown[] = [];
    const connects: unknown[] = [];
    const originalListen = net.Server.prototype.listen;
    const originalConnect = net.Socket.prototype.connect;
    net.Server.prototype.listen = function (this: net.Server, ...args: unknown[]) {
      listens.push(args[0]);
      return (originalListen as (...a: unknown[]) => net.Server).apply(this, args);
    } as typeof net.Server.prototype.listen;
    net.Socket.prototype.connect = function (this: net.Socket, ...args: unknown[]) {
      connects.push(args[0]);
      return (originalConnect as (...a: unknown[]) => net.Socket).apply(this, args);
    } as typeof net.Socket.prototype.connect;
    let port = 0;
    const r = rig({});
    try {
      await begin(r);
      await reach(r, (status) => status.state === 'ready', 'ready');
      port = portOf(r);
      await r.supervisor.stop('test');
    } finally {
      net.Server.prototype.listen = originalListen;
      net.Socket.prototype.connect = originalConnect;
    }

    expect(listens.length).toBeGreaterThanOrEqual(1);
    for (const argument of listens) {
      expect(argument).toEqual({ host: '127.0.0.1', port: expect.any(Number), exclusive: true });
      expect([0, port]).toContain((argument as { port: number }).port);
    }
    expect(connects.length).toBeGreaterThanOrEqual(2);
    for (const argument of connects) {
      // Node calls `connect` again with its normalized arguments, `[options, callback]`.
      const options = Array.isArray(argument) ? argument[0] : argument;
      expect(options).toMatchObject({ host: '127.0.0.1', port });
    }
    // What the backend itself saw: only the health path, only from the loopback.
    const requests = r.ws.requests();
    expect(requests.every((q) => q.method === 'GET' && q.url === '/api/v1/health')).toBe(true);
  });
});

test.describe('the process listing', () => {
  test('the fake backend and its PostgreSQL stand-in carry the marker, and both are gone after the stop', async () => {
    const r = rig({ postgres: true });
    await begin(r);
    await reach(r, (status) => status.state === 'ready', 'ready');
    const rows = processesWith(r.ws.marker);
    expect(rows.length).toBe(2);
    // Same process group: the group is what the ladder kills (section 6.1).
    expect(new Set(rows.map((row) => row.pgid)).size).toBe(1);
    await r.supervisor.stop('test');
    await gone(r);
  });
});

/** One raw request to the fake, with any headers (Node lets a test choose `Host`). */
function raw(
  port: number,
  method: string,
  headers: Record<string, string>,
  urlPath = '/api/v1/settings',
): Promise<{ status: number; headers: http.IncomingHttpHeaders }> {
  return new Promise((resolve, reject) => {
    const request = http.request({ host: '127.0.0.1', port, method, path: urlPath, headers, agent: false }, (response) => {
      response.resume();
      response.once('end', () => resolve({ status: response.statusCode ?? 0, headers: response.headers }));
    });
    request.once('error', reject);
    request.end();
  });
}

test.describe('the fake backend keeps the contract it stands in for (docs/api.md, so that these tests mean something)', () => {
  test('Host: the host part is exactly 127.0.0.1 or localhost on any port; anything else is 403 request.host_not_allowed', async () => {
    const r = rig({});
    await begin(r);
    await reach(r, (status) => status.state === 'ready', 'ready');
    const port = portOf(r);
    const answer = async (host: string) => (await raw(port, 'GET', { Host: host })).status;
    // Allowed (no token: the next gate is the 401).
    for (const host of [`127.0.0.1:${port}`, '127.0.0.1', '127.0.0.1:1', `localhost:${port}`, 'localhost', 'localhost:9']) {
      expect(await answer(host), host).toBe(401);
    }
    // Not allowed: a prefix, a suffix, a look-alike, another host, an empty or unparsable one.
    for (const host of [
      'localhost.evil.test',
      `localhost.evil.test:${port}`,
      'localhostx',
      '127.0.0.1.evil.test',
      `127.0.0.10:${port}`,
      '1127.0.0.1',
      'evil.test',
      `evil.test:${port}`,
      '[::1]',
      `[::1]:${port}`,
    ]) {
      expect(await answer(host), host).toBe(403);
    }
  });

  test('CORS preflight: 204 for the exact origin with the methods of docs/api.md 0.2.0, none of it for any other origin', async () => {
    const r = rig({});
    await begin(r);
    await reach(r, (status) => status.state === 'ready', 'ready');
    const port = portOf(r);
    const preflight = (origin: string) =>
      raw(port, 'OPTIONS', {
        Origin: origin,
        'Access-Control-Request-Method': 'PATCH',
        'Access-Control-Request-Headers': 'authorization,content-type',
      });

    const allowed = await preflight('app://shipcheck');
    expect(allowed.status).toBe(204);
    expect(allowed.headers['access-control-allow-origin']).toBe('app://shipcheck');
    expect(allowed.headers['access-control-allow-methods']).toBe('GET, POST, PATCH, DELETE, OPTIONS');
    expect(allowed.headers['access-control-allow-headers']).toBe('Authorization, Content-Type');

    for (const origin of ['null', 'app://other', 'app://shipcheck.evil.test', 'http://localhost:4200', '*']) {
      const refused = await preflight(origin);
      expect(refused.status, origin).toBe(403);
      expect(Object.keys(refused.headers).filter((name) => name.startsWith('access-control-')), origin).toEqual([]);
    }
  });
});
