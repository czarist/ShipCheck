// `make version`: SHIPCHECK_VERSION (four parts) -> package.json and package-lock.json (three parts).
import { resolve } from 'node:path';
import { applyVersion } from '../tools/version/set-version.ts';

const full = process.argv[2] ?? process.env['SHIPCHECK_VERSION'] ?? '';
try {
  const changed = applyVersion(resolve(import.meta.dirname, '..'), full);
  console.log(
    changed.length === 0
      ? `frontend version ${full}: already up to date`
      : `frontend version ${full}: updated ${changed.join(', ')}`,
  );
} catch (error) {
  console.error(`frontend version: ${error instanceof Error ? error.message : String(error)}`);
  process.exitCode = 1;
}
