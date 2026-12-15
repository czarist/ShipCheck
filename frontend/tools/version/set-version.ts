// `make version` (docs/testing.md "Versioning"): the repository version has four parts (MAJOR.MINOR.PATCH.BUILD);
// npm allows three, so package.json and the root entries of package-lock.json get the first three.
import { readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';

const FULL = /^(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)$/;

/** `0.1.0.0` -> `0.1.0`; throws when the value is not four numeric parts. */
export function npmVersion(full: string): string {
  const match = FULL.exec(full.trim());
  if (!match) throw new Error(`"${full}" is not a version MAJOR.MINOR.PATCH.BUILD`);
  return `${match[1]}.${match[2]}.${match[3]}`;
}

interface Manifest {
  version?: string;
  packages?: Record<string, { version?: string }>;
}

/** Rewrites package.json and package-lock.json (same formatting as npm); returns the files that changed. */
export function applyVersion(frontendRoot: string, full: string): string[] {
  const version = npmVersion(full);
  const changed: string[] = [];
  for (const name of ['package.json', 'package-lock.json']) {
    const path = join(frontendRoot, name);
    const text = readFileSync(path, 'utf8');
    const data = JSON.parse(text) as Manifest;
    data.version = version;
    const root = data.packages?.[''];
    if (root) root.version = version;
    const updated = `${JSON.stringify(data, null, 2)}\n`;
    if (updated !== text) {
      writeFileSync(path, updated);
      changed.push(name);
    }
  }
  return changed;
}
