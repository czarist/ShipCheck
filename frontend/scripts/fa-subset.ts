// Font Awesome Free ships one rule for each of its ~2000 icons; the app uses a few dozen. This script writes
// `src/fa-subset.css`: `fontawesome.css` of the pinned package without the rules of the icons that no source file
// names. Everything else (sizing, spin, the base of `.fas`) stays as it is. `--check` fails when the committed file
// is not what the sources need (a new icon was used, or one went away), so the stylesheet is never stale.
import { readFileSync, readdirSync, statSync, writeFileSync } from 'node:fs';
import { join, resolve } from 'node:path';

const ROOT = resolve(import.meta.dirname, '..');
const SOURCE = join(ROOT, 'node_modules/@fortawesome/fontawesome-free/css/fontawesome.css');
export const SUBSET = join(ROOT, 'src/fa-subset.css');

const ICON_RULE = /^\.fa-([a-z0-9-]+)\s*\{\s*--fa:\s*"[^"]*";\s*\}\s*$/;

/** The `fa-*` names that the application sources (not the specs) write, whatever they are. */
export function namesUsedIn(dir: string): Set<string> {
  const names = new Set<string>();
  const walk = (current: string): void => {
    for (const entry of readdirSync(current)) {
      const path = join(current, entry);
      if (statSync(path).isDirectory()) walk(path);
      else if (/\.(html|ts)$/.test(entry) && !/\.spec\.ts$/.test(entry))
        for (const match of readFileSync(path, 'utf8').matchAll(/\bfa-[a-z0-9-]+/g))
          names.add(match[0].slice(3));
    }
  };
  walk(dir);
  return names;
}

/** `css` without the rule of every icon that is not in `used`; the other rules and the comments are untouched. */
export function subsetOf(css: string, used: ReadonlySet<string>): string {
  const blocks = css.split(/\n\n+/);
  return (
    blocks
      .filter((block) => {
        const match = ICON_RULE.exec(block.trim());
        return match === null || used.has(match[1] as string);
      })
      .join('\n\n')
      .trimEnd() + '\n'
  );
}

export function generate(): string {
  return subsetOf(readFileSync(SOURCE, 'utf8'), namesUsedIn(join(ROOT, 'src/app')));
}

if (process.argv[1] === import.meta.filename) {
  const next = generate();
  if (process.argv.includes('--check')) {
    if (readFileSync(SUBSET, 'utf8') !== next) {
      console.error('fa-subset: src/fa-subset.css is stale; run `npm run fa:generate`');
      process.exit(1);
    }
    console.log('fa-subset: src/fa-subset.css is up to date');
  } else {
    writeFileSync(SUBSET, next);
    console.log(`fa-subset: wrote src/fa-subset.css (${next.length} bytes)`);
  }
}
