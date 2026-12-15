// The constants table of docs/desktop.md ("Constants"). Code and tests use these names,
// never a copy of a number. A unit test compares this file with the table in the contract.

export const APP_NAME = 'ShipCheck';
export const APP_SCHEME = 'app';
export const APP_HOST = 'shipcheck';

/** Origin of the packaged page and the only value of SHIPCHECK_ALLOWED_ORIGINS set by Electron. */
export const ORIGIN = 'app://shipcheck';
export const APP_ENTRY_URL = 'app://shipcheck/index.html';
/** The Chromium session partition of the window. */
export const PARTITION = 'persist:shipcheck';

export const TOKEN_BYTES = 32;
export const NONCE_BYTES = 16;
export const PORT_MIN = 1024;
export const PORT_MAX = 65535;
export const PORT_PROBE_ATTEMPTS = 3;
export const MAX_START_ATTEMPTS = 3;
export const HEALTH_INTERVAL_MS = 250;
export const HEALTH_REQUEST_TIMEOUT_MS = 1000;
export const START_TIMEOUT_MS = 60000;
export const CONFIG_EXIT_MS = 10000;
export const STOP_GRACE_MS = 10000;
export const STOP_KILL_WAIT_MS = 5000;
export const MAX_RESTARTS = 3;
export const RESTART_WINDOW_MS = 300000;
export const RESTART_BACKOFF_MS: readonly number[] = [1000, 2000, 4000];
export const RENDERER_CRASH_LIMIT = 3;
export const RENDERER_CRASH_WINDOW_MS = 60000;
export const URL_MAX_CHARS = 2048;
export const EXTERNAL_TOKEN_MAX_CHARS = 256;
export const LOG_MAX_BYTES = 5242880;
export const LOG_FILES = 3;
export const LOG_LINE_MAX = 8192;
/** docs/desktop.md 8.5: the longest path a picker hands to the renderer, in Unicode code points (the unit of the backend's input.path limit). */
export const PICK_PATH_MAX_CHARS = 4096;
export const WINDOW_DEFAULT = { width: 1280, height: 800 } as const;
export const WINDOW_MIN = { width: 960, height: 600 } as const;
export const EXIT_CONFIG = 78;
export const EXIT_DATABASE = 69;

/** --brand-bg of logos/cores.css (section 5.4). */
export const BRAND_BACKGROUND = '#24282f';

/** Scheme privileges of section 5.1: no bypassCSP, no allowServiceWorkers, no stream. */
export const SCHEME_PRIVILEGES = {
  standard: true,
  secure: true,
  supportFetchAPI: true,
  corsEnabled: true,
} as const;
