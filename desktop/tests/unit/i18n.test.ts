import * as fs from 'node:fs';
import * as os from 'node:os';
import * as path from 'node:path';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { flatten, format, missingKeys, translate } from '../../src/main/i18n/catalog';
import { loadFatalText } from '../../src/main/i18n/bootstrap';
import { FATAL_KEYS, FATAL_REASON_KEYS, KEYS, REFERENCED_KEYS } from '../../src/main/i18n/keys';
import { Localizer, RendererUnusableError } from '../../src/main/i18n/localizer';
import { ManifestError, parseManifest, resolveTag } from '../../src/main/i18n/tags';
import { createLogger } from '../../src/main/log/logger';
import { plain, readDoc, section, tableRows } from '../support/docs';

const FIXTURE = path.resolve('tests/fixtures/renderer');
const BOOTSTRAP_APP_PATH = path.resolve('.');

const manifest = parseManifest({
  version: 1,
  locales: [
    { tag: 'en', name: 'English', dir: 'ltr' },
    { tag: 'pt-BR', name: 'Português (Brasil)', dir: 'ltr' },
  ],
});

const warnings: string[] = [];
const quietLogger = createLogger({ sink: { append: (text) => void warnings.push(text) } });

let tmp: string;
beforeEach(() => {
  tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'shipcheck-i18n-'));
  warnings.length = 0;
});
afterEach(() => {
  fs.rmSync(tmp, { recursive: true, force: true });
});

function copyFixture(): string {
  const target = path.join(tmp, 'renderer');
  fs.cpSync(FIXTURE, target, { recursive: true });
  return target;
}

describe('resolving a tag (docs/i18n.md)', () => {
  it.each([
    ['en', 'en'],
    ['pt-BR', 'pt-BR'],
    ['PT-br', 'pt-BR'], // case-insensitive exact match, manifest spelling
    ['pt-PT', 'pt-BR'], // same primary language
    ['pt', 'pt-BR'],
    ['en-GB', 'en'], // dropping subtags
    ['fr', 'en'],
    ['zh-Hant-TW', 'en'],
  ])('%s resolves to %s', (input, expected) => {
    expect(resolveTag(input, manifest)).toBe(expected);
  });

  it('prefers the longest match, then the first entry of the same language in manifest order', () => {
    const wide = parseManifest({
      version: 1,
      locales: [
        { tag: 'en', name: 'English' },
        { tag: 'pt-BR', name: 'Português (Brasil)' },
        { tag: 'pt-PT', name: 'Português (Portugal)' },
        { tag: 'zh-Hant', name: 'Chinese' },
      ],
    });
    expect(resolveTag('pt-PT', wide)).toBe('pt-PT');
    expect(resolveTag('pt-AO', wide)).toBe('pt-BR');
    expect(resolveTag('zh-Hant-TW', wide)).toBe('zh-Hant');
  });
});

describe('resolving a Chinese tag by script (docs/i18n.md 0.5.0 step 2)', () => {
  const shipped = parseManifest({
    version: 1,
    locales: ['en', 'es', 'ja', 'ko', 'pt-BR', 'zh-CN', 'zh-TW'].map((tag) => ({ tag, name: tag })),
  });
  const only = (tags: string[]) =>
    parseManifest({ version: 1, locales: tags.map((tag) => ({ tag, name: tag })) });

  it.each([
    ['zh-Hant', 'zh-TW'],
    ['zh-HK', 'zh-TW'],
    ['zh-MO', 'zh-TW'],
    ['zh-Hant-TW', 'zh-TW'],
    ['zh-Hant-HK', 'zh-TW'],
    ['zh-Hant-CN', 'zh-TW'], // explicit script wins over the region
    ['zh-Hans', 'zh-CN'],
    ['zh-SG', 'zh-CN'],
    ['zh-MY', 'zh-CN'],
    ['zh-Hans-CN', 'zh-CN'],
    ['zh-Hans-TW', 'zh-CN'],
    ['zh', 'zh-CN'],
    ['zh-XX', 'zh-CN'],
    ['ZH-hant', 'zh-TW'], // mixed case
    ['zh-hk', 'zh-TW'],
    ['ZH-tw', 'zh-TW'],
    ['zh-CN', 'zh-CN'],
    ['zh-TW', 'zh-TW'],
  ])('%s resolves to %s', (input, expected) => {
    expect(resolveTag(input, shipped)).toBe(expected);
  });

  it('falls through to truncation and the same language when no entry has the script', () => {
    expect(resolveTag('zh-Hant', only(['en', 'zh-CN']))).toBe('zh-CN');
    expect(resolveTag('zh-Hans', only(['en', 'zh-TW']))).toBe('zh-TW');
    expect(resolveTag('zh-Hant-TW', only(['en', 'zh']))).toBe('zh');
  });

  it('derives the script of each manifest entry and takes the first in manifest order', () => {
    expect(resolveTag('zh-HK', only(['en', 'zh-Hant', 'zh-TW']))).toBe('zh-Hant');
    expect(resolveTag('zh-Hant-HK', only(['en', 'zh-TW', 'zh-Hant']))).toBe('zh-TW');
    expect(resolveTag('zh-Hant', only(['en', 'zh-TW', 'zh-Hant']))).toBe('zh-Hant'); // exact first
    expect(resolveTag('zh-SG', only(['en', 'zh-TW', 'zh-Hans', 'zh-CN']))).toBe('zh-Hans');
  });

  it('keeps the other languages unchanged', () => {
    for (const [input, expected] of [
      ['pt-PT', 'pt-BR'],
      ['pt', 'pt-BR'],
      ['en-GB', 'en'],
      ['es-MX', 'es'],
      ['ja-JP', 'ja'],
      ['fr', 'en'],
      ['zhx', 'en'],
    ]) {
      expect(resolveTag(input as string, shipped)).toBe(expected);
    }
  });
});

describe('the locale manifest', () => {
  const entries = [{ tag: 'en', name: 'English' }];

  it('accepts the documented shape', () => {
    expect(manifest.locales.map((entry) => entry.tag)).toEqual(['en', 'pt-BR']);
    expect(manifest.locales[0]?.dir).toBe('ltr');
    expect(parseManifest({ version: 1, locales: entries }).locales[0]?.dir).toBe('ltr');
  });

  it.each([
    ['not an object', null],
    ['a string', 'x'],
    ['an unsupported version', { version: 2, locales: entries }],
    ['no version', { locales: entries }],
    ['no locales', { version: 1 }],
    ['an empty list', { version: 1, locales: [] }],
    ['a tag with an underscore', { version: 1, locales: [{ tag: 'pt_BR', name: 'x' }, ...entries] }],
    ['a tag that tries to leave the folder', { version: 1, locales: [{ tag: '../en', name: 'x' }] }],
    ['an entry without a name', { version: 1, locales: [{ tag: 'en' }] }],
    ['an entry that is not an object', { version: 1, locales: [null] }],
    ['no en entry', { version: 1, locales: [{ tag: 'pt-BR', name: 'Português' }] }],
  ])('rejects %s', (_label, json) => {
    expect(() => parseManifest(json)).toThrow(ManifestError);
  });
});

describe('catalogs', () => {
  it('flattens nested JSON and keeps only string leaves', () => {
    const flat = flatten({ a: { b: 'x', c: { d: 'y' } }, e: 'z', n: 1, nul: null });
    expect([...flat.entries()]).toEqual([
      ['a.b', 'x'],
      ['a.c.d', 'y'],
      ['e', 'z'],
    ]);
    expect(flatten(null).size).toBe(0);
  });

  it('fills {name} arguments and refuses a missing one', () => {
    expect(format('ShipCheck {version}', { version: '0.1.0.0' })).toBe('ShipCheck 0.1.0.0');
    expect(format('{a} and {b}', { a: 1, b: 'two' })).toBe('1 and two');
    expect(format('no arguments')).toBe('no arguments');
    expect(() => format('ShipCheck {version}', {}, 'dialog.about.message')).toThrow(/version/);
  });

  it('looks in the active catalog, then en, and throws for a missing key', () => {
    const en = new Map([['a', 'English a'], ['b', 'English b']]);
    const pt = new Map([['a', 'Português a']]);
    expect(translate(pt, en, 'a')).toBe('Português a');
    expect(translate(pt, en, 'b')).toBe('English b');
    expect(() => translate(pt, en, 'c')).toThrow(/missing locale key: c/);
  });

  it('lists the keys a catalog lacks', () => {
    expect(missingKeys(new Map([['a', '1']]), ['a', 'b', 'c'])).toEqual(['b', 'c']);
  });
});

describe('Localizer on the fixture build', () => {
  it('loads the manifest and en.json and starts in en', () => {
    const localizer = Localizer.load(FIXTURE, quietLogger);
    expect(localizer.tag).toBe('en');
    expect(localizer.locales.map((entry) => entry.name)).toEqual(['English', 'Português (Brasil)']);
    expect(localizer.t(KEYS.fileQuit)).toBe('&Quit');
    expect(localizer.t(KEYS.aboutMessage, { version: '0.1.0.0' })).toBe('ShipCheck 0.1.0.0');
  });

  it('switches language with the i18n resolution rule', () => {
    const localizer = Localizer.load(FIXTURE, quietLogger);
    expect(localizer.setLanguage('pt-BR')).toBe('pt-BR');
    expect(localizer.t(KEYS.fileQuit)).toBe('&Sair');
    expect(localizer.setLanguage('pt-PT')).toBe('pt-BR');
    expect(localizer.setLanguage('fr')).toBe('en');
    expect(localizer.t(KEYS.fileQuit)).toBe('&Quit');
  });

  it('keeps the text in en and logs when a non-en file cannot be read', () => {
    const renderer = copyFixture();
    fs.rmSync(path.join(renderer, 'locales', 'pt-BR.json'));
    const localizer = Localizer.load(renderer, quietLogger);
    expect(localizer.setLanguage('pt-BR')).toBe('pt-BR');
    expect(localizer.tag).toBe('pt-BR');
    expect(localizer.t(KEYS.fileQuit)).toBe('&Quit');
    expect(warnings.join('')).toContain('locale file unreadable');
  });

  it('falls back to en for a key that only en has', () => {
    const renderer = copyFixture();
    const file = path.join(renderer, 'locales', 'pt-BR.json');
    const catalog = JSON.parse(fs.readFileSync(file, 'utf8')) as { menu: { file: Record<string, string> } };
    delete catalog.menu.file['quit'];
    fs.writeFileSync(file, JSON.stringify(catalog));
    const localizer = Localizer.load(renderer, quietLogger);
    localizer.setLanguage('pt-BR');
    expect(localizer.t(KEYS.fileQuit)).toBe('&Quit');
    expect(localizer.t(KEYS.fileTitle)).toBe('&Arquivo');
  });

  it.each([
    ['index.json is missing', (renderer: string) => fs.rmSync(path.join(renderer, 'locales', 'index.json'))],
    [
      'index.json is not JSON',
      (renderer: string) => fs.writeFileSync(path.join(renderer, 'locales', 'index.json'), '{'),
    ],
    [
      'the manifest version is not 1',
      (renderer: string) =>
        fs.writeFileSync(
          path.join(renderer, 'locales', 'index.json'),
          JSON.stringify({ version: 2, locales: [{ tag: 'en', name: 'English' }] }),
        ),
    ],
    ['en.json is missing', (renderer: string) => fs.rmSync(path.join(renderer, 'locales', 'en.json'))],
    [
      'en.json lacks a key that main references',
      (renderer: string) =>
        fs.writeFileSync(path.join(renderer, 'locales', 'en.json'), JSON.stringify({ menu: {} })),
    ],
  ])('is a RendererUnusableError when %s', (_label, damage) => {
    const renderer = copyFixture();
    damage(renderer);
    expect(() => Localizer.load(renderer, quietLogger)).toThrow(RendererUnusableError);
  });

  it('is a RendererUnusableError when the build folder does not exist', () => {
    expect(() => Localizer.load(path.join(tmp, 'nothing-here'), quietLogger)).toThrow(RendererUnusableError);
  });
});

describe('keys: code, contract and fixture agree', () => {
  const i18nDoc = readDoc('i18n.md');
  const suppliedHeading = '### Keys supplied to the desktop';
  const supplied = tableRows(section(i18nDoc, suppliedHeading));

  // The first table of the section: menus and About dialog (the others are backend status, start screen).
  const menuAndAbout = new Map<string, { en: string; ptBR: string; args: string }>();
  for (const cells of supplied) {
    const key = plain(cells[0] ?? '');
    if (/^(menu|dialog)\./.test(key)) {
      menuAndAbout.set(key, { en: plain(cells[2] ?? ''), ptBR: plain(cells[3] ?? ''), args: plain(cells[1] ?? '') });
    }
  }

  it('reads 27 menu and dialog keys from "Keys supplied to the desktop" (22 and the five pickers)', () => {
    expect(menuAndAbout.size).toBe(27);
    expect([...menuAndAbout.keys()].filter((key) => key.startsWith('dialog.pick_')).sort()).toEqual([
      'dialog.pick_file.filter_zip',
      'dialog.pick_file.select',
      'dialog.pick_file.title',
      'dialog.pick_folder.select',
      'dialog.pick_folder.title',
    ]);
  });

  it('keeps the labels of the picker buttons free of "_" and "&" (a GTK mnemonic), in both languages', () => {
    for (const key of ['dialog.pick_folder.select', 'dialog.pick_file.select']) {
      const row = menuAndAbout.get(key);
      expect(row?.en, key).not.toMatch(/[_&]/);
      expect(row?.ptBR, key).not.toMatch(/[_&]/);
    }
  });

  it('uses exactly the keys of the contract list, with no duplicates', () => {
    expect([...REFERENCED_KEYS].sort()).toEqual([...menuAndAbout.keys()].sort());
    expect(new Set(REFERENCED_KEYS).size).toBe(REFERENCED_KEYS.length);
  });

  it('has the contract text and arguments in the fixture locale files', () => {
    const en = flatten(JSON.parse(fs.readFileSync(path.join(FIXTURE, 'locales', 'en.json'), 'utf8')));
    const pt = flatten(JSON.parse(fs.readFileSync(path.join(FIXTURE, 'locales', 'pt-BR.json'), 'utf8')));
    expect([...en.keys()].sort()).toEqual([...menuAndAbout.keys()].sort());
    expect([...pt.keys()].sort()).toEqual([...menuAndAbout.keys()].sort());
    for (const [key, expected] of menuAndAbout) {
      expect(en.get(key), `en ${key}`).toBe(expected.en);
      expect(pt.get(key), `pt-BR ${key}`).toBe(expected.ptBR);
    }
    expect(menuAndAbout.get('dialog.about.message')?.args).toBe('version (full four-part version, string)');
  });

  it('references every key from code (no unused menu or dialog key)', () => {
    const sources = ['menu.ts', 'dialogs.ts', 'picker.ts', 'app.ts']
      .map((file) => fs.readFileSync(path.join('src', 'main', file), 'utf8'))
      .join('\n');
    for (const name of Object.keys(KEYS)) {
      expect(sources, `KEYS.${name} is never used`).toMatch(new RegExp(`KEYS\\.${name}\\b`));
    }
  });
});

describe('the bootstrap catalogue (Appendix A.3 of docs/desktop.md)', () => {
  const read = (tag: string) =>
    JSON.parse(fs.readFileSync(path.join('locales', `${tag}.json`), 'utf8')) as unknown;

  const TAGS = ['en', 'es', 'ja', 'ko', 'pt-BR', 'zh-CN', 'zh-TW'];

  it('has only the seven files of the shipped languages', () => {
    expect(fs.readdirSync('locales').sort()).toEqual(TAGS.map((tag) => `${tag}.json`));
  });

  it.each(TAGS)('has exactly the five dialog.fatal keys in %s, and a non-empty text for each', (tag) => {
    const catalog = flatten(read(tag));
    expect([...catalog.keys()].sort()).toEqual(Object.values(FATAL_KEYS).sort());
    for (const [key, value] of catalog) expect(value.trim(), `${tag}: ${key}`).not.toBe('');
  });

  it.each(TAGS.filter((tag) => tag !== 'en'))('%s is translated, not a copy of en', (tag) => {
    const en = flatten(read('en'));
    for (const [key, value] of flatten(read(tag))) expect(value, `${tag}: ${key}`).not.toBe(en.get(key));
  });

  it('has the texts of the contract table', () => {
    const rows = tableRows(section(readDoc('desktop.md'), '### A.3 Bootstrap catalogue (desktop-owned, normative here)'));
    expect(rows).toHaveLength(5);
    const en = flatten(read('en'));
    const pt = flatten(read('pt-BR'));
    for (const cells of rows) {
      const key = plain(cells[0] ?? '');
      expect(en.get(key), `en ${key}`).toBe(plain(cells[1] ?? ''));
      expect(pt.get(key), `pt-BR ${key}`).toBe(plain(cells[2] ?? ''));
    }
  });

  it('is in the canonical file format of docs/i18n.md (LF, two spaces, sorted keys, final newline)', () => {
    for (const tag of TAGS) {
      const text = fs.readFileSync(path.join('locales', `${tag}.json`), 'utf8');
      expect(text.startsWith('﻿')).toBe(false);
      expect(text).not.toContain('\r');
      expect(text.endsWith('\n')).toBe(true);
      const sortKeys = (value: unknown): unknown =>
        typeof value === 'object' && value !== null
          ? Object.fromEntries(
              Object.entries(value)
                .sort(([a], [b]) => (a < b ? -1 : a > b ? 1 : 0))
                .map(([key, item]) => [key, sortKeys(item)]),
            )
          : value;
      expect(text).toBe(`${JSON.stringify(sortKeys(JSON.parse(text)), null, 2)}\n`);
    }
  });

  it('every dialog.fatal key referenced in code exists in every file', () => {
    for (const key of [...Object.values(FATAL_KEYS), ...Object.values(FATAL_REASON_KEYS)]) {
      for (const tag of TAGS) expect(flatten(read(tag)).has(key), `${tag} ${key}`).toBe(true);
    }
  });

  it.each([['ja', '閉じる'], ['zh-TW', '關閉'], ['zh-CN', '关闭'], ['ko', '닫기'], ['es', 'Cerrar']])(
    'loads the fatal text of %s',
    (tag, close) => {
      expect(loadFatalText(BOOTSTRAP_APP_PATH, tag, 'unexpected')?.close).toBe(close);
    },
  );

  it('loads the fatal text of the exact tag, else en, else nothing', () => {
    expect(loadFatalText(BOOTSTRAP_APP_PATH, 'pt-BR', 'renderer_crashed')).toEqual({
      title: 'O ShipCheck não pode continuar',
      message: 'A janela continua falhando. Reinicie o ShipCheck. Se persistir, abra a pasta de logs pelo menu Ajuda.',
      close: 'Fechar',
    });
    expect(loadFatalText(BOOTSTRAP_APP_PATH, 'en', 'renderer_missing')?.message).toBe(
      'The application files are missing or damaged. Reinstall ShipCheck.',
    );
    // No nearest-language search: a tag without its own file gets en.
    expect(loadFatalText(BOOTSTRAP_APP_PATH, 'pt-PT', 'unexpected')?.close).toBe('Close');
    expect(loadFatalText(BOOTSTRAP_APP_PATH, '../x', 'unexpected')?.close).toBe('Close');
    expect(loadFatalText(tmp, 'en', 'unexpected')).toBeUndefined();
  });

  it('falls back to en when the tag file lacks a key', () => {
    fs.mkdirSync(path.join(tmp, 'locales'));
    fs.copyFileSync(path.join('locales', 'en.json'), path.join(tmp, 'locales', 'en.json'));
    fs.writeFileSync(path.join(tmp, 'locales', 'pt-BR.json'), JSON.stringify({ dialog: { fatal: { title: 'só o título' } } }));
    expect(loadFatalText(tmp, 'pt-BR', 'unexpected')?.title).toBe('ShipCheck cannot continue');
  });
});
