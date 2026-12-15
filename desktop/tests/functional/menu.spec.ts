// docs/desktop.md section 8: menus and dialogs come from the frontend locale files, the Language
// submenu follows setLanguage only, About and Open logs act, and the development items exist only
// in an unpackaged run. Reads the real application menu out of the running main process.
import { expect, test, type Page } from '@playwright/test';
import * as fs from 'node:fs';
import * as path from 'node:path';
import { FIXTURE_RENDERER, launch, type Running } from '../support/launch';

interface MenuNode {
  label: string;
  id: string;
  role: string;
  type: string;
  checked: boolean;
  submenu: MenuNode[] | undefined;
}

const readMenu = (running: Running): Promise<MenuNode[]> =>
  running.app.evaluate(({ Menu }) => {
    const walk = (items: Electron.MenuItem[]): MenuNode[] =>
      items.map((item) => ({
        label: item.label,
        id: String(item.id ?? ''),
        role: String(item.role ?? ''),
        type: item.type,
        checked: item.checked,
        submenu: item.submenu ? walk(item.submenu.items) : undefined,
      }));
    return walk(Menu.getApplicationMenu()?.items ?? []);
  });

const flatten = (nodes: MenuNode[]): MenuNode[] => nodes.flatMap((node) => [node, ...flatten(node.submenu ?? [])]);

/** Runs the click handler of the first menu item with this exact label, as a real click does. */
const clickByLabel = (running: Running, label: string): Promise<boolean> =>
  running.app.evaluate(({ Menu }, wanted) => {
    const find = (items: Electron.MenuItem[]): Electron.MenuItem | undefined => {
      for (const item of items) {
        if (item.label === wanted) return item;
        const inner = item.submenu ? find(item.submenu.items) : undefined;
        if (inner) return inner;
      }
      return undefined;
    };
    const item = find(Menu.getApplicationMenu()?.items ?? []);
    item?.click();
    return item !== undefined;
  }, label);

function catalogue(tag: string): Record<string, string> {
  const flat: Record<string, string> = {};
  const walk = (prefix: string, value: unknown): void => {
    if (typeof value === 'string') flat[prefix] = value;
    else if (value && typeof value === 'object') {
      for (const [key, inner] of Object.entries(value)) walk(prefix === '' ? key : `${prefix}.${key}`, inner);
    }
  };
  walk('', JSON.parse(fs.readFileSync(path.join(FIXTURE_RENDERER, 'locales', `${tag}.json`), 'utf8')));
  return flat;
}

const strip = (label: string) => label.replace(/&/g, '');
const checkedLanguages = (nodes: MenuNode[]) =>
  flatten(nodes)
    .filter((node) => node.id.startsWith('language:') && node.checked)
    .map((node) => node.id);

test.describe('packaged', () => {
  let running: Running;
  let page: Page;

  test.beforeAll(async () => {
    running = await launch({ status: { state: 'ready' } });
    page = await running.window();
    await page.waitForFunction(() => window.__fixture !== undefined);
  });

  test.afterAll(async () => {
    await running?.close();
  });

  const setLanguage = (tag: string) => page.evaluate((value) => window.shipcheckDesktop?.setLanguage(value), tag);

  test('every label is text from the English locale file, or a language name from the manifest', async () => {
    const english = Object.values(catalogue('en')).map(strip);
    const autonyms = ['English', 'Português (Brasil)'];
    const labels = flatten(await readMenu(running))
      .filter((node) => node.type !== 'separator')
      .map((node) => strip(node.label));
    expect(labels.length).toBeGreaterThan(15);
    for (const label of labels) expect([...english, ...autonyms], label).toContain(label);
    expect(labels.slice(0, 1)).toEqual([strip(catalogue('en')['menu.file.title'] as string)]);
  });

  test('the top-level menus are File, Edit, View and Help', async () => {
    const top = (await readMenu(running)).map((node) => strip(node.label));
    expect(top).toEqual(['File', 'Edit', 'View', 'Help']);
  });

  test('a packaged app has no Reload and no developer tools', async () => {
    const roles = flatten(await readMenu(running)).map((node) => node.role.toLowerCase());
    expect(roles).not.toContain('toggledevtools');
    expect(roles).not.toContain('reload');
    expect(roles).not.toContain('forcereload');
  });

  test('the Language submenu lists the manifest languages as radio items with English checked', async () => {
    const items = flatten(await readMenu(running)).filter((node) => node.id.startsWith('language:'));
    expect(items.map((node) => [node.id, node.label, node.type, node.checked])).toEqual([
      ['language:en', 'English', 'radio', true],
      ['language:pt-BR', 'Português (Brasil)', 'radio', false],
    ]);
  });

  test('setLanguage from the page switches the menu to the pt-BR locale file and moves the check', async () => {
    await setLanguage('pt-BR');
    const portuguese = Object.values(catalogue('pt-BR')).map(strip);
    await expect.poll(async () => strip((await readMenu(running))[0]?.label ?? '')).toBe(
      strip(catalogue('pt-BR')['menu.file.title'] as string),
    );
    const nodes = await readMenu(running);
    for (const node of flatten(nodes).filter((item) => item.type !== 'separator')) {
      expect([...portuguese, 'English', 'Português (Brasil)'], node.label).toContain(strip(node.label));
    }
    expect(strip(nodes[0]?.label ?? '')).not.toBe(strip(catalogue('en')['menu.file.title'] as string));
    expect(checkedLanguages(nodes)).toEqual(['language:pt-BR']);
    await setLanguage('en');
    await expect.poll(async () => checkedLanguages(await readMenu(running))).toEqual(['language:en']);
  });

  test('a tag outside the manifest resolves with the i18n rule', async () => {
    await setLanguage('pt');
    await expect.poll(async () => checkedLanguages(await readMenu(running))).toEqual(['language:pt-BR']);
    await setLanguage('fr-CA');
    await expect.poll(async () => checkedLanguages(await readMenu(running))).toEqual(['language:en']);
  });

  test('clicking a language asks the page, and the check stays put until the page calls setLanguage', async () => {
    expect(await page.evaluate(() => window.__fixture?.languageRequests)).toEqual([]);
    expect(await clickByLabel(running, 'Português (Brasil)')).toBe(true);
    await expect.poll(() => page.evaluate(() => window.__fixture?.languageRequests)).toEqual(['pt-BR']);
    // The click flipped the radio item natively; main rebuilds the menu so the check follows setLanguage only.
    await expect.poll(async () => checkedLanguages(await readMenu(running))).toEqual(['language:en']);

    await setLanguage('pt-BR'); // what the frontend's pick flow does once it applied the language
    await expect.poll(async () => checkedLanguages(await readMenu(running))).toEqual(['language:pt-BR']);
    await setLanguage('en');
    await expect.poll(async () => checkedLanguages(await readMenu(running))).toEqual(['language:en']);
  });

  test('Help > About opens the native dialog with the four-part version, from the locale file', async () => {
    const text = catalogue('en');
    const version = (JSON.parse(fs.readFileSync(path.join(process.cwd(), 'build-info.json'), 'utf8')) as { version: string }).version;
    expect(await clickByLabel(running, text['menu.help.about'] as string)).toBe(true);
    await expect
      .poll(() => running.records().filter((record) => record.kind === 'messageBox').length)
      .toBe(1);
    const about = running.records().find((record) => record.kind === 'messageBox')?.payload;
    expect(about).toEqual({
      type: 'info',
      title: text['dialog.about.title'],
      message: (text['dialog.about.message'] as string).replace('{version}', version),
      detail: text['dialog.about.detail'],
      buttons: [text['dialog.about.close']],
      noLink: true,
    });
    expect(version).toMatch(/^\d+\.\d+\.\d+\.\d+$/);
  });

  test('Help > Open logs asks the system to open the logs folder', async () => {
    expect(await clickByLabel(running, catalogue('en')['menu.help.open_logs'] as string)).toBe(true);
    await expect
      .poll(() => running.records().filter((record) => record.kind === 'openPath').map((record) => record.payload))
      .toEqual([running.ws.logsDir]);
  });

  test('the File menu quits through the stop ladder with exit code 0', async () => {
    // The process may exit before it answers the click, so the answer itself is not asserted.
    await clickByLabel(running, catalogue('en')['menu.file.quit'] as string).catch(() => undefined);
    expect(await running.exited).toBe(0);
    expect(running.log()).toContain('shutting down reason=quit');
  });
});

test.describe('unpackaged', () => {
  let running: Running;

  test.beforeAll(async () => {
    running = await launch({
      packaged: false,
      renderer: 'none',
      env: { SHIPCHECK_DESKTOP_RENDERER_DIR: FIXTURE_RENDERER },
    });
  });

  test.afterAll(async () => {
    await running?.close();
  });

  test('loads the build from SHIPCHECK_DESKTOP_RENDERER_DIR and adds Reload and developer tools to View', async () => {
    const page = await running.window();
    await expect(page.locator('#origin')).toHaveText('app://shipcheck');
    const roles = flatten(await readMenu(running)).map((node) => node.role.toLowerCase());
    expect(roles).toContain('toggledevtools');
    expect(roles).toContain('reload');
  });
});
