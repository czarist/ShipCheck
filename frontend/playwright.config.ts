import { defineConfig, devices } from '@playwright/test';

// Browser tests of the production build (CSP, accessibility, runtime language switch). They need the
// build in dist/shipcheck/browser: `make test-frontend` builds it first.
export default defineConfig({
  testDir: 'tests/browser',
  testMatch: '**/*.pw.ts',
  fullyParallel: true,
  forbidOnly: true,
  retries: 0,
  reporter: [['list']],
  outputDir: 'test-results',
  timeout: 30_000,
  use: {
    ...devices['Desktop Chrome'],
    locale: 'en-US',
    timezoneId: 'UTC',
    colorScheme: 'dark',
    viewport: { width: 1280, height: 800 },
    trace: 'off',
  },
  projects: [
    { name: 'browser', testIgnore: '**/dev-proxy.pw.ts' },
    // Starts `ng serve` (CPU heavy): runs after the browser tests, never beside them.
    { name: 'dev-proxy', testMatch: '**/dev-proxy.pw.ts', dependencies: ['browser'] },
  ],
});
