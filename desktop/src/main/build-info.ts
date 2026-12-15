import * as fs from 'node:fs';
import * as path from 'node:path';
import { describeError, type Logger } from './log/logger';

/** The version used when `build-info.json` is missing or damaged; the log says why. */
export const UNKNOWN_VERSION = '0.0.0.0';

const VERSION_SHAPE = /^\d+\.\d+\.\d+\.\d+$/;

/**
 * The full four-part application version, for the About dialog and the start-up log line.
 * It comes from `<appPath>/build-info.json`, which `make version` writes from the root `VERSION`
 * file. `app.getVersion()` is only three parts and is not used (docs/desktop.md 8.4).
 */
export function readVersion(appPath: string, logger: Logger): string {
  try {
    const info = JSON.parse(fs.readFileSync(path.join(appPath, 'build-info.json'), 'utf8')) as {
      version?: unknown;
    };
    if (typeof info.version === 'string' && VERSION_SHAPE.test(info.version)) return info.version;
    logger.error('main', 'build-info.json has no valid version');
  } catch (error) {
    logger.error('main', 'build-info.json unreadable', { error: describeError(error) });
  }
  return UNKNOWN_VERSION;
}
