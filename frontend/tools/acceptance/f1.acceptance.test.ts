// F1 acceptance, i18n contract side (docs/i18n.md "F1 acceptance for the desktop", items 1 and the rules of
// "The i18n check"). The list of keys is read from the contract itself, so the locale files cannot drift from it.
// Item 2 (the build copies the locale files byte for byte) runs right after the production build in
// scripts/check-build.ts; items 3 and 4 are in src/app/f1.acceptance.spec.ts and the browser acceptance test.
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import { loadInput, runChecks } from '../i18n-check/check.ts';
import { flatten } from '../i18n-check/json.ts';
import { argumentNames } from '../i18n-check/rules.ts';

const FRONTEND = resolve(import.meta.dirname, '../..');
const CONTRACT = resolve(FRONTEND, '../docs/i18n.md');
const OPENAPI = resolve(FRONTEND, '../docs/api.openapi.yaml');

interface Row {
  readonly key: string;
  readonly args: readonly string[];
  readonly en: string;
  readonly pt: string;
}

/** The rows of the tables in "Keys supplied to the desktop": `| \`key\` | \`arg\`, ... | \`en\` | \`pt-BR\` |`. */
function contractRows(markdown: string): Row[] {
  const start = markdown.indexOf('### Keys supplied to the desktop');
  const end = markdown.indexOf('### F1 acceptance for the desktop');
  if (start < 0 || end < start)
    throw new Error('docs/i18n.md has no "Keys supplied to the desktop" section');
  const unquote = (cell: string): string => cell.replace(/^`/, '').replace(/`$/, '');
  return markdown
    .slice(start, end)
    .split('\n')
    .filter((line) => /^\| `[a-z_.]+` \|/.test(line))
    .map((line) => {
      const cells = line
        .trim()
        .slice(1, -1)
        .split('|')
        .map((cell) => cell.trim());
      const [key = '', args = '', en = '', pt = ''] = cells;
      return {
        key: unquote(key),
        args: [...args.matchAll(/`([A-Za-z]+)`/g)].map((match) => match[1] as string),
        en: unquote(en),
        pt: unquote(pt),
      };
    });
}

const read = (name: string): Map<string, unknown> =>
  flatten(JSON.parse(readFileSync(resolve(FRONTEND, 'src/locales', name), 'utf8')));

describe('f1.acceptance: keys supplied to the desktop', () => {
  const rows = contractRows(readFileSync(CONTRACT, 'utf8'));
  const en = read('en.json');
  const pt = read('pt-BR.json');

  it('reads every table of the contract section: menus, About dialog, backend status, fallback, startup', () => {
    expect(rows.length).toBeGreaterThanOrEqual(44);
    const groups = new Set(rows.map((row) => row.key.split('.').slice(0, 2).join('.')));
    for (const group of [
      'menu.file',
      'menu.edit',
      'menu.view',
      'menu.help',
      'dialog.about',
      'backend.crashed',
      'fallback.backend',
      'startup.starting',
    ]) {
      expect(groups, group).toContain(group);
    }
    expect(rows.filter((row) => row.key.startsWith('backend.')).length).toBe(18);
  });

  it('lists the 27 keys the desktop references (18 menu, 4 About, 5 picker keys of 0.3.0), none with an argument', () => {
    const desktop = rows.filter(
      (row) => row.key.startsWith('menu.') || row.key.startsWith('dialog.'),
    );
    expect(desktop).toHaveLength(27);
    const pickers = desktop.filter((row) => row.key.startsWith('dialog.pick_'));
    expect(pickers.map((row) => row.key)).toEqual([
      'dialog.pick_folder.title',
      'dialog.pick_folder.select',
      'dialog.pick_file.title',
      'dialog.pick_file.select',
      'dialog.pick_file.filter_zip',
    ]);
    expect(pickers.every((row) => row.args.length === 0)).toBe(true);
    // The native button labels: no "_" and no "&" in any language (a GTK label reads "_" as a mnemonic).
    for (const row of pickers.filter((entry) => entry.key.endsWith('.select')))
      expect(`${row.en}${row.pt}`).not.toMatch(/[_&]/);
  });

  it('has every key in en and pt-BR with the listed text', () => {
    const problems: string[] = [];
    for (const row of rows) {
      if (en.get(row.key) !== row.en)
        problems.push(
          `en ${row.key}: ${JSON.stringify(en.get(row.key))} != ${JSON.stringify(row.en)}`,
        );
      if (pt.get(row.key) !== row.pt)
        problems.push(
          `pt-BR ${row.key}: ${JSON.stringify(pt.get(row.key))} != ${JSON.stringify(row.pt)}`,
        );
    }
    expect(problems).toEqual([]);
  });

  it('uses only the arguments the contract lists for each key', () => {
    const problems: string[] = [];
    for (const row of rows) {
      for (const [tag, text] of [
        ['en', row.en],
        ['pt-BR', row.pt],
      ] as const) {
        for (const name of argumentNames(text) ?? []) {
          if (!row.args.includes(name))
            problems.push(
              `${tag} ${row.key} uses {${name}}, the contract lists ${row.args.join(', ') || 'none'}`,
            );
        }
      }
    }
    expect(problems).toEqual([]);
  });

  it('passes I18N-01 to I18N-08, I18N-10 and I18N-11 (I18N-09 runs after the production build)', () => {
    const problems = runChecks(loadInput(FRONTEND, OPENAPI));
    expect(problems.map((p) => `${p.rule} [${p.locale}] ${p.key}: ${p.message}`)).toEqual([]);
  });
});
