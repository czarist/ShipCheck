// D4 acceptance (AGENTS.md task D4): "Native folder and zip picker: pickFolder and pickFile added to
// the preload allowlist, IPC handlers with the sender check, system dialog with labels from the
// locale files, only the chosen path returned to the renderer". One scenario, end to end, on the real
// Electron app under Xvfb, with the recording dialog stub. The details are in tests/functional/picker.spec.ts.
import { expect, test } from '@playwright/test';
import { API_MEMBERS } from '../../src/shared/ipc';
import { exitWithin, launch, openProbe } from '../support/launch';

test('D4: the renderer picks a folder and a zip through the allowlisted preload; main owns the dialog and returns only the path', async () => {
  // Given the shell with a ready backend and the real frontend-shaped page
  const running = await launch({ status: { state: 'ready' } });
  try {
    const page = await running.window();
    await page.waitForFunction(() => window.shipcheckDesktop !== undefined);
    const picks = () => running.records().filter((record) => record.kind === 'openDialog');
    const script = (...entries: Array<{ canceled: boolean; filePaths: string[] } | 'pending'>) =>
      running.app.evaluate((_electron, values) => {
        __shipcheck.openDialog.script.push(...values);
      }, entries);

    await test.step('the preload allowlist grew to eight members, with the two pickers', async () => {
      const keys = await page.evaluate(() => Object.keys(window.shipcheckDesktop ?? {}).sort());
      expect(keys).toEqual([...API_MEMBERS]);
      expect(keys).toContain('pickFolder');
      expect(keys).toContain('pickFile');
    });

    await test.step('a folder pick opens a system dialog with labels from the locale file and returns the path', async () => {
      await script({ canceled: false, filePaths: ['/srv/games/acceptance-build'] });
      const value = await page.evaluate(() => window.shipcheckDesktop?.pickFolder());
      expect(value).toBe('/srv/games/acceptance-build');
      expect(picks().map((record) => record.payload)).toMatchObject([
        { title: 'Choose the build folder', buttonLabel: 'Select folder', properties: ['openDirectory', 'dontAddToRecent'] },
      ]);
    });

    await test.step('a zip pick filters on .zip and a cancel resolves null', async () => {
      await script({ canceled: true, filePaths: [] });
      expect(await page.evaluate(() => window.shipcheckDesktop?.pickFile())).toBeNull();
      expect(picks()[1]?.payload).toMatchObject({
        title: 'Choose the build zip file',
        filters: [{ name: 'Zip archives', extensions: ['zip'] }],
        defaultPath: '/srv/games',
      });
    });

    await test.step('another window cannot open a dialog, and a second call while one is open is desktop.busy', async () => {
      const raw = await openProbe(running, 'raw-ipc-preload.cjs');
      try {
        expect(await raw.evaluate(() => window.rawInvoke?.('shipcheck:pick-folder'))).toEqual({
          ok: false,
          code: 'desktop.forbidden_sender',
        });
      } finally {
        await raw.close();
      }
      expect(picks()).toHaveLength(2);

      await script('pending');
      const first = page.evaluate(() => window.shipcheckDesktop?.pickFile());
      await expect.poll(() => picks().length).toBe(3);
      const second = await page.evaluate(() => window.shipcheckDesktop?.pickFolder().catch((error: Error) => error.message));
      expect(second).toBe('desktop.busy');
      await running.app.evaluate(() => {
        __shipcheck.resolvePendingDialog({ canceled: true, filePaths: [] });
      });
      expect(await first).toBeNull();
    });

    await test.step('the log has one line per use and never the path; shutdown exits 0', async () => {
      const log = running.log();
      expect(log.split('\n').filter((line) => / pick /.test(line))).toHaveLength(3);
      expect(log).not.toContain('acceptance-build');
      await running.app.evaluate(({ app }) => app.quit()).catch(() => undefined);
      expect(await exitWithin(running.exited, 15_000)).toBe(0);
    });
  } finally {
    await running.close();
  }
});
