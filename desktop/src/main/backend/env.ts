import { ORIGIN } from '../constants';
import { isValidPort, type BackendEnv } from './config';

// Section 2.5 of docs/desktop.md: the environment passed to the backend. `SHIPCHECK_PORT`,
// `SHIPCHECK_SESSION_TOKEN`, `SHIPCHECK_ALLOWED_ORIGINS` and `SHIPCHECK_ALLOWED_HOSTS` are fixed by
// DECISIONS.md #23, `SHIPCHECK_DATA_DIR` by #25 point 7; `QUARKUS_PROFILE` only selects the profile.

export const ENV = {
  port: 'SHIPCHECK_PORT',
  token: 'SHIPCHECK_SESSION_TOKEN',
  origins: 'SHIPCHECK_ALLOWED_ORIGINS',
  hosts: 'SHIPCHECK_ALLOWED_HOSTS',
  dataDir: 'SHIPCHECK_DATA_DIR',
  profile: 'QUARKUS_PROFILE',
} as const;

/** What a packaged backend inherits from Electron; everything else is dropped. */
export const INHERITED_NAMES: readonly string[] = [
  'PATH',
  'HOME',
  'USERPROFILE',
  'APPDATA',
  'LOCALAPPDATA',
  'SystemRoot',
  'TEMP',
  'TMP',
  'TMPDIR',
  'LANG',
];
const INHERITED_PREFIX = 'LC_';

export interface BackendEnvInput {
  mode: 'packaged' | 'spawn-dev';
  /** Electron's own environment. */
  parent: BackendEnv;
  /** Environment names are case-insensitive on Windows only. */
  platform: NodeJS.Platform;
  port: number;
  token: string;
  /** Absolute `<userData>/data`. */
  dataDir: string;
}

/**
 * The child environment. `packaged` is built from an allowlist (no `JAVA_TOOL_OPTIONS`,
 * `NODE_OPTIONS`, `ELECTRON_*` or user `SHIPCHECK_*` can reach the backend); `spawn-dev` inherits
 * Electron's environment (so the database variables of the developer's `.env` arrive). In both,
 * `SHIPCHECK_ALLOWED_HOSTS` is absent: the packaged app sets no extra hosts.
 */
export function buildBackendEnvironment(input: BackendEnvInput): Record<string, string> {
  if (!isValidPort(input.port)) throw new RangeError('the backend port is outside the valid range');
  const windows = input.platform === 'win32';
  const fold = (name: string): string => (windows ? name.toUpperCase() : name);
  const allowed = new Set(INHERITED_NAMES.map(fold));
  const isAllowed = (name: string): boolean =>
    allowed.has(fold(name)) || fold(name).startsWith(INHERITED_PREFIX);
  const own = new Set([ENV.port, ENV.token, ENV.origins, ENV.hosts, ENV.dataDir, ENV.profile].map(fold));

  const env: Record<string, string> = {};
  for (const [name, value] of Object.entries(input.parent)) {
    if (value === undefined) continue;
    // The variables below are set by Electron; an inherited copy never survives.
    if (own.has(fold(name)) && !(input.mode === 'spawn-dev' && fold(name) === fold(ENV.profile))) continue;
    if (input.mode === 'packaged' && !isAllowed(name)) continue;
    env[name] = value;
  }

  env[ENV.port] = String(input.port);
  env[ENV.token] = input.token;
  env[ENV.origins] = ORIGIN;
  env[ENV.dataDir] = input.dataDir;
  if (input.mode === 'packaged') env[ENV.profile] = 'desktop';
  return env;
}
