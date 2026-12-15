import { describe, expect, it, vi } from 'vitest';
import { URL_MAX_CHARS } from '../../src/main/constants';
import { createLogger } from '../../src/main/log/logger';
import { attachContentsHardening, isAppUrl, openExternalSafely } from '../../src/main/navigation';
import { hardenSession, isEgressAllowed } from '../../src/main/session-hardening';
import { FakeContents, FakeSession } from '../support/fake-electron';

function recordingLogger() {
  const lines: string[] = [];
  return { lines, logger: createLogger({ sink: { append: (text) => void lines.push(text) }, level: 'debug' }) };
}

function fakeShell() {
  const opened: string[] = [];
  return {
    opened,
    shell: {
      openExternal: vi.fn(async (url: string) => void opened.push(url)),
      openPath: vi.fn(async () => ''),
    },
  };
}

describe('isAppUrl', () => {
  it.each([
    ['app://shipcheck/index.html', true],
    ['app://shipcheck', true],
    ['app://shipcheck/runs/1?x=1#y', true],
    ['app://other/index.html', false],
    ['app://shipcheck:8080/index.html', false],
    ['app://user@shipcheck/index.html', false],
    ['app://user:pw@shipcheck/index.html', false],
    ['https://shipcheck/index.html', false],
    ['file:///etc/passwd', false],
    ['http://127.0.0.1:1234/api/v1/health', false],
    ['javascript:alert(1)', false],
    ['not a url', false],
    ['', false],
  ])('%s -> %s', (url, expected) => {
    expect(isAppUrl(url)).toBe(expected);
  });
});

describe('openExternalSafely (section 5.5)', () => {
  it('opens a plain https URL in the system browser', async () => {
    const { shell, opened } = fakeShell();
    const { logger } = recordingLogger();
    expect(await openExternalSafely('https://example.com/docs?q=1', { shell, logger })).toBe(true);
    expect(opened).toEqual(['https://example.com/docs?q=1']);
  });

  it.each([
    ['http', 'http://example.com'],
    ['file', 'file:///etc/passwd'],
    ['javascript', 'javascript:alert(1)'],
    ['data', 'data:text/html,<b>x</b>'],
    ['a custom scheme', 'app://shipcheck/index.html'],
    ['ftp', 'ftp://example.com'],
    ['user info (user)', 'https://user@example.com/'],
    ['user info (password)', 'https://user:secret@example.com/'],
    ['not a URL', 'example.com/no-scheme'],
    ['an empty string', ''],
    ['too long', `https://example.com/${'a'.repeat(URL_MAX_CHARS)}`],
  ])('refuses %s', async (_label, url) => {
    const { shell, opened } = fakeShell();
    const { logger, lines } = recordingLogger();
    expect(await openExternalSafely(url, { shell, logger })).toBe(false);
    expect(opened).toEqual([]);
    expect(lines.join('')).toContain('WARN');
  });

  it('refuses a value that is not a string', async () => {
    const { shell } = fakeShell();
    const { logger } = recordingLogger();
    expect(await openExternalSafely(undefined, { shell, logger })).toBe(false);
    expect(await openExternalSafely({ href: 'https://example.com' }, { shell, logger })).toBe(false);
    expect(shell.openExternal).not.toHaveBeenCalled();
  });

  it('accepts a URL of exactly URL_MAX_CHARS characters', async () => {
    const { shell } = fakeShell();
    const { logger } = recordingLogger();
    const prefix = 'https://example.com/';
    const url = prefix + 'a'.repeat(URL_MAX_CHARS - prefix.length);
    expect(url).toHaveLength(URL_MAX_CHARS);
    expect(await openExternalSafely(url, { shell, logger })).toBe(true);
  });

  it('does not log the query string of a refused URL', async () => {
    const { shell } = fakeShell();
    const { logger, lines } = recordingLogger();
    await openExternalSafely('http://example.com/path?secret=1', { shell, logger });
    expect(lines.join('')).toContain('http://example.com/path');
    expect(lines.join('')).not.toContain('secret=1');
  });

  it('reports false when the system browser cannot be started', async () => {
    const { logger } = recordingLogger();
    const shell = {
      openExternal: async () => {
        throw new Error('no browser');
      },
      openPath: async () => '',
    };
    expect(await openExternalSafely('https://example.com', { shell, logger })).toBe(false);
  });
});

describe('attachContentsHardening (section 5.5)', () => {
  function attach() {
    const contents = new FakeContents();
    const { shell, opened } = fakeShell();
    const { logger, lines } = recordingLogger();
    attachContentsHardening(contents, { shell, logger });
    return { contents, opened, lines };
  }

  const navigationEvents = ['will-navigate', 'will-redirect', 'will-frame-navigate'];

  it.each(navigationEvents)('%s is cancelled for a target outside app://shipcheck', (event) => {
    const { contents, lines } = attach();
    for (const url of ['https://example.com/', 'file:///etc/passwd', 'http://127.0.0.1:9/x', 'app://evil/x']) {
      const preventDefault = vi.fn();
      contents.emit(event, { url, preventDefault });
      expect(preventDefault, `${event} ${url}`).toHaveBeenCalledTimes(1);
    }
    expect(lines.join('')).toContain('navigation blocked');
  });

  it.each(navigationEvents)('%s is allowed inside app://shipcheck', (event) => {
    const { contents } = attach();
    const preventDefault = vi.fn();
    contents.emit(event, { url: 'app://shipcheck/runs/1', preventDefault });
    expect(preventDefault).not.toHaveBeenCalled();
  });

  it('refuses <webview>', () => {
    const { contents } = attach();
    const preventDefault = vi.fn();
    contents.emit('will-attach-webview', { preventDefault });
    expect(preventDefault).toHaveBeenCalledTimes(1);
  });

  it('denies every window.open, sending only https targets to the system browser', () => {
    const { contents, opened } = attach();
    const handler = contents.windowOpenHandler;
    expect(handler).toBeDefined();
    expect(handler?.({ url: 'https://example.com/help' })).toEqual({ action: 'deny' });
    expect(handler?.({ url: 'HTTPS://example.com/upper' })).toEqual({ action: 'deny' });
    for (const url of ['http://example.com', 'file:///x', 'javascript:1', 'app://shipcheck/x', 'about:blank']) {
      expect(handler?.({ url })).toEqual({ action: 'deny' });
    }
    return Promise.resolve().then(() => {
      expect(opened).toEqual(['https://example.com/help', 'https://example.com/upper']);
    });
  });
});

describe('isEgressAllowed (section 5.5)', () => {
  const ctx = { backendOrigin: 'http://127.0.0.1:45123', isPackaged: false };

  it.each([
    ['app://shipcheck/index.html', true],
    ['app://shipcheck/locales/en.json', true],
    ['app://evil/index.html', false],
    ['app://user@shipcheck/index.html', false],
    ['http://127.0.0.1:45123/api/v1/health', true],
    ['http://127.0.0.1:45123/api/v1', true],
    ['http://127.0.0.1:45123/api/v1/settings?x=1', true],
    ['http://127.0.0.1:45123/api/v2/health', false],
    ['http://127.0.0.1:45123/api/v1evil', false],
    ['http://127.0.0.1:45123/', false],
    ['http://127.0.0.1:45124/api/v1/health', false],
    ['http://localhost:45123/api/v1/health', false],
    ['https://127.0.0.1:45123/api/v1/health', false],
    ['data:image/png;base64,AAAA', true],
    ['blob:app://shipcheck/6f1d0b2c-1111-2222-3333-444455556666', true],
    ['blob:https://example.com/6f1d0b2c', false],
    ['devtools://devtools/bundled/inspector.html', true],
    ['file:///etc/passwd', false],
    ['https://example.com/', false],
    ['http://example.com/', false],
    ['ws://127.0.0.1:45123/api/v1/socket', false],
    ['ftp://example.com/', false],
    ['chrome-extension://abc/x', false],
    ['not a url', false],
  ])('%s -> %s', (url, expected) => {
    expect(isEgressAllowed(url, ctx)).toBe(expected);
  });

  it('allows no http URL when there is no backend', () => {
    expect(isEgressAllowed('http://127.0.0.1:45123/api/v1/health', { backendOrigin: undefined, isPackaged: false })).toBe(false);
  });

  it('does not allow devtools: in a packaged app', () => {
    expect(isEgressAllowed('devtools://devtools/bundled/inspector.html', { backendOrigin: undefined, isPackaged: true })).toBe(false);
  });

  it('follows an external backend host', () => {
    const external = { backendOrigin: 'http://backend:8080', isPackaged: false };
    expect(isEgressAllowed('http://backend:8080/api/v1/health', external)).toBe(true);
    expect(isEgressAllowed('http://backend:8081/api/v1/health', external)).toBe(false);
  });
});

describe('hardenSession (section 5.5)', () => {
  function harden(origin: string | undefined = 'http://127.0.0.1:45123') {
    const session = new FakeSession();
    const { logger, lines } = recordingLogger();
    let currentOrigin: string | undefined = origin;
    hardenSession(session, { getBackendOrigin: () => currentOrigin, isPackaged: true, logger });
    return { session, lines, setOrigin: (value: string | undefined) => void (currentOrigin = value) };
  }

  it('denies every permission request, check and device permission', () => {
    const { session } = harden();
    const granted = vi.fn();
    session.permissionRequest?.({}, 'geolocation', granted);
    session.permissionRequest?.({}, 'notifications', granted);
    expect(granted.mock.calls).toEqual([[false], [false]]);
    for (const permission of ['media', 'clipboard-read', 'loopback-network', 'local-network-access', 'openExternal']) {
      expect(session.permissionCheck?.(null, permission)).toBe(false);
    }
    expect(session.devicePermission?.({ deviceType: 'usb' })).toBe(false);
  });

  it('turns the spell checker off', () => {
    expect(harden().session.spellChecker).toBe(false);
  });

  it('cancels a request outside the allowlist and logs it without the query string', () => {
    const { session, lines } = harden();
    const callback = vi.fn();
    session.beforeRequest?.({ url: 'https://example.com/track?id=42' }, callback);
    expect(callback).toHaveBeenCalledWith({ cancel: true });
    expect(lines.join('')).toContain('https://example.com/track');
    expect(lines.join('')).not.toContain('id=42');
  });

  it('lets the page, the backend and data URLs through', () => {
    const { session } = harden();
    for (const url of ['app://shipcheck/main.js', 'http://127.0.0.1:45123/api/v1/health', 'data:text/plain,x']) {
      const callback = vi.fn();
      session.beforeRequest?.({ url }, callback);
      expect(callback, url).toHaveBeenCalledWith({ cancel: false });
    }
  });

  it('reads the backend origin at every request, so a new port takes effect at once', () => {
    const { session, setOrigin } = harden('http://127.0.0.1:1111');
    const url = 'http://127.0.0.1:2222/api/v1/health';
    const first = vi.fn();
    session.beforeRequest?.({ url }, first);
    expect(first).toHaveBeenCalledWith({ cancel: true });
    setOrigin('http://127.0.0.1:2222');
    const second = vi.fn();
    session.beforeRequest?.({ url }, second);
    expect(second).toHaveBeenCalledWith({ cancel: false });
  });
});
