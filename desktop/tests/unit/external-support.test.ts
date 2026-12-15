import { spawn, type ChildProcess } from 'node:child_process';
import * as fs from 'node:fs';
import * as os from 'node:os';
import * as path from 'node:path';
import { afterEach, describe, expect, it } from 'vitest';
import {
  CHECK_BACKEND_START_MS,
  CHECK_CLOSE_MS,
  CHECK_KILL_MS,
  CHECK_LAUNCH_MS,
  CHECK_PAGE_MS,
  CHECK_READY_MS,
  CHECK_TEST_TIMEOUT_MS,
  CHECK_WORST_CASE_MS,
  assertNoElectronLeft,
  checkEnv,
  disposeChecks,
  trackRun,
  type StartedBackend,
} from '../support/external-run';
import {
  MISSING_BUILD_FAILURE,
  MISSING_BUILD_SKIP,
  REQUIRE_FRONTEND_BUILD,
  frontendBuildGate,
} from '../support/frontend-gate';
import { killProcessesWith, processesWith, waitFor } from '../support/process-fixtures';

// The support code of the D2b specs (tests/support/external-run.ts, frontend-gate.ts): what keeps a
// stuck or failed run from leaving the script, Electron or a folder behind, and a missing frontend
// build from being skipped when it is required.

const lane = (...parts: string[]) => path.resolve(import.meta.dirname, '../..', ...parts);
const read = (...parts: string[]) => fs.readFileSync(lane(...parts), 'utf8');

/** A node process that lives until killed (or `lifeMs`), with `needle` in its command line. */
function sleeper(needle: string, lifeMs = 0): ChildProcess {
  const script = lifeMs > 0 ? `setTimeout(() => process.exit(0), ${lifeMs})` : 'setInterval(() => {}, 1000)';
  return spawn(process.execPath, ['-e', script, needle], { stdio: 'ignore' });
}

const exited = (child: ChildProcess) => child.exitCode !== null || child.signalCode !== null;
const unique = () => `shipcheck-support-${process.pid}-${Math.random().toString(36).slice(2)}`;

const spawned: ChildProcess[] = [];
const folders: string[] = [];
afterEach(async () => {
  await disposeChecks();
  for (const child of spawned.splice(0)) child.kill('SIGKILL');
  for (const folder of folders.splice(0)) fs.rmSync(folder, { recursive: true, force: true });
});

function folder(): string {
  const made = fs.mkdtempSync(path.join(os.tmpdir(), `${unique()}-`));
  folders.push(made);
  return made;
}

describe('frontendBuildGate: a missing build is skipped only while it is optional', () => {
  it.each([
    [{}, true, 'run'],
    [{ [REQUIRE_FRONTEND_BUILD]: '1' }, true, 'run'],
    [{}, false, 'skip'],
    [{ [REQUIRE_FRONTEND_BUILD]: '0' }, false, 'skip'],
    [{ [REQUIRE_FRONTEND_BUILD]: '' }, false, 'skip'],
    [{ [REQUIRE_FRONTEND_BUILD]: '1' }, false, 'fail'],
  ] as const)('env %j, build present %s -> %s', (env, built, gate) => {
    expect(frontendBuildGate(env, built)).toBe(gate);
  });

  it('says what to do in both messages', () => {
    expect(MISSING_BUILD_FAILURE).toContain('make -C frontend build');
    expect(MISSING_BUILD_FAILURE).toContain(REQUIRE_FRONTEND_BUILD);
    expect(MISSING_BUILD_SKIP).toContain('make -C frontend build');
  });

  it('desktop/Makefile is what sets the variable, and no spec skips on a missing build by itself', () => {
    expect(read('Makefile')).toContain(`-e ${REQUIRE_FRONTEND_BUILD}=1`);
    for (const dir of ['functional', 'acceptance', 'regression']) {
      const folderPath = lane('tests', dir);
      if (!fs.existsSync(folderPath)) continue;
      for (const file of fs.readdirSync(folderPath).filter((name) => name.endsWith('.spec.ts'))) {
        const source = fs.readFileSync(path.join(folderPath, file), 'utf8');
        expect(source, `${dir}/${file} skips on its own instead of requireFrontendBuild()`).not.toMatch(/test\.skip\(\s*!hasFrontendBuild\(\)/);
      }
    }
  });

  it('the specs that need the build call requireFrontendBuild()', () => {
    for (const file of ['acceptance/d2b.acceptance.spec.ts', 'functional/external-run.spec.ts', 'functional/frontend-build.spec.ts']) {
      expect(read('tests', file), file).toContain('requireFrontendBuild()');
    }
  });
});

describe('the time limits of a run nest: the budgets, then the kill, then the test timeout', () => {
  it('a run inside its own budgets ends before the support code kills it, and the kill is before the test times out', () => {
    expect(CHECK_WORST_CASE_MS).toBe(CHECK_LAUNCH_MS + CHECK_READY_MS + CHECK_PAGE_MS + CHECK_CLOSE_MS);
    expect(CHECK_WORST_CASE_MS).toBeLessThan(CHECK_KILL_MS);
    expect(CHECK_BACKEND_START_MS + CHECK_KILL_MS).toBeLessThan(CHECK_TEST_TIMEOUT_MS);
    // the default of playwright.config.ts is shorter than a run may take, so the specs raise it
    expect(read('playwright.config.ts')).toMatch(/timeout: 60_000/);
    expect(CHECK_TEST_TIMEOUT_MS).toBeGreaterThan(60_000);
    for (const file of ['acceptance/d2b.acceptance.spec.ts', 'functional/external-run.spec.ts']) {
      expect(read('tests', file), file).toContain('test.describe.configure({ timeout: CHECK_TEST_TIMEOUT_MS })');
    }
  });

  it('matches the script: the close of the app waits at most CHECK_CLOSE_MS', () => {
    expect(CHECK_CLOSE_MS).toBe(10_000);
    expect(read('scripts', 'external-check.mjs')).toContain('sleep(10_000)');
  });

  it('checkEnv gives each budget twenty seconds (the launch thirty) and lets a test override them', () => {
    const backend = { url: 'http://127.0.0.1:1', token: 'tok' } as StartedBackend;
    expect(checkEnv(backend)).toEqual({
      SHIPCHECK_DESKTOP_BACKEND_URL: 'http://127.0.0.1:1',
      SHIPCHECK_SESSION_TOKEN: 'tok',
      SHIPCHECK_EXTERNAL_READY_MS: '20000',
      SHIPCHECK_EXTERNAL_PAGE_MS: '20000',
      SHIPCHECK_EXTERNAL_LAUNCH_MS: '30000',
    });
    expect(checkEnv(backend, { SHIPCHECK_EXTERNAL_READY_MS: '4000' }).SHIPCHECK_EXTERNAL_READY_MS).toBe('4000');
  });
});

describe('killProcessesWith, disposeChecks and assertNoElectronLeft', () => {
  it('killProcessesWith kills what has the needle in its command line, and an empty needle kills nothing', async () => {
    const needle = unique();
    const child = sleeper(needle);
    spawned.push(child);
    await waitFor(() => processesWith(needle).length > 0 || undefined, 'the sleeper to be listed');
    expect(killProcessesWith('')).toEqual([]);
    expect(killProcessesWith(needle)).toEqual([child.pid]);
    await waitFor(() => exited(child) || undefined, 'the sleeper to be gone');
    expect(child.signalCode).toBe('SIGKILL');
    expect(killProcessesWith(needle)).toEqual([]);
  });

  it('disposeChecks kills a tracked script that still runs, the leftovers with its folder in their command line, and removes the folder', async () => {
    const tmpDir = folder();
    const script = sleeper(tmpDir);
    const leftover = sleeper(path.join(tmpDir, 'profile')); // what Electron would leave under the run's TMPDIR
    spawned.push(script, leftover);
    trackRun(script, tmpDir);
    await waitFor(() => processesWith(tmpDir).length >= 2 || undefined, 'both processes to be listed');

    expect(await disposeChecks()).toBeGreaterThanOrEqual(2);
    await waitFor(() => (exited(script) && exited(leftover) && processesWith(tmpDir).length === 0) || undefined, 'everything to be gone');
    expect(fs.existsSync(tmpDir)).toBe(false);
    // the runs are forgotten: nothing is left to dispose
    expect(await disposeChecks()).toBe(0);
  });

  it('disposeChecks leaves a script that already ended alone, and still removes its folder', async () => {
    const tmpDir = folder();
    const script = sleeper(tmpDir, 50);
    spawned.push(script);
    trackRun(script, tmpDir);
    await waitFor(() => exited(script) || undefined, 'the script to end');
    expect(await disposeChecks()).toBe(0);
    expect(fs.existsSync(tmpDir)).toBe(false);
  });

  it('assertNoElectronLeft returns at once when nothing matches', async () => {
    await expect(assertNoElectronLeft({ tmpDir: unique() }, 1000)).resolves.toBeUndefined();
  });

  it('assertNoElectronLeft waits for a process that is about to exit', async () => {
    const needle = unique();
    spawned.push(sleeper(needle, 600));
    await waitFor(() => processesWith(needle).length > 0 || undefined, 'the process to be listed');
    await expect(assertNoElectronLeft({ tmpDir: needle }, 10_000)).resolves.toBeUndefined();
  });

  it('assertNoElectronLeft fails naming the process that stayed, and kills it so it cannot disturb the next test', async () => {
    const needle = unique();
    const child = sleeper(needle);
    spawned.push(child);
    await waitFor(() => processesWith(needle).length > 0 || undefined, 'the process to be listed');
    await expect(assertNoElectronLeft({ tmpDir: needle }, 300)).rejects.toThrow(`processes of the run were left after 300 ms (now killed): ${child.pid} `);
    await waitFor(() => exited(child) || undefined, 'the leftover to be killed');
    expect(child.signalCode).toBe('SIGKILL');
  });
});
