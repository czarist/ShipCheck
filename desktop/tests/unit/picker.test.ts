import * as fs from 'node:fs';
import * as path from 'node:path';
import { beforeEach, describe, expect, it } from 'vitest';
import { PICK_PATH_MAX_CHARS } from '../../src/main/constants';
import { Localizer } from '../../src/main/i18n/localizer';
import { createLogger } from '../../src/main/log/logger';
import { createPicker, errorClass, PickError, type Picker } from '../../src/main/picker';
import { FakeDialog, FakeWindow } from '../support/fake-electron';

const FIXTURE = path.resolve('tests/fixtures/renderer');
const HOME = '/home/dev';

interface Rig {
  dialog: FakeDialog;
  window: FakeWindow;
  picker: Picker;
  lines: string[];
  state: { window: FakeWindow | undefined; quitting: boolean };
  localizer: Localizer;
}

function rig(platform: NodeJS.Platform = 'linux', home = HOME): Rig {
  const dialog = new FakeDialog();
  const window = new FakeWindow({} as never);
  const lines: string[] = [];
  const state = { window: window as FakeWindow | undefined, quitting: false };
  const logger = createLogger({ sink: { append: (line) => void lines.push(line) }, level: 'debug' });
  const localizer = Localizer.load(FIXTURE, logger);
  const picker = createPicker({
    dialog,
    getWindow: () => state.window,
    isQuitting: () => state.quitting,
    t: (key) => localizer.t(key),
    homeDir: () => home,
    platform,
    logger,
  });
  return { dialog, window, picker, lines, state, localizer };
}

let t: Rig;
beforeEach(() => {
  t = rig();
});

const selected = (...filePaths: string[]) => ({ canceled: false, filePaths });

describe('CP23: the options of the dialog, owned by main (section 8.5)', () => {
  it('pickFolder asks for one directory with the English texts and nothing else', async () => {
    await t.picker.pick('folder');
    expect(t.dialog.openDialogs).toHaveLength(1);
    expect(t.dialog.openDialogs[0]?.window).toBe(t.window);
    expect(t.dialog.openDialogs[0]?.options).toEqual({
      title: 'Choose the build folder',
      buttonLabel: 'Select folder',
      defaultPath: HOME,
      properties: ['openDirectory', 'dontAddToRecent'],
    });
  });

  it('pickFile asks for one file with exactly one zip filter and nothing else', async () => {
    await t.picker.pick('file');
    expect(t.dialog.openDialogs[0]?.options).toEqual({
      title: 'Choose the build zip file',
      buttonLabel: 'Select file',
      defaultPath: HOME,
      properties: ['openFile', 'dontAddToRecent'],
      filters: [{ name: 'Zip archives', extensions: ['zip'] }],
    });
  });

  it('never sets the options the contract forbids', async () => {
    await t.picker.pick('folder');
    await t.picker.pick('file');
    for (const { options } of t.dialog.openDialogs) {
      const record = options as unknown as Record<string, unknown>;
      for (const name of ['message', 'showHiddenFiles', 'createDirectory', 'promptToCreate', 'treatPackageAsDirectory']) {
        expect(record, name).not.toHaveProperty(name);
      }
      expect(options.properties).not.toContain('multiSelections');
      expect(Object.keys(options).sort()).toEqual(
        options.filters === undefined
          ? ['buttonLabel', 'defaultPath', 'properties', 'title']
          : ['buttonLabel', 'defaultPath', 'filters', 'properties', 'title'],
      );
    }
  });

  it('reads the text again every time, in the language of the moment (pt-BR, then back)', async () => {
    t.localizer.setLanguage('pt-BR');
    await t.picker.pick('folder');
    await t.picker.pick('file');
    t.localizer.setLanguage('en');
    await t.picker.pick('file');
    expect(t.dialog.openDialogs.map((call) => [call.options.title, call.options.buttonLabel])).toEqual([
      ['Escolher a pasta do build', 'Selecionar pasta'],
      ['Escolher o arquivo zip do build', 'Selecionar arquivo'],
      ['Choose the build zip file', 'Select file'],
    ]);
    expect(t.dialog.openDialogs[1]?.options.filters).toEqual([{ name: 'Arquivos zip', extensions: ['zip'] }]);
  });

  it('falls back to English for a language the build does not have', async () => {
    t.localizer.setLanguage('es');
    await t.picker.pick('folder');
    expect(t.dialog.openDialogs[0]?.options.title).toBe('Choose the build folder');
  });

  it('starts in the home folder, then in the folder of the last returned path', async () => {
    t.dialog.openScript.push(selected('/games/studio/build-7/game.zip'), selected('/games/other/build-9'), {
      canceled: true,
      filePaths: [],
    });
    await t.picker.pick('file');
    await t.picker.pick('folder'); // for a folder, its parent is the next start
    await t.picker.pick('file'); // a cancel does not change it
    await t.picker.pick('file');
    expect(t.dialog.openDialogs.map((call) => call.options.defaultPath)).toEqual([
      HOME,
      '/games/studio/build-7',
      '/games/other',
      '/games/other',
    ]);
  });

  it('keeps the remembered folder for failures too: a rejected result does not replace it', async () => {
    t.dialog.openScript.push(selected('/games/a/b.zip'), selected('relative/path'));
    await t.picker.pick('file');
    await expect(t.picker.pick('file')).rejects.toThrow('desktop.dialog_failed');
    await t.picker.pick('file');
    expect(t.dialog.openDialogs[2]?.options.defaultPath).toBe('/games/a');
  });

  it('uses the home folder of the moment of the first call (win32 rules on win32)', async () => {
    const w = rig('win32', 'C:\\Users\\dev');
    w.dialog.openScript.push(selected('D:\\builds\\x\\game.zip'));
    await w.picker.pick('file');
    await w.picker.pick('file');
    expect(w.dialog.openDialogs.map((call) => call.options.defaultPath)).toEqual(['C:\\Users\\dev', 'D:\\builds\\x']);
  });
});

describe('CP24: what comes back (section 8.5)', () => {
  it('resolves null for a cancelled dialog and for an empty list', async () => {
    t.dialog.openScript.push({ canceled: true, filePaths: ['/ignored'] }, { canceled: false, filePaths: [] });
    expect(await t.picker.pick('folder')).toBeNull();
    expect(await t.picker.pick('file')).toBeNull();
  });

  it('returns the chosen path exactly as given, even when it does not exist (no stat, no realpath)', async () => {
    const odd = '/nonexistent/../a b/./c//d.zip';
    t.dialog.openScript.push(selected(odd));
    expect(await t.picker.pick('file')).toBe(odd);
  });

  it(`accepts ${PICK_PATH_MAX_CHARS} characters and refuses one more`, async () => {
    const longest = `/${'a'.repeat(PICK_PATH_MAX_CHARS - 1)}`;
    t.dialog.openScript.push(selected(longest), selected(`${longest}a`));
    expect(await t.picker.pick('folder')).toBe(longest);
    await expect(t.picker.pick('folder')).rejects.toThrow('desktop.dialog_failed');
  });

  it('counts Unicode code points, not UTF-16 units, as the backend does (astral characters at the boundary)', async () => {
    const emoji = '\u{1F600}'; // one code point, two UTF-16 units
    const longest = `/${emoji.repeat(PICK_PATH_MAX_CHARS - 1)}`;
    expect(Array.from(longest)).toHaveLength(PICK_PATH_MAX_CHARS);
    expect(longest.length).toBe(2 * PICK_PATH_MAX_CHARS - 1); // more units than the limit, still accepted
    t.dialog.openScript.push(selected(longest), selected(`${longest}${emoji}`), selected(`${longest}a`));
    expect(await t.picker.pick('folder')).toBe(longest);
    await expect(t.picker.pick('folder')).rejects.toThrow('desktop.dialog_failed'); // 4097 code points
    await expect(t.picker.pick('folder')).rejects.toThrow('desktop.dialog_failed'); // 4097 (one ASCII more)
  });

  it('refuses a path far above the limit without counting it, whatever it holds', async () => {
    t.dialog.openScript.push(selected(`/${'a'.repeat(100_000)}`), selected(`/${'\u{1F600}'.repeat(50_000)}`));
    await expect(t.picker.pick('file')).rejects.toThrow('desktop.dialog_failed');
    await expect(t.picker.pick('file')).rejects.toThrow('desktop.dialog_failed');
  });

  it.each([
    ['an empty string', ''],
    ['a relative path', 'builds/game'],
    ['a dot path', './game.zip'],
    ['a NUL character', '/home/dev/a\0b'],
    ['a Windows path on posix', 'C:\\games\\build'],
  ])('refuses %s as invalid_path on posix', async (_name, value) => {
    t.dialog.openScript.push(selected(value));
    await expect(t.picker.pick('file')).rejects.toThrow('desktop.dialog_failed');
    expect(t.lines.some((line) => line.includes('WARN') && line.includes('reason=invalid_path'))).toBe(true);
  });

  it.each([
    ['not an array', { canceled: false, filePaths: '/home/dev/a' }],
    ['a number', selected(42 as never)],
    ['an object', selected({ path: '/home/dev/a' } as never)],
  ])('refuses an entry that is %s', async (_name, result) => {
    t.dialog.openScript.push(result as never);
    await expect(t.picker.pick('file')).rejects.toThrow('desktop.dialog_failed');
  });

  it('refuses more than one entry as too_many, without a path in the log', async () => {
    t.dialog.openScript.push(selected('/home/dev/one-secret-name', '/home/dev/two'));
    await expect(t.picker.pick('folder')).rejects.toThrow('desktop.dialog_failed');
    const warning = t.lines.find((line) => line.includes('WARN')) as string;
    expect(warning).toContain('reason=too_many');
    expect(t.lines.join('\n')).not.toContain('one-secret-name');
  });

  it('turns a failing dialog into dialog_error, and a malformed answer too', async () => {
    t.dialog.openScript.push(new Error('GTK says no'), (resolve) => resolve(undefined as never), { canceled: 'yes' } as never);
    for (let i = 0; i < 3; i += 1) {
      await expect(t.picker.pick('folder')).rejects.toThrow('desktop.dialog_failed');
    }
    expect(t.lines.filter((line) => line.includes('reason=dialog_error'))).toHaveLength(3);
  });

  it('logs only the class name of a dialog error, never its message (which could quote the path)', async () => {
    class GtkError extends Error {
      override name = 'GtkError';
    }
    t.dialog.openScript.push(new GtkError('cannot open /home/dev/quoted-secret-path/game.zip'));
    await expect(t.picker.pick('file')).rejects.toThrow('desktop.dialog_failed');
    const everything = t.lines.join('\n');
    expect(everything).toContain('pick dialog error kind=file error=GtkError');
    expect(everything).toContain('reason=dialog_error');
    expect(everything).not.toContain('quoted-secret-path');
    expect(everything).not.toContain('cannot open');
  });

  it.each([
    [new Error('x'), 'Error'],
    [new TypeError('x'), 'TypeError'],
    [Object.assign(new Error('x'), { name: '/home/dev/path' }), 'unknown'],
    [Object.assign(new Error('x'), { name: '' }), 'unknown'],
    ['/home/dev/a string', 'unknown'],
    [undefined, 'unknown'],
  ])('errorClass(%o) is %s', (value, expected) => {
    expect(errorClass(value)).toBe(expected);
  });

  it('is a PickError whose code is the Error message', async () => {
    t.dialog.openScript.push(selected('relative'));
    const error = await t.picker.pick('file').catch((caught: unknown) => caught);
    expect(error).toBeInstanceOf(PickError);
    expect((error as PickError).code).toBe('desktop.dialog_failed');
    expect((error as PickError).message).toBe('desktop.dialog_failed');
  });

  describe('on Windows rules', () => {
    beforeEach(() => {
      t = rig('win32', 'C:\\Users\\dev');
    });

    it.each([
      ['a drive path with a backslash', 'C:\\Games\\build'],
      ['a drive path with a slash', 'D:/Games/build'],
      ['a UNC path', '\\\\server\\share\\build'],
    ])('accepts %s', async (_name, value) => {
      t.dialog.openScript.push(selected(value));
      expect(await t.picker.pick('folder')).toBe(value);
    });

    it.each([
      ['a posix path', '/home/dev/build'],
      ['a rooted path without a drive', '\\Games\\build'],
      ['a drive-relative path', 'C:build'],
      ['a relative path', 'build\\game'],
      ['a bare UNC prefix', '\\\\'],
    ])('refuses %s', async (_name, value) => {
      t.dialog.openScript.push(selected(value));
      await expect(t.picker.pick('folder')).rejects.toThrow('desktop.dialog_failed');
    });
  });
});

describe('CP25: one dialog at a time, and shutdown (section 8.5)', () => {
  it('rejects a second call while the first is open, opens nothing for it, and allows a new one after', async () => {
    let answer: (result: { canceled: boolean; filePaths: string[] }) => void = () => undefined;
    t.dialog.openScript.push((resolve) => {
      answer = resolve;
    });
    const first = t.picker.pick('folder');
    await expect(t.picker.pick('folder')).rejects.toThrow('desktop.busy');
    await expect(t.picker.pick('file')).rejects.toThrow('desktop.busy');
    expect(t.dialog.openDialogs).toHaveLength(1);
    answer(selected('/home/dev/build'));
    expect(await first).toBe('/home/dev/build');
    await t.picker.pick('file');
    expect(t.dialog.openDialogs).toHaveLength(2);
  });

  it('frees the slot after a failure and after an error of the dialog', async () => {
    t.dialog.openScript.push(new Error('boom'), selected('a/b'));
    await expect(t.picker.pick('file')).rejects.toThrow('desktop.dialog_failed');
    await expect(t.picker.pick('file')).rejects.toThrow('desktop.dialog_failed');
    await expect(t.picker.pick('file')).resolves.toBeNull();
  });

  it('rejects desktop.not_applicable while the app is quitting, without opening anything', async () => {
    t.state.quitting = true;
    await expect(t.picker.pick('folder')).rejects.toThrow('desktop.not_applicable');
    expect(t.dialog.openDialogs).toEqual([]);
  });

  it('rejects desktop.not_applicable without a window or with a destroyed one', async () => {
    t.window.destroyed = true;
    await expect(t.picker.pick('file')).rejects.toThrow('desktop.not_applicable');
    t.state.window = undefined;
    await expect(t.picker.pick('file')).rejects.toThrow('desktop.not_applicable');
    expect(t.dialog.openDialogs).toEqual([]);
  });

  it('drops a result that arrives after the shutdown ladder started (no log, no remembered folder)', async () => {
    let answer: (result: { canceled: boolean; filePaths: string[] }) => void = () => undefined;
    t.dialog.openScript.push((resolve) => {
      answer = resolve;
    });
    const pending = t.picker.pick('folder');
    t.state.quitting = true;
    answer(selected('/home/dev/late-secret'));
    await expect(pending).rejects.toThrow('desktop.not_applicable');
    expect(t.lines.some((line) => line.includes('late-secret') || line.includes(' pick '))).toBe(false);
    t.state.quitting = false;
    await t.picker.pick('file');
    expect(t.dialog.openDialogs[1]?.options.defaultPath).toBe(HOME);
  });

  it('a dialog that never answers keeps the slot; the picker holds no timer and no hook of the ladder', async () => {
    t.dialog.openScript.push(() => undefined);
    void t.picker.pick('folder');
    await expect(t.picker.pick('file')).rejects.toThrow('desktop.busy');
  });
});

describe('CP26: nothing about the path is logged (section 8.5)', () => {
  it('writes one info line per use naming only the kind and the outcome', async () => {
    t.dialog.openScript.push(selected('/home/dev/unique-segment-4711/game.zip'), {
      canceled: true,
      filePaths: [],
    });
    await t.picker.pick('file');
    await t.picker.pick('folder');
    await t.picker.pick('folder'); // the folder it was remembered from is now the default path
    const picks = t.lines.filter((line) => / pick /.test(line));
    expect(picks).toHaveLength(3);
    expect(picks[0]).toMatch(/ INFO main pick kind=file result=selected\s*$/);
    expect(picks[1]).toMatch(/ INFO main pick kind=folder result=cancelled\s*$/);
    const everything = t.lines.join('\n');
    expect(everything).not.toContain('unique-segment-4711');
    expect(everything).not.toContain('game.zip');
  });
});

describe('the picker module touches no file system', () => {
  const source = fs.readFileSync(path.join('src', 'main', 'picker.ts'), 'utf8');

  it('statically imports nothing but the listed modules (no fs, fs/promises, child_process, ...)', () => {
    const imports = [...source.matchAll(/^import\b[^;]*?\bfrom\s+'([^']+)';$/gms)].map((match) => match[1]);
    expect(imports.sort()).toEqual(
      ['../shared/ipc', './constants', './electron-like', './i18n/keys', './log/logger', 'node:path'].sort(),
    );
  });

  it('has no require() and no dynamic import() either, so no file-system module can be reached', () => {
    expect(source).not.toMatch(/\brequire\s*\(/);
    expect(source).not.toMatch(/\bimport\s*\(/);
    expect(source).not.toMatch(/process\.binding|createRequire|module\.require/);
  });

  it('names no file-system call', () => {
    expect(source).not.toMatch(/\b(fs|readFile|readFileSync|stat|lstat|realpath|existsSync|readdir|createReadStream|access)\b/);
  });
});
