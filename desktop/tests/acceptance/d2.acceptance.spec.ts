// D2 acceptance (AGENTS.md task D2): "Start/stop the backend from Electron, wait for health
// (two-phase), clean shutdown; the lifecycle checks CP4, CP10 and CP17-21 of docs/desktop.md against
// a fake backend in the desktop container". One scenario on the production entry (dist/main.js, no
// test harness) under Xvfb, in the words of the task. The details are in tests/functional
// (backend-lifecycle.spec.ts, backend-electron.spec.ts) and tests/unit/backend-*.test.ts.
import { expect, test } from '@playwright/test';
import * as fs from 'node:fs';
import * as path from 'node:path';
import { contractCsp, normalizeNonce } from '../support/contract';
import { exitWithin, launchProduction } from '../support/launch';
import { FakeWorkspace, filesContaining, listProcesses, waitFor } from '../support/process-fixtures';

test('D2: Electron starts the backend with a token and a free port, waits until it is healthy, restarts it after a crash, and stops it with the app', async () => {
  // Given the production entry in the spawn-dev mode, with a fake backend that has a PostgreSQL child
  const fake = FakeWorkspace.create({ postgres: true });
  const running = await launchProduction({ env: { ...fake.devEnv(), SHIPCHECK_DESKTOP_LOG_LEVEL: 'debug' } });
  try {
    // When it starts
    const page = await running.window();
    await page.waitForFunction(() => window.__fixture?.statuses.at(-1)?.state === 'ready', undefined, { timeout: 30_000 });

    await test.step('Then the backend runs on 127.0.0.1 with the port and token Electron generated, and answered 401 before it saw the token (CP4, CP5)', async () => {
      const info = fake.info(1);
      const port = info?.address?.port as number;
      expect(info?.address?.address).toBe('127.0.0.1');
      expect(port).toBeGreaterThanOrEqual(1024);
      expect(info?.env['SHIPCHECK_PORT']).toBe(String(port));
      expect(info?.tokenLength).toBe(43);
      expect(info?.env['SHIPCHECK_ALLOWED_ORIGINS']).toBe('app://shipcheck');
      const requests = fake.requests();
      expect(requests[0]?.auth).toBe('none');
      expect(requests.every((q) => q.host === `127.0.0.1:${port}` && q.url === '/api/v1/health')).toBe(true);
      expect(requests.some((q) => q.auth === 'valid')).toBe(true);
      expect(requests.some((q) => q.auth === 'invalid')).toBe(false);
    });

    await test.step('And the page gets the connection through the preload API and reaches the backend under the strict CSP', async () => {
      const result = await page.evaluate(async () => {
        const connection = await window.shipcheckDesktop?.getBackendConnection();
        const answer = await fetch(`${connection?.baseUrl}/health`, {
          headers: { Authorization: `Bearer ${connection?.token}` },
        });
        return {
          status: answer.status,
          csp: (await fetch('/index.html')).headers.get('content-security-policy'),
          violations: window.__violations,
          baseUrl: connection?.baseUrl,
        };
      });
      expect(result.status).toBe(200);
      expect(result.violations).toEqual([]);
      expect(normalizeNonce(result.csp as string).csp).toBe(contractCsp(new URL(result.baseUrl as string).origin));
    });

    await test.step('And the token is on no command line, no log and no file of the user data (CP13, CP20, CP21)', async () => {
      const token = fake.tokenOf(1);
      for (const row of listProcesses()) expect(row.args).not.toContain(token);
      const logs = path.join(running.ws.userData, 'logs');
      await waitFor(
        () => fs.existsSync(path.join(logs, 'backend.log')) && fs.readFileSync(path.join(logs, 'backend.log'), 'utf8').includes('listening on'),
        'backend.log',
      );
      expect(fs.existsSync(path.join(logs, 'desktop.log'))).toBe(true);
      expect(filesContaining(running.ws.userData, [token])).toEqual([]);
    });

    await test.step('When the backend crashes, Then it is restarted on the same port with the same token, and its PostgreSQL is not left behind', async () => {
      const first = fake.info(1);
      const stand = fake.postgresPid(1);
      process.kill(first?.pid as number, 'SIGKILL');
      await page.waitForFunction(() => window.__fixture?.statuses.some((status) => status.state === 'restarting'), undefined, { timeout: 20_000 });
      await page.waitForFunction(() => window.__fixture?.statuses.at(-1)?.state === 'ready', undefined, { timeout: 30_000 });
      const second = await waitFor(() => fake.info(2), 'the second backend');
      expect(second.address?.port).toBe(first?.address?.port);
      expect(second.token).toBe(first?.token);
      expect(fake.processes().map((row) => row.pid)).not.toContain(stand);
      expect(fake.processes().map((row) => row.pid)).toContain(second.pid);
    });

    await test.step('When the window is closed, Then Electron exits 0 and neither the backend nor PostgreSQL remains (CP10, CP19)', async () => {
      await page.close();
      expect(await exitWithin(running.exited, 30_000)).toBe(0);
      await waitFor(() => fake.processes().length === 0, 'no backend or PostgreSQL process');
      expect(fake.events().some((line) => line.startsWith('shutdown'))).toBe(true);
      expect(filesContaining(running.ws.userData, [fake.tokenOf(1)])).toEqual([]);
    });
  } finally {
    await running.close();
    fake.dispose();
  }
});
