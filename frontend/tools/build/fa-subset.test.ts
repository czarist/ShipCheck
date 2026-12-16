// F5: the Font Awesome stylesheet of the build is the pinned package's, without the rules of icons that no source
// uses (docs/testing.md, F5). The committed `src/fa-subset.css` must be what the sources need.
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';
import { SUBSET, generate, namesUsedIn, subsetOf } from '../../scripts/fa-subset.ts';

describe('F5 Font Awesome subset', () => {
  it('is up to date with the icons the application sources name', () => {
    expect(readFileSync(SUBSET, 'utf8')).toBe(generate());
  });

  it('has the rule of every icon the sources use, and keeps the spin animation and the solid base', () => {
    const css = readFileSync(SUBSET, 'utf8');
    const icons = [...namesUsedIn(join(import.meta.dirname, '../../src/app'))].filter(
      (name) => !['spin'].includes(name),
    );
    expect(icons.length).toBeGreaterThan(20);
    for (const icon of icons) expect(css, `fa-${icon}`).toContain(`.fa-${icon} {`);
    expect(css).toContain('@keyframes fa-spin');
    expect(css).toContain('.fas');
  });

  it('is much smaller than the whole stylesheet', () => {
    expect(readFileSync(SUBSET, 'utf8').length).toBeLessThan(35_000);
  });

  it('drops only the rules of icons that are not used', () => {
    const css =
      '/* head */\n\n.fa-a {\n  --fa: "\\f001";\n}\n\n.fa-b {\n  --fa: "\\f002";\n}\n\n.fa-spin {\n  animation: x;\n}\n';
    expect(subsetOf(css, new Set(['a']))).toBe(
      '/* head */\n\n.fa-a {\n  --fa: "\\f001";\n}\n\n.fa-spin {\n  animation: x;\n}\n',
    );
  });
});
