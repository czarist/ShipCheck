import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import {
  INVENTORY_HEADER,
  type Lock,
  buildInventory,
  isSpdx,
  renderInventory,
  toSpdx,
} from './inventory.ts';

describe('isSpdx', () => {
  it.each([
    'MIT',
    'Apache-2.0',
    'BSD-3-Clause',
    'Unlicense',
    'MIT OR Apache-2.0',
    '(MIT OR CC0-1.0)',
    '(CC-BY-4.0 AND OFL-1.1 AND MIT)',
    'GPL-2.0+',
    'Apache-2.0 WITH LLVM-exception',
    '((MIT))',
  ])('accepts %s', (value) => {
    expect(isSpdx(value)).toBe(true);
  });

  it.each([
    '',
    'MIT or ISC',
    'MIT OR',
    'AND MIT',
    '(MIT',
    'MIT)',
    'MIT ISC',
    'SEE LICENSE IN LICENSE.txt',
    'MIT WITH',
    'GNU General Public License',
    '(((((((((((((((((MIT)))))))))))))))))',
    'MIT AND (OR)',
    'a'.repeat(513),
  ])('rejects %j', (value) => {
    expect(isSpdx(value)).toBe(false);
  });

  it('reads an npm license value only when it is a string expression', () => {
    expect(toSpdx(' MIT ')).toBe('MIT');
    expect(toSpdx({ type: 'MIT' })).toBeUndefined();
    expect(toSpdx(undefined)).toBeUndefined();
  });
});

describe('buildInventory', () => {
  const lock: Lock = {
    packages: {
      '': { version: '0.1.0' },
      'node_modules/@angular/core': { version: '22.3.3', license: 'MIT' },
      'node_modules/aos': { version: '2.3.4', license: 'MIT' },
      'node_modules/aos/node_modules/lodash.debounce': { version: '4.0.8', license: 'MIT' },
      'node_modules/lodash.debounce': { version: '4.0.8', license: 'MIT' },
      'node_modules/@fortawesome/fontawesome-free': {
        version: '7.3.1',
        license: '(CC-BY-4.0 AND OFL-1.1 AND MIT)',
      },
      'node_modules/vitest': { version: '5.1.2', license: 'MIT', dev: true },
      'node_modules/tailwindcss': { version: '4.3.5', license: 'MIT', dev: true },
      'node_modules/local-link': { version: '1.0.0', license: 'MIT', link: true },
      'packages/not-a-module': { version: '1.0.0', license: 'MIT' },
    },
  };

  it('lists what ships, once per name and version, sorted, with the bundled build tool and without dev tools', () => {
    const { lines, errors } = buildInventory(lock);
    expect(errors).toEqual([]);
    expect(lines).toEqual([
      '@angular/core\t22.3.3\tMIT\thttps://www.npmjs.com/package/@angular/core/v/22.3.3',
      '@fortawesome/fontawesome-free\t7.3.1\t(CC-BY-4.0 AND OFL-1.1 AND MIT)\thttps://www.npmjs.com/package/@fortawesome/fontawesome-free/v/7.3.1',
      'aos\t2.3.4\tMIT\thttps://www.npmjs.com/package/aos/v/2.3.4',
      'lodash.debounce\t4.0.8\tMIT\thttps://www.npmjs.com/package/lodash.debounce/v/4.0.8',
      'tailwindcss\t4.3.5\tMIT\thttps://www.npmjs.com/package/tailwindcss/v/4.3.5',
    ]);
  });

  it('can be told which dev packages are bundled', () => {
    expect(buildInventory(lock, []).lines.some((line) => line.startsWith('tailwindcss'))).toBe(
      false,
    );
  });

  it('reports a package whose license is not SPDX, or that has no version, or a name the format forbids', () => {
    const { lines, errors } = buildInventory({
      packages: {
        'node_modules/odd': { version: '1.0.0', license: 'SEE LICENSE IN LICENSE' },
        'node_modules/none': { version: '1.0.0' },
        'node_modules/versionless': { license: 'MIT' },
        'node_modules/we[ird': { version: '1.0.0', license: 'MIT' },
      },
    });
    expect(lines).toEqual([]);
    expect(errors).toEqual([
      'odd@1.0.0: license "SEE LICENSE IN LICENSE" is not an SPDX expression; map it in tools/licenses/inventory.ts',
      'none@1.0.0: license undefined is not an SPDX expression; map it in tools/licenses/inventory.ts',
      'versionless@?: license "MIT" is not an SPDX expression; map it in tools/licenses/inventory.ts',
      'we[ird@1.0.0: a cell has a character that infra/README.md does not allow',
    ]);
  });

  it('handles a lock without packages', () => {
    expect(buildInventory({})).toEqual({ lines: [], errors: [] });
  });
});

describe('renderInventory', () => {
  it('starts with the header and ends with a newline', () => {
    expect(renderInventory({ lines: ['a\t1\tMIT'], errors: [] })).toBe(
      `${INVENTORY_HEADER}\na\t1\tMIT\n`,
    );
    expect(renderInventory({ lines: [], errors: [] })).toBe(`${INVENTORY_HEADER}\n`);
  });
});

describe('the real lockfile', () => {
  it('has an inventory without errors, with the components that ship', () => {
    const lockfile = JSON.parse(
      readFileSync(resolve(import.meta.dirname, '../../package-lock.json'), 'utf8'),
    ) as Lock;
    const { lines, errors } = buildInventory(lockfile);
    expect(errors).toEqual([]);
    const names = lines.map((line) => line.split('\t')[0]);
    for (const name of [
      '@angular/core',
      '@fortawesome/fontawesome-free',
      'aos',
      'tailwindcss',
      'openapi-fetch',
      '@formatjs/icu-messageformat-parser',
      'rxjs',
    ]) {
      expect(names).toContain(name);
    }
    for (const name of ['vitest', '@playwright/test', 'typescript', 'axe-core', 'jsdom'])
      expect(names).not.toContain(name);
  });
});
