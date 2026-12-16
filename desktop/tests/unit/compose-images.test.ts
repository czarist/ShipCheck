import * as fs from 'node:fs';
import * as path from 'node:path';
import { describe, expect, it } from 'vitest';

// Regression D3c-pkg-test-image-never-built: `make release-build` failed on a clean runner with
// "pull access denied for shipcheck-desktop-test": the pkg-test service named a locally built image
// and had no build section, so Compose tried a registry. Every service whose image is a shipcheck-*
// image must build it (or never pull), and package-check/package-smoke must build before running.

const lane = path.resolve(import.meta.dirname, '../..');
const read = (name: string) => fs.readFileSync(path.join(lane, name), 'utf8');

interface Service {
  file: string;
  name: string;
  image?: string;
  hasBuild: boolean;
  pullPolicy?: string;
}

const services = (file: string): Service[] => {
  const out: Service[] = [];
  let current: Service | undefined;
  let inServices = false;
  for (const line of read(file).split('\n')) {
    if (/^services:/.test(line)) inServices = true;
    else if (/^\S/.test(line)) inServices = false;
    if (!inServices) continue;
    const head = /^ {2}([A-Za-z0-9_-]+):\s*$/.exec(line);
    if (head) {
      current = { file, name: head[1], hasBuild: false };
      out.push(current);
      continue;
    }
    if (!current) continue;
    const image = /^ {4}image:\s*(\S+)/.exec(line);
    if (image) current.image = image[1];
    if (/^ {4}build:/.test(line)) current.hasBuild = true;
    const policy = /^ {4}pull_policy:\s*(\S+)/.exec(line);
    if (policy) current.pullPolicy = policy[1];
  }
  return out;
};

const composeFiles = fs.readdirSync(lane).filter((f) => /^docker-compose.*\.yml$/.test(f));
const all = composeFiles.flatMap(services);

describe('D3c regression: pkg-test image never built on a clean runner', () => {
  it('finds the services it checks', () => {
    expect(all.map((s) => s.name)).toEqual(expect.arrayContaining(['desktop-test', 'pkg-test', 'pkg-build', 'pkg-stage']));
  });

  it('every service using a shipcheck-* image builds it or never pulls it', () => {
    const local = all.filter((s) => s.image?.startsWith('shipcheck-'));
    expect(local.length).toBeGreaterThan(0);
    for (const s of local) {
      const ok = s.hasBuild || s.pullPolicy === 'never' || s.pullPolicy === 'build';
      expect(ok, `${s.file}: service ${s.name} uses ${s.image} without build or a non-pulling pull_policy`).toBe(true);
    }
  });

  it('package-check and package-smoke build the test image before running', () => {
    const makefile = read('Makefile');
    expect(makefile).toMatch(/^package-test-image:\n\t@\$\(PKG\) build pkg-test$/m);
    expect(makefile).toMatch(/^package-check: package-test-image$/m);
    expect(makefile).toMatch(/^package-smoke: package-test-image$/m);
  });
});
