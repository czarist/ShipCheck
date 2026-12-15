// Regression: "a failed restart that fails again with the same code never reached the page".
//
// The preload drops a status equal to the one before it (docs/desktop.md 4.1), so a retry that
// failed the same way as the attempt before produced no event at all: the retry button looked dead.
// Found in the D1 review; fixed in D2 by emitting `starting` at the start of every restart.
// The unit-level twins are in tests/unit/supervisor.test.ts and tests/unit/backend-managed.test.ts.
import { expect, test, type Page } from '@playwright/test';
import { FIXTURE_RENDERER, launch, launchProduction, type Running } from '../support/launch';
import { FakeWorkspace } from '../support/process-fixtures';

let running: Running | undefined;
let fake: FakeWorkspace | undefined;

test.afterEach(async () => {
  await running?.close();
  running = undefined;
  fake?.dispose();
  fake = undefined;
});

const states = (page: Page) => page.evaluate(() => window.__fixture?.statuses.map((status) => status.state) ?? []);
const waitForLast = (page: Page, state: string) =>
  page.waitForFunction((wanted) => window.__fixture?.statuses.at(-1)?.state === wanted, state, { timeout: 30_000 });

test('a failed restart that fails again with the same code never reached the page: no backend mode configured', async () => {
  // Given the production entry with no backend mode: failed / backend.not_found
  running = await launchProduction();
  const page = await running.window();
  await waitForLast(page, 'failed');
  expect(await states(page)).toEqual(['failed']);

  // When the user presses the retry button and the restart fails the same way
  await page.evaluate(() => window.shipcheckDesktop?.restartBackend());

  // Then the page heard the restart begin and fail again
  await expect.poll(() => states(page)).toEqual(['failed', 'starting', 'failed']);
  const last = await page.evaluate(() => window.__fixture?.statuses.at(-1));
  expect(last).toEqual({ state: 'failed', code: 'backend.not_found', params: {} });
});

test('a failed restart that fails again with the same code never reached the page: a real backend that exits 78 twice', async () => {
  // Given a backend that exits 78 on its first two spawns (no retry and no port change, so no reload)
  fake = FakeWorkspace.create({ failFirstSpawns: 2, failExitCode: 78 });
  running = await launch({
    supervisor: 'real',
    packaged: false,
    renderer: 'none',
    env: { ...fake.devEnv(), SHIPCHECK_DESKTOP_RENDERER_DIR: FIXTURE_RENDERER },
  });
  const page = await running.window();
  await waitForLast(page, 'failed');
  expect((await states(page)).at(-1)).toBe('failed');
  expect(fake.spawns()).toBe(1);

  // When the user presses the retry button and the second spawn fails the same way
  await page.evaluate(() => window.shipcheckDesktop?.restartBackend());

  // Then `starting` and the second `failed` both reached the page
  await expect.poll(async () => (await states(page)).slice(-3)).toEqual(['failed', 'starting', 'failed']);
  expect(fake.spawns()).toBe(2);
  expect(await page.evaluate(() => window.__fixture?.statuses.at(-1))).toEqual({
    state: 'failed',
    code: 'backend.config_invalid',
    params: {},
  });

  // And a third press, now that the backend starts, ends in ready
  await page.evaluate(() => window.shipcheckDesktop?.restartBackend());
  await waitForLast(page, 'ready');
  expect((await states(page)).slice(-3)).toEqual(['failed', 'starting', 'ready']);
});
