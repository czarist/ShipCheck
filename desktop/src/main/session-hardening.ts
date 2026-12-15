import { ORIGIN } from './constants';
import type { SessionLike } from './electron-like';
import { stripUrl, type Logger } from './log/logger';

export interface EgressContext {
  /** The current backend origin, `http://127.0.0.1:<port>` (or the `external` URL); none without one. */
  backendOrigin: string | undefined;
  isPackaged: boolean;
}

/**
 * The egress allowlist of section 5.5: `app://shipcheck/*`, the current backend origin under
 * `/api/v1`, `data:` URLs, same-origin `blob:` URLs, and, unpackaged only, `devtools:`.
 * Everything else, `file:` included, is not allowed.
 */
export function isEgressAllowed(raw: string, ctx: EgressContext): boolean {
  let url: URL;
  try {
    url = new URL(raw);
  } catch {
    return false;
  }
  switch (url.protocol) {
    case 'app:':
      return url.host === 'shipcheck' && url.username === '' && url.password === '';
    case 'http:':
      return (
        ctx.backendOrigin !== undefined &&
        url.origin === ctx.backendOrigin &&
        (url.pathname === '/api/v1' || url.pathname.startsWith('/api/v1/'))
      );
    case 'data:':
      return true;
    case 'blob:':
      return raw.startsWith(`blob:${ORIGIN}/`);
    case 'devtools:':
      return !ctx.isPackaged;
    default:
      return false;
  }
}

export interface SessionHardeningDeps {
  getBackendOrigin(): string | undefined;
  isPackaged: boolean;
  logger: Logger;
}

/**
 * Deny-all permission handlers and the `webRequest` egress filter (section 5.5). Applied to the
 * window's session and, as defense in depth, to the default session.
 */
export function hardenSession(ses: SessionLike, deps: SessionHardeningDeps): void {
  ses.setPermissionRequestHandler((_contents, permission, callback) => {
    deps.logger.debug('main', 'permission request denied', { permission });
    callback(false);
  });
  ses.setPermissionCheckHandler(() => false);
  ses.setDevicePermissionHandler(() => false);
  ses.setSpellCheckerEnabled(false);
  ses.webRequest.onBeforeRequest((details, callback) => {
    const allowed = isEgressAllowed(details.url, {
      backendOrigin: deps.getBackendOrigin(),
      isPackaged: deps.isPackaged,
    });
    if (!allowed) deps.logger.warn('main', 'request blocked by the egress allowlist', { url: stripUrl(details.url) });
    callback({ cancel: !allowed });
  });
}
