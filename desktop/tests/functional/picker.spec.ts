// CP22 to CP26 (docs/desktop.md 10.1) and section 8.5: the folder and file pickers, through the real
// preload, the real IPC and the real window. `dialog.showOpenDialog` is the recording stub of the
// harness (a real system dialog cannot be driven under Xvfb); it records the options main passed and
// answers what the test scripted.
import { expect, test, type Page } from '@playwright/test';
import * as fs from 'node:fs';
import * as path from 'node:path';
import type { OpenDialogScript } from '../harness/main';
import { exitWithin, launch, openProbe, type Running } from '../support/launch';

interface Outcome {
  ok: boolean;
  value?: string | null;
  error?: string;
}

let running: Running;
let page: Page;
let home: string;

test.beforeEach(async () => {
  running = await launch({ status: { state: 'ready' } });
  page = await running.window();
  await page.waitForFunction(() => window.shipcheckDesktop !== undefined);
  home = await running.app.evaluate(({ app }) => app.getPath('home'));
});

test.afterEach(async () => {
  await running?.close();
});

const script = (...entries: OpenDialogScript[]) =>
  running.app.evaluate((_electron, values) => {
    __shipcheck.openDialog.script.push(...values);
  }, entries);

const opened = () => running.records().filter((record) => record.kind === 'openDialog');

/** Calls a picker from the page and reports the value or the Error message. */
const pick = (method: 'pickFolder' | 'pickFile', ...args: unknown[]): Promise<Outcome> =>
  page.evaluate(
    async ({ name, extra }) => {
      try {
        const call = window.shipcheckDesktop?.[name] as (...values: unknown[]) => Promise<string | null>;
        return { ok: true, value: await call(...extra) };
      } catch (error) {
        return { ok: false, error: (error as Error).message };
      }
    },
    { name: method, extra: args },
  );

const setLanguage = (tag: string) => page.evaluate((value) => window.shipcheckDesktop?.setLanguage(value), tag);

test.describe('CP22: who may open a dialog, and what the page can say', () => {
  test('a window that is not the app window gets desktop.forbidden_sender and no dialog opens', async () => {
    await script({ canceled: false, filePaths: ['/tmp/never'] }, { canceled: false, filePaths: ['/tmp/never'] });
    const raw = await openProbe(running, 'raw-ipc-preload.cjs');
    try {
      for (const channel of ['shipcheck:pick-folder', 'shipcheck:pick-file']) {
        const answer = await raw.evaluate((name) => window.rawInvoke?.(name), channel);
        expect(answer, channel).toEqual({ ok: false, code: 'desktop.forbidden_sender' });
      }
    } finally {
      await raw.close();
    }
    expect(opened()).toEqual([]);
  });

  test('arguments from the page reach nothing: the options are main\'s own', async () => {
    await script({ canceled: true, filePaths: [] }, { canceled: true, filePaths: [] });
    await pick('pickFolder', { defaultPath: '/etc', properties: ['multiSelections', 'openFile'], title: 'x' }, '/etc');
    await pick('pickFile', ['/etc'], { filters: [{ name: 'All', extensions: ['*'] }] });
    const [folder, file] = opened().map((record) => record.payload as Record<string, unknown>);
    expect(folder?.['defaultPath']).toBe(home);
    expect(folder?.['properties']).toEqual(['openDirectory', 'dontAddToRecent']);
    expect(folder?.['title']).toBe('Choose the build folder');
    expect(file?.['defaultPath']).toBe(home);
    expect(file?.['filters']).toEqual([{ name: 'Zip archives', extensions: ['zip'] }]);
  });
});

test.describe('CP23: the options, in both languages', () => {
  test('pickFolder and pickFile pass the exact options with the English texts', async () => {
    await script({ canceled: true, filePaths: [] }, { canceled: true, filePaths: [] });
    await pick('pickFolder');
    await pick('pickFile');
    expect(opened().map((record) => record.payload)).toEqual([
      {
        title: 'Choose the build folder',
        buttonLabel: 'Select folder',
        defaultPath: home,
        properties: ['openDirectory', 'dontAddToRecent'],
      },
      {
        title: 'Choose the build zip file',
        buttonLabel: 'Select file',
        defaultPath: home,
        properties: ['openFile', 'dontAddToRecent'],
        filters: [{ name: 'Zip archives', extensions: ['zip'] }],
      },
    ]);
  });

  test('the texts follow the language of the moment: pt-BR, and English for a language the build lacks', async () => {
    await script(...Array.from({ length: 3 }, () => ({ canceled: true, filePaths: [] })));
    await setLanguage('pt-BR');
    await pick('pickFolder');
    await pick('pickFile');
    await setLanguage('fr');
    await pick('pickFolder');
    const payloads = opened().map((record) => record.payload as Record<string, unknown>);
    expect(payloads.map((payload) => [payload['title'], payload['buttonLabel']])).toEqual([
      ['Escolher a pasta do build', 'Selecionar pasta'],
      ['Escolher o arquivo zip do build', 'Selecionar arquivo'],
      ['Choose the build folder', 'Select folder'],
    ]);
    expect(payloads[1]?.['filters']).toEqual([{ name: 'Arquivos zip', extensions: ['zip'] }]);
  });

  test('the second dialog starts in the folder of the last returned path, the first in the home folder', async () => {
    await script({ canceled: false, filePaths: ['/srv/games/build-1/game.zip'] }, { canceled: true, filePaths: [] });
    await pick('pickFile');
    await pick('pickFolder');
    expect(opened().map((record) => (record.payload as { defaultPath: string }).defaultPath)).toEqual([
      home,
      '/srv/games/build-1',
    ]);
  });
});

test.describe('CP24: what comes back, through the real preload', () => {
  test('a chosen path comes back as given, a cancel as null', async () => {
    await script(
      { canceled: false, filePaths: ['/does/not/exist/../build folder'] },
      { canceled: true, filePaths: [] },
      { canceled: false, filePaths: ['/srv/games/game.zip'] },
    );
    expect(await pick('pickFolder')).toEqual({ ok: true, value: '/does/not/exist/../build folder' });
    expect(await pick('pickFolder')).toEqual({ ok: true, value: null });
    expect(await pick('pickFile')).toEqual({ ok: true, value: '/srv/games/game.zip' });
  });

  test('a bad result rejects desktop.dialog_failed and the log names the reason, not the path', async () => {
    await script(
      { canceled: false, filePaths: ['relative/secret-name'] },
      { canceled: false, filePaths: ['/a/one', '/a/two'] },
      'throw',
    );
    for (let i = 0; i < 3; i += 1) {
      expect(await pick('pickFolder')).toEqual({ ok: false, error: 'desktop.dialog_failed' });
    }
    const log = running.log();
    for (const reason of ['invalid_path', 'too_many', 'dialog_error']) expect(log).toContain(`reason=${reason}`);
    expect(log).not.toContain('secret-name');
  });

  test('the answer is a string or null, nothing else (no object, no array)', async () => {
    await script({ canceled: false, filePaths: ['/srv/games/game.zip'] });
    const shape = await page.evaluate(async () => {
      const value = await window.shipcheckDesktop?.pickFile();
      return { type: typeof value, isArray: Array.isArray(value) };
    });
    expect(shape).toEqual({ type: 'string', isArray: false });
  });
});

test.describe('CP25: one dialog at a time, and shutdown', () => {
  test('a second call while a dialog is open rejects desktop.busy; a call after the answer opens again', async () => {
    await script('pending');
    const first = pick('pickFolder');
    await expect.poll(() => opened().length).toBe(1);
    expect(await pick('pickFile')).toEqual({ ok: false, error: 'desktop.busy' });
    expect(await pick('pickFolder')).toEqual({ ok: false, error: 'desktop.busy' });
    expect(opened()).toHaveLength(1);

    await running.app.evaluate(() => {
      __shipcheck.resolvePendingDialog({ canceled: false, filePaths: ['/srv/games/build-2'] });
    });
    expect(await first).toEqual({ ok: true, value: '/srv/games/build-2' });

    await script({ canceled: true, filePaths: [] });
    expect(await pick('pickFile')).toEqual({ ok: true, value: null });
    expect(opened()).toHaveLength(2);
  });

  // The fake supervisor stops at once, so any wait here would be the dialog's. The timing of the real
  // ladder (STOP_GRACE_MS, STOP_KILL_WAIT_MS) is proved by the D2 lifecycle tests, not by this one.
  test('a dialog that never answers adds no wait to the shutdown: the app exits 0 within 5 s of the quit', async () => {
    await script('pending');
    void pick('pickFolder').catch(() => undefined);
    await expect.poll(() => opened().length).toBe(1);
    const started = Date.now();
    await running.app.evaluate(({ app }) => app.quit()).catch(() => undefined);
    expect(await exitWithin(running.exited, 5_000)).toBe(0);
    expect(Date.now() - started).toBeLessThan(5_000);
    expect(running.log()).toContain('shutting down reason=quit');
  });
});

test.describe('CP26: the path is kept nowhere (desktop.log and the user-data folder)', () => {
  function everyFile(dir: string): string[] {
    return fs.readdirSync(dir, { withFileTypes: true }).flatMap((entry) => {
      const full = path.join(dir, entry.name);
      return entry.isDirectory() ? everyFile(full) : [full];
    });
  }

  // These runs use the fake supervisor, so no backend.log exists: the backend's own logging is not proved here.
  test('after a pick, desktop.log and every file under the user-data folder (cache included) lack it', async () => {
    const folder = 'folder-segment-7f3a91';
    const unique = 'file-segment-c04e58.zip';
    await script({ canceled: false, filePaths: [`/srv/${folder}/${unique}`] }, { canceled: true, filePaths: [] });
    expect(await pick('pickFile')).toEqual({ ok: true, value: `/srv/${folder}/${unique}` });
    await pick('pickFolder'); // the remembered folder is used as its default path
    expect(running.log()).toMatch(/INFO main pick kind=file result=selected/);
    expect(running.log()).toMatch(/INFO main pick kind=folder result=cancelled/);

    await running.app.evaluate(({ app }) => app.quit()).catch(() => undefined);
    expect(await exitWithin(running.exited, 15_000)).toBe(0);

    const files = everyFile(running.ws.userData);
    expect(files.length).toBeGreaterThan(0);
    for (const file of files) {
      const content = fs.readFileSync(file);
      expect(content.includes(folder), `${file} holds the remembered folder`).toBe(false);
      expect(content.includes(unique), `${file} holds the chosen path`).toBe(false);
      expect(content.includes(Buffer.from(`/srv/${folder}`, 'utf16le')), `${file} holds it as UTF-16`).toBe(false);
    }
    const pickLines = running.log().split('\n').filter((line) => / pick /.test(line));
    expect(pickLines).toHaveLength(2);
  });
});
