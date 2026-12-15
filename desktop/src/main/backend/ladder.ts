import { execFile } from 'node:child_process';
import * as path from 'node:path';
import { STOP_GRACE_MS, STOP_KILL_WAIT_MS } from '../constants';
import type { Logger } from '../log/logger';
import type { Clock } from './clock';
import type { BackendProcess } from './process';

// The stop ladder (section 6.1 of docs/desktop.md) and the process-group kill it ends with.

export interface KillDeps {
  clock: Clock;
  /** Branches on the platform; both are testable on Linux because the platform is a parameter. */
  platform: NodeJS.Platform;
  /** `process.env.SystemRoot` of Electron, used to find `taskkill.exe` on Windows. */
  systemRoot: string | undefined;
  /** Linux: `process.kill(-pid, 'SIGKILL')`. May throw (ESRCH when the group is gone). */
  killProcessGroup(pid: number): void;
  /** Windows: runs `taskkill.exe` without a shell. Rejects when it exits non-zero. */
  runTaskkill(file: string, args: string[]): Promise<void>;
  logger: Logger;
  /** How long a tree kill may take before it is given up on; default `STOP_KILL_WAIT_MS`. */
  killTimeoutMs?: number;
}

/** A real child pid: never 0, 1 or a negative number (`kill(-1)` would signal every process). */
export const isKillablePid = (pid: number): boolean => Number.isInteger(pid) && pid > 1;

export const realKillGroup = (pid: number): void => {
  if (!isKillablePid(pid)) throw new RangeError('refusing to kill the process group of an invalid pid');
  process.kill(-pid, 'SIGKILL');
};

export const realRunTaskkill = (file: string, args: string[]): Promise<void> =>
  new Promise<void>((resolve, reject) => {
    // `timeout` ends a taskkill that hangs; the caller also stops waiting for it (`killTree`).
    execFile(file, args, { windowsHide: true, timeout: STOP_KILL_WAIT_MS }, (error) =>
      error === null ? resolve() : reject(error),
    );
  });

/** `%SystemRoot%\System32\taskkill.exe` (section 6.1); the default root is the usual one. */
export function taskkillPath(systemRoot: string | undefined): string {
  return path.win32.join(systemRoot ?? 'C:\\Windows', 'System32', 'taskkill.exe');
}

/** Resolves `true` when `work` settled first, `false` when `ms` passed; a rejection is passed on. */
function settlesWithin(work: Promise<void>, clock: Clock, ms: number): Promise<boolean> {
  return new Promise<boolean>((resolve, reject) => {
    const timer = clock.setTimeout(() => resolve(false), ms);
    work.then(
      () => {
        clock.clearTimeout(timer);
        resolve(true);
      },
      (error: unknown) => {
        clock.clearTimeout(timer);
        reject(error);
      },
    );
  });
}

/**
 * Kills the child and everything it started: Linux, the whole process group (the child leads its
 * own, 2.6); Windows, the tree under the pid with `taskkill /T /F`. Best effort and bounded: a group
 * or tree that is already gone is not an error, and a `taskkill` that hangs is given up on after
 * `killTimeoutMs`, so neither a stop nor a restart can hang on it. Never signals a pid that is not
 * a real child pid.
 */
export async function killTree(pid: number, deps: KillDeps): Promise<void> {
  if (!isKillablePid(pid)) {
    deps.logger.warn('supervisor', 'not killing the process tree of an invalid pid', { pid });
    return;
  }
  try {
    if (deps.platform === 'win32') {
      const limit = deps.killTimeoutMs ?? STOP_KILL_WAIT_MS;
      const file = taskkillPath(deps.systemRoot);
      const finished = await settlesWithin(deps.runTaskkill(file, ['/PID', String(pid), '/T', '/F']), deps.clock, limit);
      if (!finished) deps.logger.warn('supervisor', 'taskkill did not finish, giving up on it', { pid, waitedMs: limit });
    } else {
      deps.killProcessGroup(pid);
    }
  } catch (error) {
    const code = (error as NodeJS.ErrnoException).code;
    if (code === 'ESRCH') return;
    deps.logger.warn('supervisor', 'killing the process tree failed', { pid, error: String(error) });
  }
}

export interface LadderDeps extends KillDeps {
  graceMs?: number;
  killWaitMs?: number;
}

export type LadderResult = 'already-exited' | 'graceful' | 'killed' | 'stuck';

/**
 * Steps 3 to 7 of section 6.1 for one child: close the stdin lifeline, `SIGTERM` on Linux, wait
 * `STOP_GRACE_MS`, then kill the tree and wait `STOP_KILL_WAIT_MS`. Runs once per child; every
 * later caller receives the same result.
 */
export function runStopLadder(child: BackendProcess, deps: LadderDeps): Promise<LadderResult> {
  child.stopping ??= ladder(child, deps);
  return child.stopping as Promise<LadderResult>;
}

async function ladder(child: BackendProcess, deps: LadderDeps): Promise<LadderResult> {
  const { logger, clock } = deps;
  if (child.exited) return 'already-exited';

  child.closeStdin();
  if (deps.platform !== 'win32') child.signal('SIGTERM');
  if (await child.waitForExit(deps.graceMs ?? STOP_GRACE_MS, clock)) {
    logger.info('supervisor', 'the backend stopped by itself', { pid: child.pid, ...exitFields(child) });
    return 'graceful';
  }

  logger.warn('supervisor', 'the backend did not stop within the grace period, killing it', { pid: child.pid });
  // The tree kill runs beside the wait, so a `taskkill` that hangs cannot stretch the ladder past
  // STOP_KILL_WAIT_MS; it never rejects and gives up on its own after the same time.
  const killWaitMs = deps.killWaitMs ?? STOP_KILL_WAIT_MS;
  if (child.pid !== undefined) void killTree(child.pid, { ...deps, killTimeoutMs: killWaitMs });
  if (await child.waitForExit(killWaitMs, clock)) {
    logger.info('supervisor', 'the backend was killed', { pid: child.pid });
    return 'killed';
  }
  logger.error('supervisor', 'the backend is still alive after the forced kill', { pid: child.pid });
  return 'stuck';
}

function exitFields(child: BackendProcess): Record<string, string | number | null> {
  const info = child.exitInfo;
  return { exitCode: info?.code ?? null, signal: info?.signal ?? null };
}
