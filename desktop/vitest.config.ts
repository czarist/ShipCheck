import { defineConfig } from 'vitest/config';

// Unit tests of the main process, the preload API and the build scripts. The Electron API is
// replaced by plain fakes (src/main/electron-like.ts), so everything runs under Node.
// Coverage is measured here; `scripts/coverage-gate.mjs` applies the 80% gate to the report.
export default defineConfig({
  test: {
    include: ['tests/unit/**/*.test.ts'],
    environment: 'node',
    restoreMocks: true,
    coverage: {
      provider: 'v8',
      include: ['src/**/*.ts'],
      // Type-only files hold no executable code (docs/testing.md excludes them).
      exclude: ['src/shared/types.ts', 'src/main/electron-like.ts'],
      reporter: ['text', 'json-summary', 'lcov'],
      reportsDirectory: 'coverage',
    },
  },
});
