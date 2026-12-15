// Unit tests of the build-time tooling (i18n check, API generator, build inspection, scripts): plain Node, no DOM.
import { defineConfig } from 'vitest/config';

export default defineConfig({
  test: {
    environment: 'node',
    include: ['tools/**/*.test.ts'],
    testTimeout: 60_000,
    coverage: {
      provider: 'v8',
      include: ['tools/**/*.ts'],
      exclude: ['tools/**/*.test.ts', 'tools/**/fixtures/**'],
      reporter: ['text-summary', 'json-summary', 'json'],
      reportsDirectory: 'coverage/tools',
    },
  },
});
