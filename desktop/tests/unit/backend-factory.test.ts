import * as fs from 'node:fs';
import * as http from 'node:http';
import type * as net from 'node:net';
import * as os from 'node:os';
import * as path from 'node:path';
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest';
import { ExternalSupervisor } from '../../src/main/backend/external';
import { createSupervisor } from '../../src/main/backend/factory';
import { ManagedSupervisor } from '../../src/main/backend/managed';
import { ENV } from '../../src/main/backend/env';
import { NotConfiguredSupervisor, type SupervisorContext } from '../../src/main/supervisor';
import { FakeSpawner } from '../support/fake-child';
import { MISSING, UP } from '../support/managed-harness';
import { memoryLogger } from '../support/memory-logger';

const dirs: string[] = [];
afterEach(() => {
  for (const dir of dirs.splice(0)) fs.rmSync(dir, { recursive: true, force: true });
});

function context(overrides: Partial<SupervisorContext> = {}) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'shipcheck-factory-'));
  dirs.push(dir);
  const log = memoryLogger();
  const value: SupervisorContext = {
    logger: log.logger,
    env: {},
    isPackaged: false,
    platform: 'linux',
    resourcesPath: path.join(dir, 'resources'),
    userDataDir: path.join(dir, 'user'),
    logsDir: path.join(dir, 'user', 'logs'),
    ...overrides,
  };
  return { value, dir, log };
}

describe('createSupervisor: the mode picks the supervisor (section 2.1)', () => {
  it('no mode is the stub that reports backend.not_found', () => {
    const supervisor = createSupervisor(context().value);
    expect(supervisor).toBeInstanceOf(NotConfiguredSupervisor);
    expect(supervisor.mode).toBe('none');
  });

  it('an invalid configuration is the stub with backend.config_invalid, and the log names the variables, not the values', async () => {
    const { value, log } = context({
      env: { SHIPCHECK_DESKTOP_BACKEND_URL: 'http://backend', SHIPCHECK_SESSION_TOKEN: 'a-secret-dev-token' },
    });
    const supervisor = createSupervisor(value);
    expect(supervisor.mode).toBe('invalid');
    await supervisor.start();
    expect(supervisor.getStatus()).toEqual({ state: 'failed', code: 'backend.config_invalid', params: {} });
    expect(log.text()).toContain('SHIPCHECK_DESKTOP_BACKEND_URL');
    expect(log.text()).not.toContain('a-secret-dev-token');
  });

  it('a URL and a token are the external supervisor', () => {
    const supervisor = createSupervisor(
      context({ env: { SHIPCHECK_DESKTOP_BACKEND_URL: 'http://backend:8080', SHIPCHECK_SESSION_TOKEN: 'tok' } }).value,
    );
    expect(supervisor).toBeInstanceOf(ExternalSupervisor);
    expect(supervisor.getOrigin()).toBe('http://backend:8080');
  });

  it('a command is spawn-dev and a packaged app is packaged: both are managed', () => {
    const dev = createSupervisor(context({ env: { SHIPCHECK_DESKTOP_BACKEND_COMMAND: '["node","x.js"]' } }).value);
    expect(dev).toBeInstanceOf(ManagedSupervisor);
    expect(dev.mode).toBe('spawn-dev');
    const packaged = createSupervisor(context({ isPackaged: true }).value);
    expect(packaged).toBeInstanceOf(ManagedSupervisor);
    expect(packaged.mode).toBe('packaged');
  });
});

describe('createSupervisor wires the managed supervisor to the folders of the app', () => {
  it('creates backend.log next to desktop.log at once, so it rotates at application start', () => {
    const { value } = context({ env: { SHIPCHECK_DESKTOP_BACKEND_COMMAND: '["node"]' } });
    createSupervisor(value);
    expect(fs.existsSync(value.logsDir)).toBe(true);
  });

  it('sets SHIPCHECK_DATA_DIR to <userData>/data and creates it for the child (owner-only)', async () => {
    const { value } = context({ env: { SHIPCHECK_DESKTOP_BACKEND_COMMAND: '["node","x.js"]', DATABASE_URL: 'jdbc:x' } });
    const spawner = new FakeSpawner();
    const supervisor = createSupervisor(value, {
      // Never a real group kill of a made-up pid.
      deps: { spawn: spawner.spawn, request: async () => ({ kind: 'unreachable', reason: 'x' }), killProcessGroup: () => undefined },
      timings: { startTimeoutMs: 5000, graceMs: 20, killWaitMs: 20 },
    });
    await supervisor.prepare();
    await supervisor.start();
    await vi.waitFor(() => expect(spawner.calls).toHaveLength(1));
    const env = spawner.last.options.env as Record<string, string>;
    const data = path.join(value.userDataDir, 'data');
    expect(env[ENV.dataDir]).toBe(data);
    expect(env['DATABASE_URL']).toBe('jdbc:x');
    expect(fs.statSync(data).isDirectory()).toBe(true);
    if (process.platform !== 'win32') expect(fs.statSync(data).mode & 0o077).toBe(0);
    const stopping = supervisor.stop('test');
    spawner.last.child.emitExit(0);
    await stopping;
  });

  it('the packaged supervisor looks for the layout under <resources>/backend', async () => {
    const { value, dir } = context({ isPackaged: true });
    const spawner = new FakeSpawner();
    const supervisor = createSupervisor(value, { deps: { spawn: spawner.spawn } });
    await supervisor.prepare();
    await supervisor.start();
    await new Promise((resolve) => setTimeout(resolve, 20));
    expect(spawner.calls).toEqual([]);
    expect(supervisor.getStatus()).toMatchObject({ state: 'failed', code: 'backend.not_found' });
    expect(value.resourcesPath).toBe(path.join(dir, 'resources'));
    await supervisor.stop('test');
  });
});

describe('createSupervisor: the session token (sections 2.3, 4.2)', () => {
  /** A managed supervisor from the factory with a spawn that never exits and a health that is UP. */
  async function readyManaged() {
    const { value } = context({ env: { SHIPCHECK_DESKTOP_BACKEND_COMMAND: '["node","x.js"]' } });
    const spawner = new FakeSpawner();
    const supervisor = createSupervisor(value, {
      deps: {
        spawn: spawner.spawn,
        request: async (_target, token) => (token === undefined ? MISSING : UP),
        killProcessGroup: () => undefined,
      },
      timings: { graceMs: 20, killWaitMs: 20 },
    });
    await supervisor.prepare();
    await supervisor.start();
    await vi.waitFor(() => expect(supervisor.getStatus()).toEqual({ state: 'ready' }));
    return { supervisor, spawner };
  }

  async function stopIt(run: { supervisor: { stop(reason: string): Promise<void> }; spawner: FakeSpawner }): Promise<void> {
    const stopping = run.supervisor.stop('test');
    run.spawner.last.child.emitExit(0);
    await stopping;
  }

  it('two supervisors from the factory get distinct 43-character base64url tokens of 32 random bytes', async () => {
    const first = await readyManaged();
    const second = await readyManaged();
    const a = first.supervisor.getConnection()?.token as string;
    const b = second.supervisor.getConnection()?.token as string;
    for (const token of [a, b]) {
      expect(token).toMatch(/^[A-Za-z0-9_-]{43}$/);
      expect(Buffer.from(token, 'base64url')).toHaveLength(32);
    }
    expect(a).not.toBe(b);
    // The token the backend got is the one the page gets, and only the environment carries it.
    expect((first.spawner.last.options.env as Record<string, string>)[ENV.token]).toBe(a);
    expect((second.spawner.last.options.env as Record<string, string>)[ENV.token]).toBe(b);
    await stopIt(first);
    await stopIt(second);
  });

  it('the factory supervisor writes the token nowhere itself: a logger that redacts nothing stays clean', async () => {
    const log = memoryLogger('debug', { ignoreSecrets: true });
    const { value } = context({ logger: log.logger, env: { SHIPCHECK_DESKTOP_BACKEND_COMMAND: '["node","x.js"]' } });
    const spawner = new FakeSpawner();
    const supervisor = createSupervisor(value, {
      deps: {
        spawn: spawner.spawn,
        request: async (_target, token) => (token === undefined ? MISSING : UP),
        killProcessGroup: () => undefined,
      },
      timings: { graceMs: 20, killWaitMs: 20 },
    });
    await supervisor.prepare();
    await supervisor.start();
    await vi.waitFor(() => expect(supervisor.getStatus()).toEqual({ state: 'ready' }));
    const token = supervisor.getConnection()?.token as string;
    await stopIt({ supervisor, spawner });
    expect(log.text().length).toBeGreaterThan(0);
    expect(log.text()).not.toContain(token);
    // backend.log holds only what the child prints (nothing here); the supervisor adds nothing to it.
    const backendLog = path.join(value.logsDir, 'backend.log');
    expect(fs.existsSync(backendLog) ? fs.readFileSync(backendLog, 'utf8') : '').not.toContain(token);
  });

  describe('external mode, against a real server on the loopback', () => {
    const DEV_TOKEN = 'dev-token-from-the-env-file_0123456789';
    let server: http.Server;
    let port: number;
    let behavior: 'backend' | 'foreign' = 'backend';

    beforeAll(async () => {
      server = http.createServer((request, response) => {
        const authorization = request.headers.authorization;
        if (behavior === 'foreign') {
          response.writeHead(404).end('{}');
        } else if (authorization === undefined) {
          response.writeHead(401, { 'Content-Type': 'application/json' }).end('{"code":"auth.token_missing","params":{}}');
        } else if (authorization === `Bearer ${DEV_TOKEN}`) {
          response.writeHead(200, { 'Content-Type': 'application/json' }).end('{"status":"UP"}');
        } else {
          response.writeHead(401).end('{"code":"auth.token_invalid","params":{}}');
        }
      });
      await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
      port = (server.address() as net.AddressInfo).port;
    });
    afterAll(async () => {
      await new Promise<void>((resolve) => server.close(() => resolve()));
    });

    it('the external supervisor writes the shared development token nowhere itself, on success and on failure', async () => {
      for (const kind of ['backend', 'foreign'] as const) {
        behavior = kind;
        const log = memoryLogger('debug', { ignoreSecrets: true });
        const { value } = context({
          logger: log.logger,
          env: { SHIPCHECK_DESKTOP_BACKEND_URL: `http://127.0.0.1:${port}`, SHIPCHECK_SESSION_TOKEN: DEV_TOKEN },
        });
        const supervisor = createSupervisor(value);
        const statuses: string[] = [];
        supervisor.onStatus((status) => statuses.push(status.state));
        await supervisor.prepare();
        await supervisor.start();
        await vi.waitFor(() => expect(['ready', 'failed']).toContain(supervisor.getStatus().state), { timeout: 5000 });
        expect(supervisor.getStatus().state).toBe(kind === 'backend' ? 'ready' : 'failed');
        if (kind === 'foreign') {
          expect(supervisor.getStatus()).toMatchObject({ code: 'backend.contract_mismatch', params: { status: 404 } });
        }
        await supervisor.stop('test');
        // A failure is logged (a warning); a successful external run says nothing, and that is fine.
        if (kind === 'foreign') expect(log.text().length, kind).toBeGreaterThan(0);
        expect(log.text(), kind).not.toContain(DEV_TOKEN);
        expect(JSON.stringify(statuses), kind).not.toContain(DEV_TOKEN);
      }
    });
  });
});
