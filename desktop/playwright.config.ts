import { defineConfig } from '@playwright/test';

// Functional, acceptance and regression tests that drive the real Electron app under Xvfb
// (docs/testing.md layers 3, 5 and 6). Unit tests run under vitest (tests/unit).
export default defineConfig({
  testDir: 'tests',
  testMatch: ['functional/**/*.spec.ts', 'acceptance/**/*.spec.ts', 'regression/**/*.spec.ts'],
  timeout: 60_000,
  expect: { timeout: 10_000 },
  fullyParallel: false,
  forbidOnly: true,
  retries: 0,
  workers: 2,
  reporter: [['list']],
  outputDir: 'test-results',
});
