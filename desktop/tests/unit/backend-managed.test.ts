import * as path from 'node:path';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ENV } from '../../src/main/backend/env';
import {
  EXIT_CONFIG,
  EXIT_DATABASE,
  HEALTH_INTERVAL_MS,
  MAX_RESTARTS,
  MAX_START_ATTEMPTS,
  ORIGIN,
  RESTART_BACKOFF_MS,
  RESTART_WINDOW_MS,
  START_TIMEOUT_MS,
  STOP_GRACE_MS,
  TOKEN_BYTES,
} from '../../src/main/constants';
import { errnoError } from '../support/fake-child';
import { DOWN, ManagedHarness, MISSING, UP } from '../support/managed-harness';

beforeEach(() => {
  vi.useFakeTimers();
});
afterEach(() => {
  vi.useRealTimers();
});

const ORIGIN_OF = (port: number) => `http://127.0.0.1:${port}`;

describe('prepare: the token and the port (sections 2.3, 2.4)', () => {
  it('generates a 43-character base64url token, registers it with the logger and the backend log, and probes a port', async () => {
    const h = new ManagedHarness();
    await h.supervisor.prepare();
    const token = h.output.secrets[0] as string;
    expect(token).toMatch(/^[A-Za-z0-9_-]{43}$/);
    expect(Buffer.from(token, 'base64url')).toHaveLength(TOKEN_BYTES);
    expect(h.output.secrets).toEqual([token]);
    // D2 acceptance, carried over from the D1 review: from now on the logger redacts the token.
    h.log.logger.info('test', `the token is ${token}`);
    expect(h.log.text()).not.toContain(token);
    expect(h.log.text()).toContain('the token is [redacted]');
    expect(h.supervisor.getOrigin()).toBe(ORIGIN_OF(41001));
    expect(h.probes).toEqual([{ host: '127.0.0.1', port: 0 }]);
  });

  it('reports no origin and no connection before the start, and nothing was emitted', async () => {
    const h = new ManagedHarness();
    await h.supervisor.prepare();
    expect(h.supervisor.getConnection()).toBeUndefined();
    expect(h.statuses).toEqual([]);
    expect(h.supervisor.getStatus()).toEqual({ state: 'starting' });
  });

  it('takes the token from the random source, 32 bytes, base64url without padding', async () => {
    const h = new ManagedHarness();
    await h.supervisor.prepare();
    // The harness's source counts 1, 2, 3, ...
    const expected = Buffer.from(Array.from({ length: TOKEN_BYTES }, (_, index) => index + 1)).toString('base64url');
    expect(h.output.secrets[0]).toBe(expected);
    expect(expected).not.toContain('=');
  });

  it('without a free port the status is failed / backend.port_unavailable and nothing is spawned', async () => {
    const h = new ManagedHarness({ ports: [] });
    await h.begin();
    expect(h.supervisor.getOrigin()).toBeUndefined();
    expect(h.states()).toEqual(['starting', 'failed:backend.port_unavailable']);
    expect(h.spawner.calls).toEqual([]);
    expect(h.probes).toHaveLength(3); // PORT_PROBE_ATTEMPTS
  });
});

describe('the start cycle in spawn-dev mode (sections 2.2, 2.6, 3)', () => {
  it('spawns the command of the variable, waits for health in two phases and reports starting then ready', async () => {
    const h = new ManagedHarness({ command: ['node', '/opt/fake.js', '--flag', 'a b'] });
    await h.begin();
    expect(h.states()).toEqual(['starting', 'ready']);
    expect(h.spawner.calls).toHaveLength(1);
    expect(h.spawner.last.command).toBe('node');
    expect(h.spawner.last.args).toEqual(['/opt/fake.js', '--flag', 'a b']);
    expect('cwd' in h.spawner.last.options).toBe(false);
    expect(h.dataDirs).toEqual(['/home/u/.config/ShipCheck/data']);

    expect(h.healthCalls.map((call) => call.token === undefined)).toEqual([true, false]);
    expect(h.healthCalls.every((call) => call.port === 41001 && call.childAlive)).toBe(true);
    const token = h.output.secrets[0] as string;
    expect(h.supervisor.getConnection()).toEqual({ baseUrl: 'http://127.0.0.1:41001/api/v1', token });
  });

  it('passes the port, token, origin, data folder and no allowed hosts in the environment, and inherits Electron\'s', async () => {
    const h = new ManagedHarness({ env: { PATH: '/usr/bin', DATABASE_URL: 'jdbc:x', SHIPCHECK_ALLOWED_HOSTS: 'backend' } });
    await h.begin();
    const env = h.env(0);
    expect(env[ENV.port]).toBe('41001');
    expect(env[ENV.token]).toBe(h.output.secrets[0]);
    expect(env[ENV.origins]).toBe(ORIGIN);
    expect(env[ENV.dataDir]).toBe('/home/u/.config/ShipCheck/data');
    expect(ENV.hosts in env).toBe(false);
    expect(env['DATABASE_URL']).toBe('jdbc:x');
  });

  it('puts the token nowhere but the environment: not argv, not a URL, not a log line (CP13, CP20)', async () => {
    const h = new ManagedHarness();
    await h.begin();
    const token = h.output.secrets[0] as string;
    expect(JSON.stringify(h.spawner.last.args)).not.toContain(token);
    expect(h.spawner.last.command).not.toContain(token);
    expect(h.log.text()).not.toContain(token);
    expect(h.dataDirs.join()).not.toContain(token);
    expect(h.supervisor.getOrigin()).not.toContain(token);
  });

  it('addresses only 127.0.0.1 and the probed port, never localhost (CP4)', async () => {
    const h = new ManagedHarness();
    await h.begin();
    expect(h.probes.every((probe) => probe.host === '127.0.0.1')).toBe(true);
    expect(h.supervisor.getOrigin()).toBe('http://127.0.0.1:41001');
    expect(h.healthCalls.every((call) => call.port === 41001)).toBe(true);
  });

  it('keeps polling every HEALTH_INTERVAL_MS while the database is still starting (503)', async () => {
    const h = new ManagedHarness();
    h.answer = (call, index) => (call.token === undefined ? MISSING : index < 5 ? DOWN : UP);
    await h.begin();
    expect(h.states()).toEqual(['starting']);
    await h.advance(HEALTH_INTERVAL_MS * 4);
    expect(h.states()).toEqual(['starting', 'ready']);
  });

  it('sends the token only while the spawned child is alive (section 3, phase 2)', async () => {
    const h = new ManagedHarness();
    h.answer = (call) => {
      if (call.token === undefined && h.spawner.calls.length === 1) {
        h.exit(0, 1); // the first child dies while the 401 is on its way
        return MISSING;
      }
      return call.token === undefined ? MISSING : UP;
    };
    await h.begin();
    // Nothing but credential-free probes ever went to the dead child's port...
    expect(h.healthCalls.filter((call) => call.port === 41001).map((call) => call.token)).toEqual([undefined]);
    // ...and the token went out only to a child that was alive, the one spawned next.
    const withToken = h.healthCalls.filter((call) => call.token !== undefined);
    expect(withToken.length).toBeGreaterThan(0);
    expect(withToken.every((call) => call.port === 41002 && call.childAlive)).toBe(true);
    expect(h.states()).toEqual(['starting', 'ready']);
  });
});

describe('the packaged layout (section 2.6, CP15)', () => {
  const resources = '/opt/ShipCheck/resources';

  it('runs the bundled JRE with -jar on the fast-jar, cwd <resources>/backend, profile desktop and an allowlisted environment', async () => {
    const h = new ManagedHarness({
      mode: 'packaged',
      env: { PATH: '/usr/bin', JAVA_TOOL_OPTIONS: '-javaagent:x', SHIPCHECK_ALLOWED_HOSTS: 'evil', HOME: '/home/u' },
    });
    await h.begin();
    expect(h.spawner.last.command).toBe(path.join(resources, 'backend', 'jre', 'bin', 'java'));
    expect(h.spawner.last.args).toEqual(['-jar', path.join(resources, 'backend', 'quarkus-app', 'quarkus-run.jar')]);
    expect(h.spawner.last.options.cwd).toBe(path.join(resources, 'backend'));
    const env = h.env(0);
    expect(env[ENV.profile]).toBe('desktop');
    expect(Object.keys(env).sort()).toEqual(
      ['HOME', 'PATH', ENV.port, ENV.token, ENV.origins, ENV.dataDir, ENV.profile].sort(),
    );
    expect(h.supervisor.mode).toBe('packaged');
  });

  it('Windows runs java.exe', async () => {
    const h = new ManagedHarness({ mode: 'packaged', platform: 'win32', env: { SystemRoot: 'C:\\Windows' } });
    await h.begin();
    expect(path.basename(h.spawner.last.command)).toBe('java.exe');
    expect(h.spawner.last.options.detached).toBe(false);
  });

  it.each(['java', 'quarkus-run.jar'])('a missing %s is failed / backend.not_found and nothing is spawned', async (missing) => {
    const h = new ManagedHarness({ mode: 'packaged' });
    const all = [
      path.join(resources, 'backend', 'jre', 'bin', 'java'),
      path.join(resources, 'backend', 'quarkus-app', 'quarkus-run.jar'),
    ];
    h.existing = new Set(all.filter((file) => !file.endsWith(missing)));
    await h.begin();
    expect(h.states()).toEqual(['starting', 'failed:backend.not_found']);
    expect(h.spawner.calls).toEqual([]);
  });
});

describe('failures of the start cycle (sections 2.8, 3)', () => {
  it.each([
    ['ENOENT', errnoError('ENOENT')],
    ['EACCES', errnoError('EACCES')],
  ])('a %s on the spawn is failed / backend.start_failed, with no retry', async (_code, error) => {
    const h = new ManagedHarness();
    h.spawner.plan.push({ error });
    await h.begin();
    expect(h.states()).toEqual(['starting', 'failed:backend.start_failed']);
    expect(h.spawner.calls).toHaveLength(1);
    expect(h.healthCalls).toEqual([]);
  });

  it('an exception thrown by spawn is start_failed too', async () => {
    const h = new ManagedHarness();
    h.spawner.plan.push({ throws: new TypeError('bad args') });
    await h.begin();
    expect(h.states()).toEqual(['starting', 'failed:backend.start_failed']);
  });

  it('a data folder that cannot be created is start_failed', async () => {
    const h = new ManagedHarness();
    h.dataDirError = new Error('EACCES');
    await h.begin();
    expect(h.states()).toEqual(['starting', 'failed:backend.start_failed']);
    expect(h.spawner.calls).toEqual([]);
  });

  it(`exit ${EXIT_CONFIG} before ready is failed / backend.config_invalid, no retry`, async () => {
    const h = new ManagedHarness();
    h.answer = () => DOWN;
    await h.begin();
    h.exit(0, EXIT_CONFIG);
    await h.settle();
    expect(h.states()).toEqual(['starting', 'failed:backend.config_invalid']);
    expect(h.spawner.calls).toHaveLength(1);
  });

  it(`exit ${EXIT_DATABASE} before ready is failed / backend.database_failed, no retry`, async () => {
    const h = new ManagedHarness();
    h.answer = () => DOWN;
    await h.begin();
    h.exit(0, EXIT_DATABASE);
    await h.settle();
    expect(h.states()).toEqual(['starting', 'failed:backend.database_failed']);
    expect(h.spawner.calls).toHaveLength(1);
  });

  it('an early exit is retried with a new port and the window is told to reload', async () => {
    const h = new ManagedHarness();
    h.answer = (call) => (h.spawner.calls.length < 2 ? DOWN : call.token === undefined ? MISSING : UP);
    await h.begin();
    h.exit(0, 1);
    await h.settle();
    expect(h.spawner.calls).toHaveLength(2);
    expect(h.env(0)[ENV.port]).toBe('41001');
    expect(h.env(1)[ENV.port]).toBe('41002');
    expect(h.env(1)[ENV.token]).toBe(h.env(0)[ENV.token]); // the same token for the whole run
    expect(h.originChanges).toHaveLength(1);
    expect(h.supervisor.getOrigin()).toBe(ORIGIN_OF(41002));
    expect(h.states()).toEqual(['starting', 'ready']);
    expect(h.supervisor.getConnection()?.baseUrl).toBe('http://127.0.0.1:41002/api/v1');
  });

  it(`gives up after ${MAX_START_ATTEMPTS} spawns with exited_early, exitCode and attempts`, async () => {
    const h = new ManagedHarness();
    h.answer = () => DOWN;
    await h.begin();
    h.exit(0, 3);
    await h.settle();
    h.exit(1, 4);
    await h.settle();
    h.exit(2, null, 'SIGSEGV');
    await h.settle();
    expect(h.spawner.calls).toHaveLength(MAX_START_ATTEMPTS);
    expect(h.supervisor.getStatus()).toEqual({
      state: 'failed',
      code: 'backend.exited_early',
      params: { exitCode: -1, attempts: MAX_START_ATTEMPTS },
    });
  });

  it('a retry with no port to spare is port_unavailable', async () => {
    const h = new ManagedHarness({ ports: [41001] });
    h.answer = () => DOWN;
    await h.begin();
    h.exit(0, 1);
    await h.settle();
    expect(h.states()).toEqual(['starting', 'failed:backend.port_unavailable']);
  });

  it('the budget is for the whole cycle: when the sweep of an early exit uses it up, the result is start_timeout, not another spawn', async () => {
    const h = new ManagedHarness({ platform: 'win32', env: { SystemRoot: 'C:\\Windows' } });
    h.answer = () => DOWN;
    h.taskkillDelayMs = 300;
    await h.begin();
    await h.advance(START_TIMEOUT_MS - 100);
    h.exit(0, 1); // an early exit, 100 ms before the budget ends
    await h.settle();
    await h.advance(300); // taskkill takes longer than what was left
    expect(h.spawner.calls).toHaveLength(1);
    expect(h.supervisor.getStatus()).toEqual({ state: 'failed', code: 'backend.start_timeout', params: { seconds: 60 } });
  });

  it('a backend that never becomes ready is stopped and reported as start_timeout with the seconds', async () => {
    const h = new ManagedHarness();
    h.answer = (call) => (call.token === undefined ? MISSING : DOWN);
    await h.begin();
    await h.advance(START_TIMEOUT_MS);
    const child = h.spawnedChild(0);
    expect(child.stdinEnded).toBe(true); // the ladder: lifeline closed, then SIGTERM
    expect(child.signals).toEqual(['SIGTERM']);
    h.exit(0, 0);
    await h.settle();
    expect(h.supervisor.getStatus()).toEqual({ state: 'failed', code: 'backend.start_timeout', params: { seconds: 60 } });
  });

  it('a start_timeout whose child ignores everything is killed through its process group', async () => {
    const h = new ManagedHarness();
    h.answer = () => DOWN;
    await h.begin();
    await h.advance(START_TIMEOUT_MS);
    await h.advance(STOP_GRACE_MS);
    expect(h.groupKills).toEqual([5000]);
    h.exit(0, null, 'SIGKILL');
    await h.settle();
    expect(h.supervisor.getStatus()).toMatchObject({ state: 'failed', code: 'backend.start_timeout' });
  });

  it('a 200 without credentials is contract_mismatch with the status: the child is stopped, nothing retried, no token sent', async () => {
    const h = new ManagedHarness();
    h.answer = () => UP;
    await h.begin();
    expect(h.healthCalls.map((call) => call.token)).toEqual([undefined]);
    expect(h.spawnedChild(0).stdinEnded).toBe(true);
    h.exit(0, 0);
    await h.settle();
    expect(h.supervisor.getStatus()).toEqual({ state: 'failed', code: 'backend.contract_mismatch', params: { status: 200 } });
    expect(h.spawner.calls).toHaveLength(1);
  });

  it('a 401 in phase 2 is contract_mismatch too', async () => {
    const h = new ManagedHarness();
    h.answer = (call) =>
      call.token === undefined ? MISSING : { kind: 'answer', status: 401, json: { code: 'auth.token_invalid' } };
    await h.begin();
    h.exit(0, 0);
    await h.settle();
    expect(h.supervisor.getStatus()).toMatchObject({ code: 'backend.contract_mismatch', params: { status: 401 } });
  });

  it('after an early exit the leftovers of its process group are swept (best effort)', async () => {
    const h = new ManagedHarness();
    h.answer = () => DOWN;
    await h.begin();
    h.exit(0, 1);
    await h.settle();
    expect(h.groupKills).toContain(5000);
  });

  it('Windows sweeps with taskkill /T /F', async () => {
    const h = new ManagedHarness({ platform: 'win32', env: { SystemRoot: 'C:\\Windows' } });
    h.answer = () => DOWN;
    await h.begin();
    h.exit(0, 1);
    await h.settle();
    expect(h.taskkills[0]).toEqual({
      file: 'C:\\Windows\\System32\\taskkill.exe',
      args: ['/PID', '5000', '/T', '/F'],
    });
    expect(h.groupKills).toEqual([]);
  });
});

describe('a crash after ready (section 7)', () => {
  async function ready(options: ConstructorParameters<typeof ManagedHarness>[0] = {}) {
    const h = new ManagedHarness(options);
    await h.begin();
    expect(h.states()).toEqual(['starting', 'ready']);
    return h;
  }

  it('restarts with the same port and token after the first backoff, reporting restarting with the attempt', async () => {
    const h = await ready();
    h.exit(0, 1);
    await h.settle();
    expect(h.states()).toEqual(['starting', 'ready', 'restarting:1']);
    expect(h.supervisor.getConnection()).toBeUndefined();
    expect(h.groupKills).toEqual([5000]); // the dead child's group is cleaned before any restart
    await h.advance((RESTART_BACKOFF_MS[0] as number) - 1);
    expect(h.spawner.calls).toHaveLength(1);
    await h.advance(1);
    expect(h.spawner.calls).toHaveLength(2);
    expect(h.states()).toEqual(['starting', 'ready', 'restarting:1', 'ready']);
    expect(h.env(1)[ENV.port]).toBe('41001');
    expect(h.env(1)[ENV.token]).toBe(h.env(0)[ENV.token]);
    expect(h.originChanges).toEqual([]);
    expect(h.supervisor.getConnection()?.baseUrl).toBe('http://127.0.0.1:41001/api/v1');
  });

  it('a clean exit (0) that nobody asked for is a crash too', async () => {
    const h = await ready();
    h.exit(0, 0);
    await h.settle();
    expect(h.states()).toContain('restarting:1');
  });

  it('a signal is a crash', async () => {
    const h = await ready();
    h.exit(0, null, 'SIGKILL');
    await h.settle();
    expect(h.states()).toContain('restarting:1');
  });

  it(`backs off ${RESTART_BACKOFF_MS.join(', ')} ms and gives up after ${MAX_RESTARTS} restarts with backend.crashed`, async () => {
    const h = await ready();
    for (let n = 0; n < MAX_RESTARTS; n += 1) {
      h.exit(n, n + 10);
      await h.settle();
      expect(h.supervisor.getStatus()).toEqual({ state: 'restarting', attempt: n + 1 });
      await h.advance((RESTART_BACKOFF_MS[n] as number) - 1);
      expect(h.spawner.calls).toHaveLength(n + 1);
      await h.advance(1);
      expect(h.spawner.calls).toHaveLength(n + 2);
      expect(h.supervisor.getStatus()).toEqual({ state: 'ready' });
    }
    h.exit(MAX_RESTARTS, 42);
    await h.settle();
    expect(h.supervisor.getStatus()).toEqual({
      state: 'failed',
      code: 'backend.crashed',
      params: { exitCode: 42, restarts: MAX_RESTARTS },
    });
    expect(h.spawner.calls).toHaveLength(MAX_RESTARTS + 1);
  });

  it('forgets restarts older than the window: the count starts again', async () => {
    const h = await ready();
    h.exit(0, 1);
    await h.settle();
    await h.advance(RESTART_BACKOFF_MS[0] as number);
    await h.advance(RESTART_WINDOW_MS);
    h.exit(1, 1);
    await h.settle();
    expect(h.supervisor.getStatus()).toEqual({ state: 'restarting', attempt: 1 });
  });

  it('keeps the old port if it can still be bound, takes a new one and tells the window when it cannot', async () => {
    const h = await ready();
    h.busy.add(41001);
    h.exit(0, 1);
    await h.settle();
    await h.advance(RESTART_BACKOFF_MS[0] as number);
    expect(h.env(1)[ENV.port]).toBe('41002');
    expect(h.originChanges).toHaveLength(1);
    expect(h.supervisor.getConnection()?.baseUrl).toBe('http://127.0.0.1:41002/api/v1');
  });

  it('a restart that cannot find any port is port_unavailable', async () => {
    const h = await ready({ ports: [41001] });
    h.busy.add(41001);
    h.exit(0, 1);
    await h.settle();
    await h.advance(RESTART_BACKOFF_MS[0] as number);
    expect(h.supervisor.getStatus()).toMatchObject({ state: 'failed', code: 'backend.port_unavailable' });
  });

  it('a restart that exits before it is ready is another crash and uses up a restart', async () => {
    const h = await ready();
    h.answer = (call) => (h.spawner.calls.length >= 2 ? DOWN : call.token === undefined ? MISSING : UP);
    h.exit(0, 1);
    await h.settle();
    await h.advance(RESTART_BACKOFF_MS[0] as number);
    expect(h.supervisor.getStatus()).toEqual({ state: 'restarting', attempt: 1 });
    expect(h.spawner.calls).toHaveLength(2);
    h.exit(1, 1);
    await h.settle();
    expect(h.supervisor.getStatus()).toEqual({ state: 'restarting', attempt: 2 });
    await h.advance(RESTART_BACKOFF_MS[1] as number);
    expect(h.spawner.calls).toHaveLength(3);
  });

  it('a restart that times out is another crash', async () => {
    const h = await ready();
    h.answer = (call) => (h.spawner.calls.length >= 2 ? (call.token === undefined ? MISSING : DOWN) : call.token === undefined ? MISSING : UP);
    h.exit(0, 1);
    await h.settle();
    await h.advance(RESTART_BACKOFF_MS[0] as number);
    await h.advance(START_TIMEOUT_MS);
    h.exit(1, 0);
    await h.settle();
    expect(h.supervisor.getStatus()).toEqual({ state: 'restarting', attempt: 2 });
  });

  it('a restart whose spawn fails is another crash', async () => {
    const h = await ready();
    h.spawner.plan.push({ error: errnoError('EAGAIN') });
    h.exit(0, 1);
    await h.settle();
    await h.advance(RESTART_BACKOFF_MS[0] as number);
    expect(h.supervisor.getStatus()).toEqual({ state: 'restarting', attempt: 2 });
  });

  it(`exit ${EXIT_CONFIG} and ${EXIT_DATABASE} after ready are not retried`, async () => {
    const config = await ready();
    config.exit(0, EXIT_CONFIG);
    await config.settle();
    expect(config.supervisor.getStatus()).toMatchObject({ state: 'failed', code: 'backend.config_invalid' });

    const database = await ready();
    database.exit(0, EXIT_DATABASE);
    await database.settle();
    expect(database.supervisor.getStatus()).toMatchObject({ state: 'failed', code: 'backend.database_failed' });
    await database.advance(60_000);
    expect(database.spawner.calls).toHaveLength(1);
  });

  it('a restart that meets a contract violation fails at once', async () => {
    const h = await ready();
    h.answer = () => UP;
    h.exit(0, 1);
    await h.settle();
    await h.advance(RESTART_BACKOFF_MS[0] as number);
    h.exit(1, 0);
    await h.settle();
    expect(h.supervisor.getStatus()).toMatchObject({ state: 'failed', code: 'backend.contract_mismatch' });
  });

  it('a restart whose packaged files have vanished is not_found', async () => {
    const h = await ready({ mode: 'packaged' });
    h.existing = new Set();
    h.exit(0, 1);
    await h.settle();
    await h.advance(RESTART_BACKOFF_MS[0] as number);
    expect(h.supervisor.getStatus()).toMatchObject({ state: 'failed', code: 'backend.not_found' });
  });
});

describe('the retry button: restart() (section 4.1, D2 acceptance)', () => {
  it('failed(X) -> restart -> failed(X) passes through starting, so the repeated failure still changes the status the page sees', async () => {
    const h = new ManagedHarness();
    h.spawner.plan.push({ error: errnoError('ENOENT') }, { error: errnoError('ENOENT') });
    await h.begin();
    await h.supervisor.restart();
    await h.settle();
    expect(h.states()).toEqual(['starting', 'failed:backend.start_failed', 'starting', 'failed:backend.start_failed']);
  });

  it('resets the counters and keeps the port, with the same token and no window reload, when the port can still be bound', async () => {
    const h = new ManagedHarness();
    h.answer = () => DOWN;
    await h.begin();
    h.exit(0, EXIT_DATABASE);
    await h.settle();
    h.answer = (call) => (call.token === undefined ? MISSING : UP);
    await h.supervisor.restart();
    await h.settle();
    expect(h.states()).toEqual(['starting', 'failed:backend.database_failed', 'starting', 'ready']);
    expect(h.env(1)[ENV.port]).toBe('41001');
    expect(h.originChanges).toHaveLength(0);
    expect(h.env(1)[ENV.token]).toBe(h.env(0)[ENV.token]);
  });

  it('probes a new port and reloads the window when the old port can no longer be bound', async () => {
    const h = new ManagedHarness();
    h.answer = () => DOWN;
    await h.begin();
    h.exit(0, EXIT_DATABASE);
    await h.settle();
    h.busy.add(41001); // a squatter took it meanwhile
    h.answer = (call) => (call.token === undefined ? MISSING : UP);
    await h.supervisor.restart();
    await h.settle();
    expect(h.states()).toEqual(['starting', 'failed:backend.database_failed', 'starting', 'ready']);
    expect(h.env(1)[ENV.port]).toBe('41002');
    expect(h.supervisor.getOrigin()).toBe('http://127.0.0.1:41002');
    expect(h.originChanges).toHaveLength(1);
  });

  it('after backend.port_unavailable the restart probes again (there is no port to keep)', async () => {
    const h = new ManagedHarness({ ports: [] });
    await h.begin();
    expect(h.supervisor.getStatus()).toMatchObject({ code: 'backend.port_unavailable' });
    h.ports.push(41009);
    await h.supervisor.restart();
    await h.settle();
    expect(h.supervisor.getStatus()).toEqual({ state: 'ready' });
    expect(h.env(0)[ENV.port]).toBe('41009');
  });

  it('after backend.crashed it starts a whole new cycle with fresh counters', async () => {
    const h = new ManagedHarness();
    await h.begin();
    for (let n = 0; n < MAX_RESTARTS; n += 1) {
      h.exit(n, 1);
      await h.settle();
      await h.advance(RESTART_BACKOFF_MS[n] as number);
    }
    h.exit(MAX_RESTARTS, 1);
    await h.settle();
    expect(h.supervisor.getStatus()).toMatchObject({ code: 'backend.crashed' });
    await h.supervisor.restart();
    await h.settle();
    expect(h.supervisor.getStatus()).toEqual({ state: 'ready' });
    h.exit(MAX_RESTARTS + 1, 1);
    await h.settle();
    expect(h.supervisor.getStatus()).toEqual({ state: 'restarting', attempt: 1 });
  });

  it('a manual restart whose port was taken, with no port to spare, is port_unavailable', async () => {
    const h = new ManagedHarness({ ports: [41001] });
    h.spawner.plan.push({ error: errnoError('ENOENT') });
    await h.begin();
    h.busy.add(41001);
    await h.supervisor.restart();
    await h.settle();
    expect(h.states()).toEqual(['starting', 'failed:backend.start_failed', 'starting', 'failed:backend.port_unavailable']);
  });

  it('is ignored unless the state is failed', async () => {
    const h = new ManagedHarness();
    await h.begin();
    await h.supervisor.restart();
    await h.settle();
    expect(h.states()).toEqual(['starting', 'ready']);
    expect(h.spawner.calls).toHaveLength(1);
  });
});

describe('stopping (section 6.1)', () => {
  it('after ready: stdin closed, SIGTERM, the exit is not a crash, nothing is restarted', async () => {
    const h = new ManagedHarness();
    await h.begin();
    const stopping = h.supervisor.stop('quit');
    await h.settle();
    const child = h.spawnedChild(0);
    expect(child.stdinEnded).toBe(true);
    expect(child.signals).toEqual(['SIGTERM']);
    expect(h.supervisor.getStatus()).toEqual({ state: 'stopping' });
    h.exit(0, 0);
    await stopping;
    await h.advance(60_000);
    expect(h.states()).toEqual(['starting', 'ready', 'stopping']);
    expect(h.spawner.calls).toHaveLength(1);
    expect(h.output.flushes).toBeGreaterThanOrEqual(1); // the unfinished line of the backend log is written out
    expect(h.groupKills).toEqual([]); // a graceful exit is not followed by a kill
    expect(h.supervisor.getConnection()).toBeUndefined();
  });

  it('a backend that ignores stdin and SIGTERM is killed through its process group after STOP_GRACE_MS (CP10)', async () => {
    const h = new ManagedHarness();
    await h.begin();
    const stopping = h.supervisor.stop('quit');
    await h.advance(STOP_GRACE_MS - 1);
    expect(h.groupKills).toEqual([]);
    await h.advance(1);
    expect(h.groupKills).toEqual([5000]);
    h.exit(0, null, 'SIGKILL');
    await stopping;
  });

  it('is idempotent: a second stop shares the first', async () => {
    const h = new ManagedHarness();
    await h.begin();
    const first = h.supervisor.stop('quit');
    const second = h.supervisor.stop('window-all-closed');
    expect(second).toBe(first);
    await h.settle();
    h.exit(0, 0);
    await first;
    expect(h.spawnedChild(0).signals).toEqual(['SIGTERM']);
  });

  it('while starting: ends the wait, then stops the child', async () => {
    const h = new ManagedHarness();
    h.answer = () => DOWN;
    await h.begin();
    const stopping = h.supervisor.stop('quit');
    await h.settle();
    expect(h.spawnedChild(0).signals).toEqual(['SIGTERM']);
    h.exit(0, 0);
    await stopping;
    expect(h.states()).toEqual(['starting', 'stopping']);
  });

  it('during the restart backoff: the pending restart is cancelled and nothing is spawned', async () => {
    const h = new ManagedHarness();
    await h.begin();
    h.exit(0, 1);
    await h.settle();
    expect(h.supervisor.getStatus()).toEqual({ state: 'restarting', attempt: 1 });
    await h.supervisor.stop('quit');
    await h.advance(60_000);
    expect(h.spawner.calls).toHaveLength(1);
    expect(h.supervisor.getStatus()).toEqual({ state: 'stopping' });
  });

  it('while the spawn is still in flight: the child that appears is stopped', async () => {
    const h = new ManagedHarness();
    h.spawner.plan.push({ manual: true });
    await h.supervisor.prepare();
    await h.supervisor.start();
    await h.settle();
    const stopping = h.supervisor.stop('quit');
    await h.settle();
    h.spawnedChild(0).emitSpawn();
    await h.settle();
    expect(h.spawnedChild(0).stdinEnded).toBe(true);
    h.exit(0, 0);
    await stopping;
    expect(h.healthCalls).toEqual([]);
  });

  it('before any start there is nothing to stop', async () => {
    const h = new ManagedHarness();
    await h.supervisor.prepare();
    await h.supervisor.stop('quit');
    expect(h.supervisor.getStatus()).toEqual({ state: 'stopping' });
    await h.supervisor.start(); // a start after a stop does nothing
    expect(h.spawner.calls).toEqual([]);
  });

  it('a failure while stopping is not reported over the stopping state', async () => {
    const h = new ManagedHarness();
    h.answer = () => DOWN;
    await h.begin();
    const stopping = h.supervisor.stop('quit');
    await h.advance(START_TIMEOUT_MS + 1000);
    h.exit(0, null, 'SIGKILL');
    await stopping;
    expect(h.supervisor.getStatus()).toEqual({ state: 'stopping' });
  });

  it('restart() after a stop is ignored', async () => {
    const h = new ManagedHarness();
    await h.supervisor.prepare();
    await h.supervisor.stop('quit');
    await h.supervisor.restart();
    expect(h.spawner.calls).toEqual([]);
  });
});

describe('robustness', () => {
  it('a bug inside a cycle ends in failed / start_failed and a log line, not in silence', async () => {
    const h = new ManagedHarness();
    h.answer = () => {
      throw new Error('boom');
    };
    await h.begin();
    expect(h.states()).toEqual(['starting', 'failed:backend.start_failed']);
    expect(h.log.has('the start cycle failed unexpectedly')).toBe(true);
  });

  it('the log says what happened without the token: the mode, the port, the pid and the executable', async () => {
    const h = new ManagedHarness();
    await h.begin();
    const text = h.log.text();
    expect(text).toContain('backend spawned');
    expect(text).toContain('pid=5000');
    expect(text).toContain('port=41001');
    expect(text).toContain('mode=spawn-dev');
    expect(text).toContain('exe=node');
    expect(text).not.toContain(h.output.secrets[0]);
  });

  it('forwards the child\'s output to the backend log', async () => {
    const h = new ManagedHarness();
    await h.begin();
    h.spawnedChild(0).stdout.write('hello\n');
    await h.settle();
    expect(h.output.chunks.join('')).toBe('hello\n');
  });

  it('getOrigin keeps the last origin after a failure (the egress allowlist still names it)', async () => {
    const h = new ManagedHarness();
    h.answer = () => DOWN;
    await h.begin();
    h.exit(0, EXIT_CONFIG);
    await h.settle();
    expect(h.supervisor.getOrigin()).toBe(ORIGIN_OF(41001));
    expect(h.supervisor.getConnection()).toBeUndefined();
  });
});
