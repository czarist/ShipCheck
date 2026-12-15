// The development proxy (proxy.conf.mjs): `ng serve` forwards /api to the backend and adds the session token
// from the environment on the server side. The token must reach the backend, replace whatever the browser
// sent, and never appear in anything the dev server serves. Node only: no browser page is needed.
import { expect, test } from '@playwright/test';
import { type ChildProcess, spawn } from 'node:child_process';
import { type IncomingHttpHeaders, type Server, createServer } from 'node:http';
import { type AddressInfo, createServer as createNetServer } from 'node:net';

const TOKEN = 'dev-proxy-test-token-4f9c1e7a2b';

interface Seen {
  readonly url: string;
  readonly headers: IncomingHttpHeaders;
}

function listen(server: Server): Promise<number> {
  return new Promise((resolve, reject) => {
    server.once('error', reject);
    server.listen(0, '127.0.0.1', () => resolve((server.address() as AddressInfo).port));
  });
}

function freePort(): Promise<number> {
  return new Promise((resolve, reject) => {
    const probe = createNetServer();
    probe.once('error', reject);
    probe.listen(0, '127.0.0.1', () => {
      const { port } = probe.address() as AddressInfo;
      probe.close(() => resolve(port));
    });
  });
}

async function waitUntilServing(origin: string, child: ChildProcess, log: () => string) {
  const deadline = Date.now() + 100_000;
  while (Date.now() < deadline) {
    if (child.exitCode !== null) {
      throw new Error(`ng serve exited with ${child.exitCode}\n${log()}`);
    }
    try {
      const response = await fetch(`${origin}/`);
      if (response.ok) return;
    } catch {
      // not listening yet
    }
    await new Promise((resolve) => setTimeout(resolve, 500));
  }
  throw new Error(`ng serve did not answer in time\n${log()}`);
}

function stop(child: ChildProcess): Promise<void> {
  return new Promise((resolve) => {
    if (child.exitCode !== null) return resolve();
    const killer = setTimeout(() => child.kill('SIGKILL'), 5_000);
    child.once('exit', () => {
      clearTimeout(killer);
      resolve();
    });
    child.kill('SIGTERM');
  });
}

test.describe('dev proxy (proxy.conf.mjs)', () => {
  let backend: Server;
  let seen: Seen[];
  let dev: ChildProcess;
  let output = '';
  let origin: string;

  test.beforeAll(async () => {
    test.setTimeout(150_000);
    seen = [];
    backend = createServer((request, response) => {
      seen.push({ url: request.url ?? '', headers: request.headers });
      response.writeHead(200, { 'content-type': 'application/json' });
      response.end(JSON.stringify({ status: 'up', checks: [] }));
    });
    const backendPort = await listen(backend);
    const port = await freePort();
    origin = `http://127.0.0.1:${port}`;
    dev = spawn(
      process.execPath,
      [
        'node_modules/@angular/cli/bin/ng.js',
        'serve',
        '--host',
        '127.0.0.1',
        '--port',
        String(port),
        '--proxy-config',
        'proxy.conf.mjs',
        '--no-live-reload',
        '--no-hmr',
      ],
      {
        env: {
          ...process.env,
          NG_CLI_ANALYTICS: 'false',
          SHIPCHECK_BACKEND_URL: `http://127.0.0.1:${backendPort}`,
          SHIPCHECK_SESSION_TOKEN: TOKEN,
        },
        stdio: ['ignore', 'pipe', 'pipe'],
      },
    );
    dev.stdout?.on('data', (chunk: Buffer) => (output += chunk.toString()));
    dev.stderr?.on('data', (chunk: Buffer) => (output += chunk.toString()));
    await waitUntilServing(origin, dev, () => output);
  });

  test.afterAll(async () => {
    if (dev) await stop(dev);
    if (backend) await new Promise<void>((resolve) => backend.close(() => resolve()));
  });

  test('F1 dev proxy: /api is forwarded to the backend with the bearer token from the environment', async () => {
    seen.length = 0;
    const response = await fetch(`${origin}/api/v1/health`);
    expect(response.status).toBe(200);
    expect(await response.json()).toEqual({ status: 'up', checks: [] });
    expect(seen).toHaveLength(1);
    expect(seen[0]?.url).toBe('/api/v1/health');
    expect(seen[0]?.headers['authorization']).toBe(`Bearer ${TOKEN}`);
  });

  test('F1 dev proxy: an Authorization header sent by the browser is replaced, not forwarded', async () => {
    seen.length = 0;
    await fetch(`${origin}/api/v1/settings`, {
      headers: { Authorization: 'Bearer sent-by-the-browser' },
    });
    expect(seen).toHaveLength(1);
    expect(seen[0]?.headers['authorization']).toBe(`Bearer ${TOKEN}`);
  });

  test('F1 dev proxy: the token is in nothing the dev server serves', async () => {
    const page = await (await fetch(`${origin}/`)).text();
    const assets = [...page.matchAll(/(?:src|href)="([^"]+\.(?:js|css|mjs))"/g)].map(
      (match) => match[1] as string,
    );
    expect(assets.length).toBeGreaterThan(0);
    const bodies = [page];
    for (const asset of assets) {
      bodies.push(await (await fetch(new URL(asset, `${origin}/`))).text());
    }
    for (const body of bodies) {
      expect(body).not.toContain(TOKEN);
    }
    expect(output).not.toContain(TOKEN);
  });
});
