import { randomBytes } from 'node:crypto';
import * as path from 'node:path';
import { RotatingLogFile } from '../log/rotating-file';
import {
  CONFIG_INVALID_STATUS,
  NotConfiguredSupervisor,
  type BackendSupervisor,
  type SupervisorContext,
} from '../supervisor';
import { BackendLog } from './backend-log';
import { resolveBackendConfig } from './config';
import { ExternalSupervisor } from './external';
import { ManagedSupervisor, realDeps, type ManagedDeps, type Timings } from './managed';

export interface SupervisorOverrides {
  deps?: Partial<ManagedDeps>;
  timings?: Partial<Timings>;
}

/**
 * Picks the supervisor for the mode the environment asks for (section 2.1): the two managed modes,
 * `external`, or one that starts nothing (no mode, or an invalid configuration). The overrides are
 * for tests only; the production entry passes none.
 */
export function createSupervisor(
  context: SupervisorContext,
  overrides: SupervisorOverrides = {},
): BackendSupervisor {
  const { logger } = context;
  const config = resolveBackendConfig(context.env, context.isPackaged);
  switch (config.mode) {
    case 'none':
      return new NotConfiguredSupervisor();
    case 'invalid':
      logger.error('supervisor', 'the backend configuration is invalid', { reason: config.reason });
      return new NotConfiguredSupervisor(CONFIG_INVALID_STATUS, 'invalid');
    case 'external':
      return new ExternalSupervisor({
        origin: config.origin,
        hostname: config.hostname,
        port: config.port,
        token: config.token,
        logger,
      });
    case 'packaged':
    case 'spawn-dev':
      return new ManagedSupervisor(
        {
          mode: config.mode,
          ...(config.mode === 'spawn-dev' ? { command: config.command } : {}),
          resourcesPath: context.resourcesPath,
          dataDir: path.join(context.userDataDir, 'data'),
          env: context.env,
          platform: context.platform,
          logger,
          // Opened now, so that a backend.log already over its limit rotates at application start.
          output: new BackendLog(new RotatingLogFile(path.join(context.logsDir, 'backend.log'))),
          ...(overrides.timings === undefined ? {} : { timings: overrides.timings }),
        },
        { ...realDeps((size) => randomBytes(size)), ...overrides.deps },
      );
  }
}
