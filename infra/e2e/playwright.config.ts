import { defineConfig } from '@playwright/test';

// The end-to-end run of task X8 (infra/e2e/run.sh starts it under Xvfb): one Electron app for the whole file, one worker, the
// steps in order. No retries: a flaky step is a finding. The budgets are generous because the run is against a real backend.
export default defineConfig({
  testDir: 'tests',
  testMatch: ['*.spec.ts'],
  timeout: 120_000,
  expect: { timeout: 15_000 },
  fullyParallel: false,
  forbidOnly: true,
  retries: 0,
  workers: 1,
  reporter: [['list'], ['json', { outputFile: process.env.E2E_JSON_REPORT ?? 'e2e-report.json' }]],
  outputDir: 'test-results',
  globalSetup: './tests/global-setup.ts',
  globalTeardown: './tests/global-teardown.ts',
});
