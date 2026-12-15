// Bundles the main process and the preload with esbuild (run inside the Docker image only).
//
//   node scripts/build.mjs          dist/main.js and dist/preload.js (what the app ships)
//   node scripts/build.mjs --test   dist-test/*.cjs (test harness and probe preloads, never shipped)
//
// The preload must be one self-contained file: a sandboxed preload cannot require local files,
// so everything but `electron` is bundled into it.
import { build } from 'esbuild';

const common = {
  bundle: true,
  platform: 'node',
  format: 'cjs',
  target: 'node24',
  external: ['electron'],
  legalComments: 'none',
  logLevel: 'info',
};

if (process.argv.includes('--test')) {
  await build({
    ...common,
    entryPoints: {
      harness: 'tests/harness/main.ts',
      'probe-preload': 'tests/harness/probe-preload.ts',
      'raw-ipc-preload': 'tests/harness/raw-ipc-preload.ts',
    },
    outdir: 'dist-test',
    outExtension: { '.js': '.cjs' },
  });
} else {
  await build({
    ...common,
    entryPoints: { main: 'src/main/index.ts', preload: 'src/preload/index.ts' },
    outdir: 'dist',
  });
}
