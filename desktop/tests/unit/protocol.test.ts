import * as fs from 'node:fs';
import * as os from 'node:os';
import * as path from 'node:path';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { NONCE_BYTES } from '../../src/main/constants';
import { createLogger } from '../../src/main/log/logger';
import {
  CONTENT_TYPES,
  NONCE_PLACEHOLDER,
  buildCsp,
  createAppHandler,
  locate,
} from '../../src/main/protocol';
import { codeBlock, readDoc, section } from '../support/docs';

let tmp: string;
let root: string;
beforeEach(() => {
  tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'shipcheck-protocol-'));
  root = path.join(tmp, 'renderer');
  fs.mkdirSync(path.join(root, 'assets'), { recursive: true });
  fs.writeFileSync(path.join(root, 'index.html'), '<!doctype html><title>plain</title>');
  fs.writeFileSync(path.join(root, 'main.js'), 'console.log(1)');
  fs.writeFileSync(path.join(root, 'assets', 'logo.svg'), '<svg/>');
  fs.writeFileSync(path.join(tmp, 'secret.txt'), 'outside the root');
});
afterEach(() => {
  fs.rmSync(tmp, { recursive: true, force: true });
});

describe('buildCsp (section 5.3)', () => {
  it('is exactly the policy of the contract', () => {
    const doc = codeBlock(section(readDoc('desktop.md'), '### 5.3 Content Security Policy'));
    const expected = doc
      .replace('<nonce>', 'NONCE')
      .replace('<backend origin>', 'http://127.0.0.1:4242')
      .split('\n')
      .map((line) => line.trim())
      .join(' ');
    expect(buildCsp('http://127.0.0.1:4242', 'NONCE')).toBe(expected);
  });

  it('has only the self origin in connect-src without a backend', () => {
    expect(buildCsp(undefined)).toContain("connect-src 'self'; base-uri");
  });

  it('puts the nonce in style-src only, and no nonce means style-src self', () => {
    expect(buildCsp(undefined, 'abc')).toContain("style-src 'self' 'nonce-abc'");
    expect(buildCsp(undefined)).toContain("style-src 'self';");
  });

  it('never allows inline code, eval or a remote source', () => {
    const csp = buildCsp('http://127.0.0.1:4242', 'abc');
    expect(csp).not.toMatch(/unsafe-inline|unsafe-eval|https?:\/\/(?!127\.0\.0\.1:4242)/);
    expect(csp).toContain("default-src 'none'");
    expect(csp).toContain("frame-ancestors 'none'");
    expect(csp).toContain("object-src 'none'");
  });
});

describe('locate (section 5.2)', () => {
  const file = (relative: string) => path.join(root, ...relative.split('/'));

  it('maps files and the root', () => {
    expect(locate(root, '/')).toEqual({ file: file('index.html') });
    expect(locate(root, '/index.html')).toEqual({ file: file('index.html') });
    expect(locate(root, '/main.js')).toEqual({ file: file('main.js') });
    expect(locate(root, '/assets/logo.svg')).toEqual({ file: file('assets/logo.svg') });
    expect(locate(root, '/./main.js')).toEqual({ file: file('main.js') });
    expect(locate(root, '//main.js')).toEqual({ file: file('main.js') });
  });

  it('decodes the path once', () => {
    fs.writeFileSync(path.join(root, 'with space.txt'), 'x');
    expect(locate(root, '/with%20space.txt')).toEqual({ file: file('with space.txt') });
    // %25 is a literal percent sign: decoded once it is the name "%20", which does not exist.
    expect(locate(root, '/with%2520space.txt')).toEqual({ notFound: true });
  });

  it('falls back to index.html for a path with no extension and no file (Angular routes)', () => {
    expect(locate(root, '/runs/42')).toEqual({ file: file('index.html') });
    expect(locate(root, '/assets')).toEqual({ file: file('index.html') }); // a directory is not a file
  });

  it('answers 404 for a missing file that has an extension', () => {
    expect(locate(root, '/missing.js')).toEqual({ notFound: true });
    expect(locate(root, '/assets/missing.svg')).toEqual({ notFound: true });
  });

  it.each([
    ['dot-dot segment', '/../secret.txt'],
    ['dot-dot inside', '/assets/../../secret.txt'],
    ['encoded dot-dot', '/%2e%2e/secret.txt'],
    ['encoded slash', '/assets%2flogo.svg'],
    ['encoded slash upper case', '/assets%2Flogo.svg'],
    ['encoded backslash', '/assets%5clogo.svg'],
    ['backslash', '/assets\\logo.svg'],
    ['NUL', '/main.js%00.png'],
    ['drive letter', '/C:/Windows/win.ini'],
    ['drive letter without slash', '/C:foo'],
    ['alternate data stream', '/main.js::$DATA'],
    ['malformed escape', '/%E0%A4%A'],
  ])('rejects %s', (_label, pathname) => {
    expect(locate(root, pathname)).toEqual({ notFound: true });
  });

  it('refuses a symlink that leaves the root', () => {
    fs.symlinkSync(path.join(tmp, 'secret.txt'), path.join(root, 'link.txt'));
    expect(locate(root, '/link.txt')).toEqual({ notFound: true });
  });

  it('allows a symlink that stays inside the root', () => {
    fs.symlinkSync(path.join(root, 'main.js'), path.join(root, 'alias.js'));
    expect(locate(root, '/alias.js')).toEqual({ file: file('alias.js') });
  });
});

describe('the app://shipcheck handler', () => {
  const noopLogger = createLogger({ sink: { append: () => undefined } });
  const fixedBytes = (size: number): Uint8Array => new Uint8Array(size).fill(1);

  function handler(origin: string | undefined = 'http://127.0.0.1:4242') {
    return createAppHandler({
      rendererRoot: root,
      getBackendOrigin: () => origin,
      randomBytes: fixedBytes,
      logger: noopLogger,
    });
  }

  const get = (pathname: string, init?: RequestInit) =>
    handler()(new Request(`app://shipcheck${pathname}`, init));

  it('serves a file with its content type and the security headers', async () => {
    const response = await get('/main.js');
    expect(response.status).toBe(200);
    expect(await response.text()).toBe('console.log(1)');
    expect(response.headers.get('content-type')).toBe('text/javascript; charset=utf-8');
    expect(response.headers.get('x-content-type-options')).toBe('nosniff');
    expect(response.headers.get('referrer-policy')).toBe('no-referrer');
    expect(response.headers.get('content-security-policy')).toBe(buildCsp('http://127.0.0.1:4242'));
    expect(response.headers.get('cache-control')).toBeNull();
  });

  it('serves HTML as no-store', async () => {
    const response = await get('/');
    expect(response.headers.get('content-type')).toBe('text/html; charset=utf-8');
    expect(response.headers.get('cache-control')).toBe('no-store');
    expect(await response.text()).toContain('<title>plain</title>');
  });

  it('answers HEAD without a body and POST with 405', async () => {
    const head = await get('/main.js', { method: 'HEAD' });
    expect(head.status).toBe(200);
    expect(await head.text()).toBe('');
    expect(head.headers.get('content-type')).toBe('text/javascript; charset=utf-8');

    for (const method of ['POST', 'PUT', 'DELETE', 'PATCH']) {
      const response = await get('/main.js', { method, body: method === 'DELETE' ? undefined : 'x' });
      expect(response.status, method).toBe(405);
      expect(response.headers.get('allow')).toBe('GET, HEAD');
      expect(response.headers.get('content-security-policy')).toContain("default-src 'none'");
    }
  });

  it('answers 404 for another host, a missing file and a traversal attempt', async () => {
    expect((await handler()(new Request('app://evil/main.js'))).status).toBe(404);
    expect((await get('/missing.js')).status).toBe(404);
    expect((await get('/%2e%2e/secret.txt')).status).toBe(404);
    const notFound = await get('/missing.js');
    expect(notFound.headers.get('x-content-type-options')).toBe('nosniff');
  });

  it('falls back to index.html for a route', async () => {
    const response = await get('/runs/42');
    expect(response.status).toBe(200);
    expect(await response.text()).toContain('<title>plain</title>');
  });

  it('uses application/octet-stream for an unknown extension', async () => {
    fs.writeFileSync(path.join(root, 'blob.bin'), 'bin');
    expect((await get('/blob.bin')).headers.get('content-type')).toBe('application/octet-stream');
  });

  it('has exactly the extensions of the fixed table of section 5.2', () => {
    const line = readDoc('desktop.md')
      .split('\n')
      .find((candidate) => candidate.includes('Content types come from a fixed table')) as string;
    const listed = (/fixed table \(([^)]*)\)/.exec(line)?.[1] ?? '')
      .split(',')
      .map((name) => `.${name.trim()}`)
      .sort();
    expect(listed.length).toBeGreaterThan(5);
    expect(Object.keys(CONTENT_TYPES).sort()).toEqual(listed);
  });

  it('replaces the nonce placeholder with a fresh nonce and adds it to style-src only', async () => {
    fs.writeFileSync(
      path.join(root, 'index.html'),
      `<style nonce="${NONCE_PLACEHOLDER}"></style><app-root ngCspNonce="${NONCE_PLACEHOLDER}"></app-root>`,
    );
    const expectedNonce = Buffer.from(fixedBytes(NONCE_BYTES)).toString('base64url');
    const response = await get('/index.html');
    const body = await response.text();
    expect(body).not.toContain(NONCE_PLACEHOLDER);
    expect(body.split(expectedNonce)).toHaveLength(3); // both occurrences replaced
    const csp = response.headers.get('content-security-policy') as string;
    expect(csp).toBe(buildCsp('http://127.0.0.1:4242', expectedNonce));
    expect(csp.match(new RegExp(`nonce-${expectedNonce}`, 'g'))).toHaveLength(1);
    expect(csp).not.toContain(`script-src 'self' 'nonce`);
  });

  it('draws a different nonce for every response', async () => {
    fs.writeFileSync(path.join(root, 'index.html'), `<style nonce="${NONCE_PLACEHOLDER}"></style>`);
    let counter = 0;
    const varying = createAppHandler({
      rendererRoot: root,
      getBackendOrigin: () => undefined,
      randomBytes: (size) => new Uint8Array(size).fill(++counter),
      logger: noopLogger,
    });
    const first = (await varying(new Request('app://shipcheck/'))).headers.get('content-security-policy');
    const second = (await varying(new Request('app://shipcheck/'))).headers.get('content-security-policy');
    expect(first).not.toBe(second);
  });

  it('serves a page without the placeholder under style-src self', async () => {
    const csp = (await get('/')).headers.get('content-security-policy') as string;
    expect(csp).toContain("style-src 'self';");
    expect(csp).not.toContain('nonce');
  });

  it('reads the backend origin at every request', async () => {
    let origin: string | undefined;
    const dynamic = createAppHandler({
      rendererRoot: root,
      getBackendOrigin: () => origin,
      randomBytes: fixedBytes,
      logger: noopLogger,
    });
    const without = await dynamic(new Request('app://shipcheck/'));
    expect(without.headers.get('content-security-policy')).toContain("connect-src 'self';");
    origin = 'http://127.0.0.1:5555';
    const withOrigin = await dynamic(new Request('app://shipcheck/'));
    expect(withOrigin.headers.get('content-security-policy')).toContain("connect-src 'self' http://127.0.0.1:5555;");
  });

  it('answers 404 for a directory named like a file, and gives no listing', async () => {
    fs.mkdirSync(path.join(root, 'folder.js'));
    expect((await get('/folder.js')).status).toBe(404);
  });

  it('answers 404 when index.html cannot be read (it is a directory)', async () => {
    fs.rmSync(path.join(root, 'index.html'));
    fs.mkdirSync(path.join(root, 'index.html'));
    const response = await get('/');
    expect(response.status).toBe(404);
    expect(response.headers.get('content-security-policy')).toContain("default-src 'none'");
  });

  it('answers 404 when the root itself is gone', async () => {
    fs.rmSync(root, { recursive: true, force: true });
    expect((await get('/main.js')).status).toBe(404);
    expect((await get('/')).status).toBe(404);
  });

  it('answers 404 for a request URL that cannot be parsed', async () => {
    const response = await handler()({ method: 'GET', url: 'not a url' } as unknown as Request);
    expect(response.status).toBe(404);
  });
});
