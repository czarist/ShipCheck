// Hardening of the managed supervisor found in the D2 review: the token is never written by the
// supervisor itself (CP13), a restart after a foreign server was seen takes a new port (4.1, 7),
// and the sweep after an exit is skipped for a child the stop ladder has already handled (6.3).
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ENV } from '../../src/main/backend/env';
import {
  EXIT_CONFIG,
  EXIT_DATABASE,
  MAX_RESTARTS,
  RESTART_BACKOFF_MS,
  START_TIMEOUT_MS,
  STOP_GRACE_MS,
} from '../../src/main/constants';
import { DOWN, ManagedHarness, MISSING, UP } from '../support/managed-harness';

beforeEach(() => {
  vi.useFakeTimers();
});
afterEach(() => {
  vi.useRealTimers();
});

const ORIGIN_OF = (port: number) => `http://127.0.0.1:${port}`;

describe('CP13: the supervisor never writes the token itself (a logger that redacts nothing)', () => {
  /** Everything the supervisor wrote or passed on, outside the child's environment. */
  function leaks(h: ManagedHarness, token: string): string[] {
    const outside = JSON.stringify(
      h.spawner.calls.map((call) => ({ command: call.command, args: call.args, cwd: call.options.cwd })),
    );
    const places: Array<[string, string]> = [
      ['log', h.log.text()],
      ['statuses', JSON.stringify(h.statuses)],
      ['backend log', h.output.chunks.join('')],
      ['command, arguments, cwd', outside],
      ['origin', h.supervisor.getOrigin() ?? ''],
    ];
    return places.filter(([, text]) => text.includes(token)).map(([name]) => name);
  }

  const scenarios: Array<[string, (h: ManagedHarness) => Promise<void>]> = [
    [
      'a start, a crash, a restart and a stop',
      async (h) => {
        await h.begin();
        h.exit(0, 1);
        await h.settle();
        await h.advance(RESTART_BACKOFF_MS[0] as number);
        const stopping = h.supervisor.stop('quit');
        await h.settle();
        h.exit(1, 0);
        await stopping;
      },
    ],
    [
      'the restart budget spent',
      async (h) => {
        await h.begin();
        for (let n = 0; n <= MAX_RESTARTS; n += 1) {
          h.exit(n, 1);
          await h.settle();
          await h.advance(RESTART_BACKOFF_MS[Math.min(n, RESTART_BACKOFF_MS.length - 1)] as number);
        }
      },
    ],
    [
      'a contract violation, then a manual restart',
      async (h) => {
        h.answer = () => UP;
        await h.begin();
        h.exit(0, 0);
        await h.settle();
        h.answer = (call) => (call.token === undefined ? MISSING : UP);
        await h.supervisor.restart();
        await h.settle();
      },
    ],
    [
      'a start timeout with a child that ignores every signal',
      async (h) => {
        h.answer = (call) => (call.token === undefined ? MISSING : DOWN);
        await h.begin();
        await h.advance(START_TIMEOUT_MS);
        await h.advance(STOP_GRACE_MS);
      },
    ],
    [
      'an exit 78',
      async (h) => {
        h.answer = () => DOWN;
        await h.begin();
        h.exit(0, EXIT_CONFIG);
        await h.settle();
      },
    ],
  ];

  for (const [name, scenario] of scenarios) {
    it(`${name}: the token is nowhere the supervisor writes`, async () => {
      const h = new ManagedHarness({ ignoreSecrets: true });
      await scenario(h);
      const token = h.env(0)[ENV.token] as string;
      expect(token).toMatch(/^[A-Za-z0-9_-]{43}$/);
      expect(h.log.text().length).toBeGreaterThan(0); // the supervisor did log, and not that
      expect(leaks(h, token)).toEqual([]);
      // It does reach the child, on every spawn, through the environment and nowhere else.
      for (const call of h.spawner.calls) expect((call.options.env as Record<string, string>)[ENV.token]).toBe(token);
    });
  }

  it('the harness would notice: a line that names the token stays readable when nothing is redacted', async () => {
    const h = new ManagedHarness({ ignoreSecrets: true });
    await h.begin();
    const token = h.env(0)[ENV.token] as string;
    h.log.logger.info('test', `the token is ${token}`);
    expect(h.log.text()).toContain(token);
  });
});

describe('restartBackend after backend.contract_mismatch takes a new port (docs/desktop.md 4.1, 7)', () => {
  async function mismatched(platform: NodeJS.Platform = 'linux') {
    const h = new ManagedHarness({ platform });
    h.answer = () => UP; // a 200 without credentials: a foreign server on the port
    await h.begin();
    h.exit(0, 0);
    await h.settle();
    expect(h.supervisor.getStatus()).toMatchObject({ code: 'backend.contract_mismatch' });
    h.answer = (call) => (call.token === undefined ? MISSING : UP);
    return h;
  }

  it('does not go back to the port where the foreign server answered, though it can be bound again', async () => {
    const h = await mismatched();
    expect(h.supervisor.getOrigin()).toBe(ORIGIN_OF(41001));
    await h.supervisor.restart();
    await h.settle();
    expect(h.states()).toEqual(['starting', 'failed:backend.contract_mismatch', 'starting', 'ready']);
    expect(h.env(1)[ENV.port]).toBe('41002');
    expect(h.supervisor.getOrigin()).toBe(ORIGIN_OF(41002));
    expect(h.originChanges).toHaveLength(1); // the window reloads onto the new origin
    expect(h.probes.filter((probe) => probe.port === 41001)).toEqual([]); // 41001 was not even probed again
  });

  it('after any other failure the restart still keeps the port (the rule of section 7)', async () => {
    const h = new ManagedHarness();
    h.answer = (call) => (call.token === undefined ? MISSING : DOWN);
    await h.begin();
    h.exit(0, EXIT_DATABASE);
    await h.settle();
    h.answer = (call) => (call.token === undefined ? MISSING : UP);
    await h.supervisor.restart();
    await h.settle();
    expect(h.env(1)[ENV.port]).toBe('41001');
    expect(h.originChanges).toHaveLength(0);
  });

  it('with no port to spare it is port_unavailable, not the old port', async () => {
    const h = new ManagedHarness({ ports: [41001] });
    h.answer = () => UP;
    await h.begin();
    h.exit(0, 0);
    await h.settle();
    await h.supervisor.restart();
    await h.settle();
    expect(h.supervisor.getStatus()).toMatchObject({ state: 'failed', code: 'backend.port_unavailable' });
    expect(h.spawner.calls).toHaveLength(1);
  });
});

describe('the sweep after a child the stop ladder has already handled (docs/desktop.md 6.3)', () => {
  /** Ready at the first spawn; every later spawn answers phase 1 and then stays DOWN (503). */
  function hangsAfterTheFirstSpawn(h: ManagedHarness): void {
    h.answer = (call) => {
      if (call.token === undefined) return MISSING;
      return h.spawner.calls.length >= 2 ? DOWN : UP;
    };
  }

  it('Linux: a restart that times out is stopped by the ladder and not swept a second time', async () => {
    const h = new ManagedHarness();
    hangsAfterTheFirstSpawn(h);
    await h.begin();
    h.exit(0, 1);
    await h.settle();
    expect(h.groupKills).toEqual([5000]); // the unasked-for exit of the first child is swept once
    await h.advance(RESTART_BACKOFF_MS[0] as number);
    await h.advance(START_TIMEOUT_MS);
    h.exit(1, 0); // the ladder's SIGTERM or stdin EOF is obeyed
    await h.settle();
    expect(h.supervisor.getStatus()).toEqual({ state: 'restarting', attempt: 2 });
    expect(h.groupKills).toEqual([5000]); // no second group kill for the child the ladder handled
  });

  it('Windows: the same, with taskkill', async () => {
    const h = new ManagedHarness({ platform: 'win32', env: { SystemRoot: 'C:\\Windows' } });
    hangsAfterTheFirstSpawn(h);
    await h.begin();
    h.exit(0, 1);
    await h.settle();
    expect(h.taskkills.map((run) => run.args[1])).toEqual(['5000']);
    await h.advance(RESTART_BACKOFF_MS[0] as number);
    await h.advance(START_TIMEOUT_MS);
    h.exit(1, 0);
    await h.settle();
    expect(h.supervisor.getStatus()).toEqual({ state: 'restarting', attempt: 2 });
    expect(h.taskkills.map((run) => run.args[1])).toEqual(['5000']);
  });

  it('a child that was not stopped by the ladder is still swept after an exit nobody asked for', async () => {
    const h = new ManagedHarness();
    h.answer = () => DOWN;
    await h.begin();
    h.exit(0, 1);
    await h.settle();
    expect(h.groupKills).toEqual([5000]);
  });

  it('a hung taskkill does not hang the crash restart: the sweep gives up after the kill wait', async () => {
    const h = new ManagedHarness({ platform: 'win32', env: { SystemRoot: 'C:\\Windows' }, timings: { killWaitMs: 400 } });
    h.taskkillDelayMs = 3_600_000; // "never"
    await h.begin();
    h.exit(0, 1);
    await h.settle();
    expect(h.states()).toEqual(['starting', 'ready']); // still inside the sweep
    await h.advance(399);
    expect(h.supervisor.getStatus()).toEqual({ state: 'ready' });
    await h.advance(1);
    expect(h.supervisor.getStatus()).toEqual({ state: 'restarting', attempt: 1 });
    expect(h.log.has('taskkill did not finish')).toBe(true);
  });
});
