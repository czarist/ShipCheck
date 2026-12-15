// Serves the production build the way the Electron `app://shipcheck` handler does (docs/desktop.md 5.2 and
// 5.3): same Content-Security-Policy header, `__CSP_NONCE__` replaced with a fresh nonce per response,
// `index.html` fallback for paths without an extension, 404 for a missing file with an extension.
// It is a test double of the desktop lane's handler, used to prove that the build meets section 5.6.
import { randomBytes } from 'node:crypto';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { type IncomingMessage, type Server, type ServerResponse, createServer } from 'node:http';
import type { AddressInfo } from 'node:net';
import { extname, join, normalize, resolve, sep } from 'node:path';

const CONTENT_TYPES: Record<string, string> = {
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

export const NONCE_PLACEHOLDER = '__CSP_NONCE__';

/** The policy of docs/desktop.md 5.3, word for word. `nonce` is added to `style-src` when present. */
export function contentSecurityPolicy(
  backendOrigin: string | undefined,
  nonce: string | undefined,
): string {
  return [
    "default-src 'none'",
    "script-src 'self'",
    nonce === undefined ? "style-src 'self'" : `style-src 'self' 'nonce-${nonce}'`,
    "img-src 'self' data:",
    "font-src 'self'",
    backendOrigin === undefined ? "connect-src 'self'" : `connect-src 'self' ${backendOrigin}`,
    "base-uri 'self'",
    "form-action 'none'",
    "frame-ancestors 'none'",
    "object-src 'none'",
  ].join('; ');
}

export interface DesktopLikeServer {
  /** `http://127.0.0.1:<port>` */
  readonly origin: string;
  /** The CSP header of the last HTML response. */
  lastCsp(): string | undefined;
  close(): Promise<void>;
}

export interface ServerOptions {
  /** Folder of the build, `frontend/dist/shipcheck/browser`. */
  readonly root: string;
  readonly backendOrigin: string | undefined;
  /** Honour the nonce placeholder (default). False serves the file as is, with `style-src 'self'`. */
  readonly nonce?: boolean;
}

export async function startDesktopLikeServer(options: ServerOptions): Promise<DesktopLikeServer> {
  const root = resolve(options.root);
  let lastCsp: string | undefined;

  const handle = (request: IncomingMessage, response: ServerResponse): void => {
    const method = request.method ?? 'GET';
    if (method !== 'GET' && method !== 'HEAD') {
      response.writeHead(405).end();
      return;
    }
    const url = new URL(request.url ?? '/', 'http://localhost');
    const decoded = decodeURIComponent(url.pathname);
    if (decoded.includes('\0') || decoded.includes('\\') || decoded.split('/').includes('..')) {
      response.writeHead(404).end();
      return;
    }
    let file = normalize(join(root, decoded));
    if (file !== root && !file.startsWith(root + sep)) {
      response.writeHead(404).end();
      return;
    }
    if (!existsSync(file) || statSync(file).isDirectory()) {
      if (extname(decoded) !== '') {
        response.writeHead(404).end();
        return;
      }
      file = join(root, 'index.html'); // Angular routes
    }
    const extension = extname(file);
    const headers: Record<string, string> = {
      'Content-Type': CONTENT_TYPES[extension] ?? 'application/octet-stream',
      'X-Content-Type-Options': 'nosniff',
      'Referrer-Policy': 'no-referrer',
    };
    let body: Buffer | string = readFileSync(file);
    let nonce: string | undefined;
    if (extension === '.html') {
      headers['Cache-Control'] = 'no-store';
      const text = body.toString('utf8');
      if (options.nonce !== false && text.includes(NONCE_PLACEHOLDER)) {
        nonce = randomBytes(16).toString('base64url');
        body = text.split(NONCE_PLACEHOLDER).join(nonce);
      }
    }
    headers['Content-Security-Policy'] = contentSecurityPolicy(options.backendOrigin, nonce);
    if (extension === '.html') lastCsp = headers['Content-Security-Policy'];
    response.writeHead(200, headers);
    response.end(method === 'HEAD' ? undefined : body);
  };

  const server: Server = createServer(handle);
  await new Promise<void>((done) => server.listen(0, '127.0.0.1', done));
  const { port } = server.address() as AddressInfo;
  return {
    origin: `http://127.0.0.1:${port}`,
    lastCsp: () => lastCsp,
    close: () =>
      new Promise<void>((done, fail) => {
        server.closeAllConnections();
        server.close((error) => (error ? fail(error) : done()));
      }),
  };
}
