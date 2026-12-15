import * as fs from 'node:fs';
import * as path from 'node:path';
import { APP_HOST, NONCE_BYTES } from './constants';
import type { Logger } from './log/logger';

/** If index.html contains this literal, the handler replaces it with a fresh nonce (5.3). */
export const NONCE_PLACEHOLDER = '__CSP_NONCE__';

/** Content types by extension (5.2); anything else is application/octet-stream. */
export const CONTENT_TYPES: Readonly<Record<string, string>> = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.mjs': 'text/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.json': 'application/json; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.png': 'image/png',
  '.jpg': 'image/jpeg',
  '.ico': 'image/x-icon',
  '.woff': 'font/woff',
  '.woff2': 'font/woff2',
  '.ttf': 'font/ttf',
  '.txt': 'text/plain; charset=utf-8',
};

/**
 * The Content-Security-Policy of docs/desktop.md section 5.3, sent as a response header because
 * the backend origin is dynamic. No `unsafe-inline`, no `unsafe-eval`, no remote source.
 * `nonce` is added to `style-src` only when the page uses the placeholder.
 */
export function buildCsp(backendOrigin: string | undefined, nonce?: string): string {
  const connect = backendOrigin === undefined ? "'self'" : `'self' ${backendOrigin}`;
  const style = nonce === undefined ? "'self'" : `'self' 'nonce-${nonce}'`;
  return [
    "default-src 'none'",
    "script-src 'self'",
    `style-src ${style}`,
    "img-src 'self' data:",
    "font-src 'self'",
    `connect-src ${connect}`,
    "base-uri 'self'",
    "form-action 'none'",
    "frame-ancestors 'none'",
    "object-src 'none'",
  ].join('; ');
}

export type Located = { file: string } | { notFound: true };

function isInside(root: string, candidate: string): boolean {
  const relative = path.relative(root, candidate);
  return relative === '' || (!relative.startsWith('..') && !path.isAbsolute(relative));
}

/**
 * Maps the URL path to a file under `root` (section 5.2). Decodes once; rejects NUL, backslash,
 * an encoded separator, a drive letter or other colon, and any `..` segment; the resolved path,
 * with symlinks resolved when the file exists, must stay inside the root. A path with no
 * extension and no matching file falls back to index.html (Angular routes).
 */
export function locate(root: string, rawPathname: string): Located {
  if (/%2f|%5c|%00/i.test(rawPathname) || rawPathname.includes('\\')) return { notFound: true };
  let decoded: string;
  try {
    decoded = decodeURIComponent(rawPathname);
  } catch {
    return { notFound: true };
  }
  if (decoded.includes('\0') || decoded.includes('\\')) return { notFound: true };
  const segments = decoded.split('/').filter((segment) => segment !== '' && segment !== '.');
  if (segments.some((segment) => segment === '..' || segment.includes(':'))) {
    return { notFound: true };
  }

  const indexFile = path.join(root, 'index.html');
  if (segments.length === 0) return { file: indexFile };

  const candidate = path.resolve(root, ...segments);
  if (!isInside(root, candidate)) return { notFound: true };
  let isFile = false;
  try {
    isFile = fs.statSync(candidate).isFile();
  } catch {
    isFile = false;
  }
  if (isFile) {
    const real = fs.realpathSync(candidate);
    return isInside(fs.realpathSync(root), real) ? { file: candidate } : { notFound: true };
  }
  const hasExtension = path.extname(segments[segments.length - 1] as string) !== '';
  return hasExtension ? { notFound: true } : { file: indexFile };
}

export interface ProtocolHandlerOptions {
  /** `<appPath>/renderer`, or SHIPCHECK_DESKTOP_RENDERER_DIR in an unpackaged run. */
  rendererRoot: string;
  /** The current backend origin, read at every request (it can change on a restart). */
  getBackendOrigin(): string | undefined;
  randomBytes(size: number): Uint8Array;
  logger: Logger;
}

function base64url(bytes: Uint8Array): string {
  return Buffer.from(bytes).toString('base64url');
}

/**
 * The `app://shipcheck` handler (section 5.2). GET and HEAD only, host `shipcheck` only, files
 * under the renderer root only. Every response carries the nosniff and no-referrer headers and
 * the CSP; HTML responses are `no-store`.
 */
export function createAppHandler(
  options: ProtocolHandlerOptions,
): (request: Request) => Promise<Response> {
  const { rendererRoot, logger } = options;

  function respond(
    status: number,
    body: Uint8Array | string | null,
    headers: Record<string, string>,
    csp: string,
  ): Response {
    return new Response(body as ConstructorParameters<typeof Response>[0], {
      status,
      headers: {
        'X-Content-Type-Options': 'nosniff',
        'Referrer-Policy': 'no-referrer',
        'Content-Security-Policy': csp,
        ...headers,
      },
    });
  }

  return async (request: Request): Promise<Response> => {
    const origin = options.getBackendOrigin();
    const plainCsp = buildCsp(origin);
    const method = request.method.toUpperCase();
    if (method !== 'GET' && method !== 'HEAD') {
      return respond(405, null, { Allow: 'GET, HEAD' }, plainCsp);
    }

    let url: URL;
    try {
      url = new URL(request.url);
    } catch {
      return respond(404, null, {}, plainCsp);
    }
    if (url.host !== APP_HOST) return respond(404, null, {}, plainCsp);

    let located: Located;
    try {
      located = locate(rendererRoot, url.pathname);
    } catch (error) {
      logger.warn('protocol', 'path resolution failed', { path: url.pathname, error: String(error) });
      return respond(404, null, {}, plainCsp);
    }
    if ('notFound' in located) {
      logger.debug('protocol', 'not found', { path: url.pathname });
      return respond(404, null, {}, plainCsp);
    }

    let content: Buffer;
    try {
      content = await fs.promises.readFile(located.file);
    } catch {
      logger.debug('protocol', 'file unreadable', { path: url.pathname });
      return respond(404, null, {}, plainCsp);
    }

    const extension = path.extname(located.file).toLowerCase();
    const headers: Record<string, string> = {
      'Content-Type': CONTENT_TYPES[extension] ?? 'application/octet-stream',
    };
    let body: Uint8Array | string = content;
    let csp = plainCsp;
    if (extension === '.html') {
      headers['Cache-Control'] = 'no-store';
      const text = content.toString('utf8');
      if (text.includes(NONCE_PLACEHOLDER)) {
        const nonce = base64url(options.randomBytes(NONCE_BYTES));
        body = text.split(NONCE_PLACEHOLDER).join(nonce);
        csp = buildCsp(origin, nonce);
      }
    }
    return respond(200, method === 'HEAD' ? null : body, headers, csp);
  };
}
