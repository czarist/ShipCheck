import { EXTERNAL_TOKEN_MAX_CHARS, PORT_MAX, PORT_MIN, URL_MAX_CHARS } from '../constants';

// Section 2.1 of docs/desktop.md: exactly one backend mode is chosen at start.

export type BackendEnv = Readonly<Record<string, string | undefined>>;

export const VAR_COMMAND = 'SHIPCHECK_DESKTOP_BACKEND_COMMAND';
export const VAR_URL = 'SHIPCHECK_DESKTOP_BACKEND_URL';
export const VAR_TOKEN = 'SHIPCHECK_SESSION_TOKEN';

export type BackendConfig =
  | { mode: 'packaged' }
  | { mode: 'spawn-dev'; command: string[] }
  | { mode: 'external'; origin: string; hostname: string; port: number; token: string }
  | { mode: 'none' }
  /** `failed` / `backend.config_invalid`; `reason` names variables, never their values. */
  | { mode: 'invalid'; reason: string };

function parseCommand(raw: string): string[] | undefined {
  let value: unknown;
  try {
    value = JSON.parse(raw);
  } catch {
    return undefined;
  }
  if (!Array.isArray(value) || value.length === 0) return undefined;
  const entries: unknown[] = value;
  const strings = entries.filter((entry): entry is string => typeof entry === 'string');
  if (strings.length !== entries.length) return undefined;
  // Executable first; a NUL cannot be passed to an exec call.
  if (strings[0] === '' || strings.some((entry) => entry.includes('\0'))) return undefined;
  return strings;
}

// `http://<host>:<port>` and nothing else: no path, query, user info or trailing slash.
const URL_PATTERN =
  /^http:\/\/([A-Za-z0-9](?:[A-Za-z0-9._-]*[A-Za-z0-9])?|\[[0-9A-Fa-f:.]+\]):([1-9][0-9]{0,4})$/;

function parseUrl(raw: string): { origin: string; hostname: string; port: number } | undefined {
  if (raw.length > URL_MAX_CHARS) return undefined;
  const match = URL_PATTERN.exec(raw);
  if (match === null) return undefined;
  const port = Number(match[2]);
  if (port < 1 || port > PORT_MAX) return undefined;
  const host = match[1] as string;
  // `http.request` wants the bare address of an IPv6 literal.
  const hostname = host.startsWith('[') ? host.slice(1, -1) : host;
  return { origin: raw, hostname, port };
}

/** A header value must be printable ASCII; whitespace is refused by the contract. */
function isValidExternalToken(token: string): boolean {
  return token.length > 0 && token.length <= EXTERNAL_TOKEN_MAX_CHARS && /^[\x21-\x7e]+$/.test(token);
}

/**
 * Chooses the backend mode (section 2.1). A packaged app ignores every `SHIPCHECK_DESKTOP_*`
 * variable except the log level, and ignores `SHIPCHECK_SESSION_TOKEN`. A variable that is set,
 * even to an empty string, counts as set (and is then invalid).
 */
export function resolveBackendConfig(env: BackendEnv, isPackaged: boolean): BackendConfig {
  if (isPackaged) return { mode: 'packaged' };

  const rawCommand = env[VAR_COMMAND];
  const rawUrl = env[VAR_URL];
  if (rawCommand !== undefined && rawUrl !== undefined) {
    return { mode: 'invalid', reason: `${VAR_COMMAND} and ${VAR_URL} are both set` };
  }

  if (rawCommand !== undefined) {
    const command = parseCommand(rawCommand);
    return command === undefined
      ? { mode: 'invalid', reason: `${VAR_COMMAND} is not a JSON array of strings with the executable first` }
      : { mode: 'spawn-dev', command };
  }

  if (rawUrl !== undefined) {
    const url = parseUrl(rawUrl);
    if (url === undefined) {
      return { mode: 'invalid', reason: `${VAR_URL} is not http://<host>:<port>` };
    }
    const token = env[VAR_TOKEN];
    if (token === undefined || !isValidExternalToken(token)) {
      return { mode: 'invalid', reason: `${VAR_TOKEN} is missing or not a valid token for the external backend` };
    }
    return { mode: 'external', ...url, token };
  }

  return { mode: 'none' };
}

/** A port as it travels in `SHIPCHECK_PORT`: an integer in range. */
export function isValidPort(port: number): boolean {
  return Number.isInteger(port) && port >= PORT_MIN && port <= PORT_MAX;
}
