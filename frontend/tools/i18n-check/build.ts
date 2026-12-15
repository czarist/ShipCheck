// I18N-09 (docs/i18n.md): every built `locales/*.json` is byte-identical to its source and nothing else is
// in `locales/`. The desktop shell reads these files from the build root, so a changed byte is a contract break.
import { existsSync, readFileSync, readdirSync } from 'node:fs';
import { join } from 'node:path';
import type { Problem } from './rules.ts';

const problem = (key: string, message: string): Problem => ({
  rule: 'I18N-09',
  locale: '-',
  key,
  message,
});

export function checkBuildLocales(sourceDir: string, builtDir: string): Problem[] {
  if (!existsSync(builtDir))
    return [problem(builtDir, 'the build has no locales folder; run the production build first')];
  const out: Problem[] = [];
  const manifest = JSON.parse(readFileSync(join(sourceDir, 'index.json'), 'utf8')) as {
    locales: { tag: string }[];
  };
  const expected = ['index.json', ...manifest.locales.map((entry) => `${entry.tag}.json`)].sort();
  const built = readdirSync(builtDir).sort();
  for (const name of expected) {
    if (!built.includes(name)) out.push(problem(name, 'locale file missing from the build'));
    else if (!readFileSync(join(sourceDir, name)).equals(readFileSync(join(builtDir, name)))) {
      out.push(
        problem(
          name,
          'built file differs from frontend/src/locales (it must be copied byte for byte)',
        ),
      );
    }
  }
  for (const name of built)
    if (!expected.includes(name))
      out.push(problem(name, 'unexpected file in the build locales folder'));
  return out;
}
