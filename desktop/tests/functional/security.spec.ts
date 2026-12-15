// CP16 (docs/desktop.md 10.1) and SECURITY.md "Desktop shell": the window flags, the session, the
// preload surface, and the blocking of navigation, new windows, permissions and requests to
// anything but the app and its backend. Each test reads the effect from the running app.
import { expect, test, type Page } from '@playwright/test';
import { API_MEMBERS, INVOKE_CHANNELS } from '../../src/shared/ipc';
import { FakeBackend } from '../support/fake-backend';
import { launch, openProbe, type Running } from '../support/launch';

let backend: FakeBackend;
let running: Running;
let page: Page;

test.beforeAll(async () => {
  backend = await FakeBackend.start();
  running = await launch({
    status: { state: 'ready' },
    connection: { baseUrl: backend.baseUrl, token: backend.token },
    origin: backend.origin,
  });
  page = await running.window();
});

test.afterAll(async () => {
  await running?.close();
  await backend?.stop();
});

const occurrences = (text: string) => running.log().split(text).length - 1;

/** Waits until the log holds `text` at least `expected` times; a timeout reports the end of the log. */
async function waitForOccurrences(text: string, expected: number): Promise<void> {
  try {
    await expect.poll(() => occurrences(text), { timeout: 8_000 }).toBeGreaterThanOrEqual(expected);
  } catch (error) {
    const tail = running.log().split('\n').slice(-25).join('\n');
    throw new Error(`expected "${text}" at least ${expected} times in the log:\n${tail}\n${(error as Error).message}`);
  }
}

test.describe('the window and the session (section 5.4)', () => {
  test('web preferences read back from Electron are the hardened ones', async () => {
    const read = await running.app.evaluate(({ webContents }) => {
      const all = webContents.getAllWebContents();
      const first = all[0] as unknown as {
        getLastWebPreferences(): Record<string, unknown>;
        session: { isSpellCheckerEnabled(): boolean };
      };
      return {
        count: all.length,
        preferences: first.getLastWebPreferences(),
        spellChecker: first.session.isSpellCheckerEnabled(),
      };
    });
    expect(read.count).toBe(1);
    // getLastWebPreferences() reports these; it leaves out partition (proved by the session test
    // below), preload (proved by window.shipcheckDesktop existing), spellcheck, navigateOnDragDrop
    // and devTools (proved by the checks after this one and by the unit test of buildWebPreferences).
    expect(read.preferences).toMatchObject({
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true,
      webSecurity: true,
      allowRunningInsecureContent: false,
      nodeIntegrationInWorker: false,
      nodeIntegrationInSubFrames: false,
      webviewTag: false,
    });
    expect(read.spellChecker).toBe(false);
  });

  test('a packaged window refuses developer tools', async () => {
    const result = await running.app.evaluate(({ webContents }) => {
      const first = webContents.getAllWebContents()[0]!;
      first.openDevTools({ mode: 'detach' });
      return { opened: first.isDevToolsOpened(), contents: webContents.getAllWebContents().length };
    });
    expect(result).toEqual({ opened: false, contents: 1 });
    expect(await page.evaluate(() => typeof window.shipcheckDesktop)).toBe('object');
  });

  test('there is one window, on the persist:shipcheck session, which serves app:// and the default session does not', async () => {
    const facts = await running.app.evaluate(async ({ BrowserWindow, session, webContents }) => {
      const partition = session.fromPartition('persist:shipcheck');
      const contents = webContents.getAllWebContents()[0]!;
      return {
        windows: BrowserWindow.getAllWindows().length,
        windowUsesPartition: contents.session === partition,
        windowUsesDefault: contents.session === session.defaultSession,
        partitionHandlesApp: partition.protocol.isProtocolHandled('app'),
        defaultHandlesApp: session.defaultSession.protocol.isProtocolHandled('app'),
      };
    });
    expect(facts).toEqual({
      windows: 1,
      windowUsesPartition: true,
      windowUsesDefault: false,
      partitionHandlesApp: true,
      defaultHandlesApp: false,
    });
  });

  test('the page origin is app://shipcheck', async () => {
    expect(page.url()).toBe('app://shipcheck/index.html');
    expect(await page.evaluate(() => location.origin)).toBe('app://shipcheck');
  });

  test('the renderer sees no Node, no process, no Buffer, no require', async () => {
    const globals = await page.evaluate(() => ({
      require: typeof (globalThis as Record<string, unknown>)['require'],
      process: typeof (globalThis as Record<string, unknown>)['process'],
      Buffer: typeof (globalThis as Record<string, unknown>)['Buffer'],
      module: typeof (globalThis as Record<string, unknown>)['module'],
      global: typeof (globalThis as Record<string, unknown>)['global'],
      ipcRenderer: typeof (globalThis as Record<string, unknown>)['ipcRenderer'],
    }));
    expect(globals).toEqual({
      require: 'undefined',
      process: 'undefined',
      Buffer: 'undefined',
      module: 'undefined',
      global: 'undefined',
      ipcRenderer: 'undefined',
    });
  });

  test('a sandboxed preload cannot reach fs, child_process or os (probe preload, same web preferences)', async () => {
    const probe = await openProbe(running, 'probe-preload.cjs');
    try {
      const findings = (await probe.evaluate(() => window.probe)) as Record<string, string | boolean>;
      test.info().annotations.push({ type: 'assumption', description: `sandboxed preload findings: ${JSON.stringify(findings)}` });
      expect(findings['sandboxed']).toBe(true);
      expect(findings['contextIsolated']).toBe(true);
      expect(findings['processType']).toBe('renderer');
      for (const module of ['requireFs', 'requireChildProcess', 'requireOs']) {
        expect(String(findings[module]), module).toMatch(/^error:/);
      }
    } finally {
      await probe.close();
    }
  });
});

test.describe('the preload surface (section 4.1)', () => {
  test('window.shipcheckDesktop has exactly the eight members of the contract', async () => {
    const keys = await page.evaluate(() => Object.keys(window.shipcheckDesktop ?? {}).sort());
    expect(keys).toEqual([...API_MEMBERS]);
    expect(await page.evaluate(() => window.shipcheckDesktop?.apiVersion)).toBe(1);
  });

  test('the object cannot be replaced, extended or emptied by the page', async () => {
    const outcome = await page.evaluate(() => {
      const api = window.shipcheckDesktop as unknown as Record<string, unknown>;
      const original = api['restartBackend'];
      const attempts: string[] = [];
      const attempt = (name: string, action: () => void) => {
        try {
          action();
        } catch (error) {
          attempts.push(`${name}: ${(error as Error).name}`);
        }
      };
      attempt('replace a member', () => {
        api['restartBackend'] = () => 'tampered';
      });
      attempt('add a member', () => {
        api['extra'] = 1;
      });
      attempt('delete a member', () => {
        delete api['setLanguage'];
      });
      attempt('replace the object', () => {
        (window as unknown as Record<string, unknown>)['shipcheckDesktop'] = {};
      });
      return {
        keys: Object.keys(window.shipcheckDesktop ?? {}).sort(),
        sameMember: window.shipcheckDesktop?.restartBackend === original,
        setLanguage: typeof window.shipcheckDesktop?.setLanguage,
        frozen: Object.isFrozen(window.shipcheckDesktop),
        attempts,
      };
    });
    test.info().annotations.push({ type: 'assumption', description: `frozen bridge object: ${JSON.stringify(outcome)}` });
    expect(outcome.keys).toEqual([...API_MEMBERS]);
    expect(outcome.sameMember).toBe(true);
    expect(outcome.setLanguage).toBe('function');
    expect(outcome.frozen).toBe(true);
  });

  test('main answers desktop.forbidden_sender on every channel to any window but the app window', async () => {
    const raw = await openProbe(running, 'raw-ipc-preload.cjs');
    try {
      for (const channel of INVOKE_CHANNELS) {
        const answer = await raw.evaluate((name) => window.rawInvoke?.(name, 'en'), channel);
        expect(answer, channel).toEqual({ ok: false, code: 'desktop.forbidden_sender' });
      }
      await waitForOccurrences('IPC from an untrusted sender', INVOKE_CHANNELS.length);
    } finally {
      await raw.close();
    }
    // The same calls through the real API from the app window still work.
    const connection = await page.evaluate(() => window.shipcheckDesktop?.getBackendConnection());
    expect(connection).toEqual({ baseUrl: backend.baseUrl, token: backend.token });
  });
});

test.describe('navigation, new windows, permissions and egress (section 5.5)', () => {
  test('navigation away from app://shipcheck is cancelled', async () => {
    const before = occurrences('navigation blocked');
    for (const target of ['https://example.org/', 'file:///etc/hostname', `${backend.origin}/api/v1/health`]) {
      await page.evaluate((url) => {
        location.href = url;
      }, target);
    }
    // Chromium refuses a file: target from a non-file page before main hears of it, so the guard of
    // main logs the other two. Either way the page stays where it was.
    await waitForOccurrences('navigation blocked', before + 2);
    expect(page.url()).toBe('app://shipcheck/index.html');
    expect(backend.requests).toEqual([]);
  });

  test('window.open always returns nothing and opens no window; only an https link reaches the system browser', async () => {
    const results = await page.evaluate(() => [
      window.open('https://example.org/docs', '_blank'),
      window.open('http://example.org/', '_blank'),
      window.open('file:///etc/hostname', '_blank'),
      window.open('javascript:alert(1)', '_blank'),
      window.open('app://shipcheck/index.html', '_blank'),
    ].map((handle) => handle === null));
    expect(results).toEqual([true, true, true, true, true]);
    // The handler of main sees the http: and app: targets; Chromium itself refuses file: and
    // javascript: targets before it gets there.
    await waitForOccurrences('window.open dropped', 2);
    await expect
      .poll(() => running.records().filter((record) => record.kind === 'openExternal').map((record) => record.payload))
      .toEqual(['https://example.org/docs']);
    expect(running.app.windows()).toHaveLength(1);
  });

  test('every permission is denied', async () => {
    const results = await page.evaluate(async () => {
      const geolocation = await new Promise<number>((resolve) =>
        navigator.geolocation.getCurrentPosition(
          () => resolve(0),
          (error) => resolve(error.code),
          { timeout: 5000 },
        ),
      );
      const notification = await Notification.requestPermission();
      const query = await navigator.permissions.query({ name: 'geolocation' });
      return { geolocation, notification, state: query.state };
    });
    expect(results).toEqual({ geolocation: 1, notification: 'denied', state: 'denied' });
  });

  test('the egress filter cancels every request that is not the app or the backend API', async () => {
    const attempts = [
      'https://example.org/',
      'http://example.org/',
      `${backend.origin}/`, // the backend host, but not under /api/v1
      `${backend.origin}/actuator`,
      'file:///etc/hostname',
    ];
    const outcomes: Record<string, string | undefined> = {};
    for (const url of attempts) {
      const result = await running.app.evaluate((_electron, target) => __shipcheck.tryLoad(target), url);
      outcomes[url] = result.error;
      expect(result.loaded, url).toBe(false);
      expect(result.error, url).toContain('ERR_BLOCKED_BY_CLIENT');
    }
    test.info().annotations.push({ type: 'assumption', description: `egress outcomes: ${JSON.stringify(outcomes)}` });
    expect(backend.requests).toEqual([]);

    // Control: the same host under /api/v1 is allowed, so the filter is not simply blocking everything.
    const allowed = await running.app.evaluate((_electron, target) => __shipcheck.tryLoad(target), `${backend.origin}/api/v1/health`);
    expect(allowed.loaded).toBe(true);
    expect(backend.requests.map((request) => request.path)).toEqual(['/api/v1/health']);
    await expect
      .poll(() => occurrences('request blocked by the egress allowlist'))
      .toBeGreaterThanOrEqual(attempts.length);
  });

  test('session.fetch on the app session: the egress allowlist alone blocks a remote URL, no page and no CSP involved', async () => {
    const fetchFromMain = (url: string, headers?: Record<string, string>) =>
      running.app.evaluate((_electron, args) => __shipcheck.sessionFetch(args.url, args.headers), { url, headers });
    const seen = backend.requests.length;
    const blockedBefore = occurrences('request blocked by the egress allowlist');

    for (const url of ['https://example.org/', 'http://example.org/', `${backend.origin}/actuator`, `${backend.origin}/`]) {
      const result = await fetchFromMain(url, { Authorization: `Bearer ${backend.token}` });
      expect(result.ok, url).toBe(false);
      expect(result.error, url).toContain('ERR_BLOCKED_BY_CLIENT');
    }
    expect(backend.requests.length).toBe(seen); // nothing reached the fake backend
    await waitForOccurrences('request blocked by the egress allowlist', blockedBefore + 4);

    // Controls: the backend API under /api/v1 and the app origin answer, so the filter is not
    // simply refusing everything.
    const api = await fetchFromMain(`${backend.origin}/api/v1/health`, { Authorization: `Bearer ${backend.token}` });
    expect(api).toEqual({ ok: true, status: 200, error: undefined });
    expect(backend.requests.slice(seen).map((request) => request.path)).toEqual(['/api/v1/health']);
    const own = await fetchFromMain('app://shipcheck/index.html');
    expect(own).toEqual({ ok: true, status: 200, error: undefined });
  });

  test('the log names the blocked requests without a query string and never holds the token', async () => {
    await running.app.evaluate((_electron, target) => __shipcheck.tryLoad(target), 'https://example.org/path?secret=1#frag');
    await expect.poll(() => running.log()).toContain('url=https://example.org/path');
    expect(running.log()).not.toContain('secret=1');
    expect(running.log()).not.toContain(backend.token);
  });
});
