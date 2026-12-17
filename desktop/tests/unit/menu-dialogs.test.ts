import { describe, expect, it, vi } from 'vitest';
import { showAboutDialog, showFatalDialog } from '../../src/main/dialogs';
import { KEYS } from '../../src/main/i18n/keys';
import { createLogger } from '../../src/main/log/logger';
import {
  buildMenuTemplate,
  escapeMnemonic,
  type MenuContext,
  type MenuItemTemplate,
} from '../../src/main/menu';
import { FakeDialog, FakeWindow } from '../support/fake-electron';

const t = (key: string): string => `T(${key})`;

function context(overrides: Partial<MenuContext> = {}): MenuContext {
  return {
    t,
    locales: [
      { tag: 'en', name: 'English' },
      { tag: 'pt-BR', name: 'Português (Brasil)' },
    ],
    activeTag: 'en',
    isPackaged: false,
    actions: { about: vi.fn(), openLogs: vi.fn(), requestLanguage: vi.fn() },
    ...overrides,
  };
}

function submenu(template: MenuItemTemplate[], label: string): MenuItemTemplate[] {
  const menu = template.find((item) => item.label === label);
  if (!menu?.submenu) throw new Error(`no menu ${label}`);
  return menu.submenu;
}

function allLabels(items: MenuItemTemplate[]): string[] {
  return items.flatMap((item) => [
    ...(item.label === undefined ? [] : [item.label]),
    ...(item.submenu ? allLabels(item.submenu) : []),
  ]);
}

describe('the application menu (section 8.3)', () => {
  it('has File, Edit, View and Help, labelled from the locale keys', () => {
    const template = buildMenuTemplate(context());
    expect(template.map((item) => item.label)).toEqual([
      `T(${KEYS.fileTitle})`,
      `T(${KEYS.editTitle})`,
      `T(${KEYS.viewTitle})`,
      `T(${KEYS.helpTitle})`,
    ]);
  });

  it('File has Quit, a role item with a translated label', () => {
    const file = submenu(buildMenuTemplate(context()), `T(${KEYS.fileTitle})`);
    expect(file).toEqual([{ role: 'quit', label: `T(${KEYS.fileQuit})` }]);
  });

  it('Edit has the built-in roles with translated labels', () => {
    const edit = submenu(buildMenuTemplate(context()), `T(${KEYS.editTitle})`);
    expect(edit.map((item) => item.role ?? item.type)).toEqual([
      'undo',
      'redo',
      'separator',
      'cut',
      'copy',
      'paste',
      'selectAll',
    ]);
    expect(edit.filter((item) => item.role).every((item) => item.label?.startsWith('T(menu.edit.'))).toBe(true);
  });

  it('View has Reload and Toggle developer tools, untranslated, only when unpackaged', () => {
    const development = submenu(buildMenuTemplate(context()), `T(${KEYS.viewTitle})`);
    expect(development[0]).toEqual({ role: 'reload' });
    expect(development[1]).toEqual({ role: 'toggleDevTools' });

    const packaged = submenu(buildMenuTemplate(context({ isPackaged: true })), `T(${KEYS.viewTitle})`);
    expect(packaged.some((item) => item.role === 'reload' || item.role === 'toggleDevTools')).toBe(false);
    expect(packaged[0]?.role).toBe('zoomIn');
  });

  it('View has the zoom, full screen and Language items', () => {
    const view = submenu(buildMenuTemplate(context({ isPackaged: true })), `T(${KEYS.viewTitle})`);
    expect(view.filter((item) => item.role).map((item) => item.role)).toEqual([
      'zoomIn',
      'zoomOut',
      'resetZoom',
      'togglefullscreen',
    ]);
    expect(view.some((item) => item.label === `T(${KEYS.viewLanguage})` && item.submenu !== undefined)).toBe(true);
  });

  it('Language has one radio item per manifest entry, labelled with the autonym, checked on the active tag', () => {
    const view = submenu(buildMenuTemplate(context({ activeTag: 'pt-BR' })), `T(${KEYS.viewTitle})`);
    const language = view.find((item) => item.label === `T(${KEYS.viewLanguage})`)?.submenu ?? [];
    expect(language).toEqual([
      expect.objectContaining({ id: 'language:en', label: 'English', type: 'radio', checked: false }),
      expect.objectContaining({ id: 'language:pt-BR', label: 'Português (Brasil)', type: 'radio', checked: true }),
    ]);
  });

  it('clicking a language asks the renderer for it and does not touch anything else', () => {
    const ctx = context();
    const view = submenu(buildMenuTemplate(ctx), `T(${KEYS.viewTitle})`);
    const language = view.find((item) => item.label === `T(${KEYS.viewLanguage})`)?.submenu ?? [];
    language[1]?.click?.();
    expect(ctx.actions.requestLanguage).toHaveBeenCalledExactlyOnceWith('pt-BR');
    expect(ctx.actions.about).not.toHaveBeenCalled();
  });

  it('escapes an ampersand in an autonym so it is not read as a mnemonic', () => {
    expect(escapeMnemonic('Tom & Jerry')).toBe('Tom && Jerry');
    const ctx = context({ locales: [{ tag: 'en', name: 'R&D' }] });
    const view = submenu(buildMenuTemplate(ctx), `T(${KEYS.viewTitle})`);
    const language = view.find((item) => item.label === `T(${KEYS.viewLanguage})`)?.submenu ?? [];
    expect(language[0]?.label).toBe('R&&D');
  });

  it('Help has About and Open logs folder wired to the actions', () => {
    const ctx = context();
    const help = submenu(buildMenuTemplate(ctx), `T(${KEYS.helpTitle})`);
    expect(help.map((item) => item.label)).toEqual([`T(${KEYS.helpAbout})`, `T(${KEYS.helpOpenLogs})`]);
    help[0]?.click?.();
    help[1]?.click?.();
    expect(ctx.actions.about).toHaveBeenCalledTimes(1);
    expect(ctx.actions.openLogs).toHaveBeenCalledTimes(1);
  });

  it('uses every menu key of the contract list once the packaged menu is built', () => {
    const labels = allLabels(buildMenuTemplate(context({ isPackaged: true }))).filter((label) => label.startsWith('T('));
    const used = labels.map((label) => label.slice(2, -1)).sort();
    const menuKeys = Object.values(KEYS)
      .filter((key) => key.startsWith('menu.'))
      .sort();
    expect(used).toEqual(menuKeys);
  });
});

describe('the About dialog (section 8.4)', () => {
  const t2 = (key: string, args?: Record<string, string>): string =>
    args ? `${key}:${JSON.stringify(args)}` : key;

  it('is a native message box modal to the window, with the full four-part version', async () => {
    const dialog = new FakeDialog();
    const window = new FakeWindow({} as never);
    await showAboutDialog({ dialog, window, t: t2, version: '0.1.0.0' });
    expect(dialog.messageBoxes).toEqual([
      {
        window,
        options: {
          type: 'info',
          title: 'dialog.about.title',
          message: 'dialog.about.message:{"version":"0.1.0.0"}',
          detail: 'dialog.about.detail',
          buttons: ['dialog.about.close'],
          noLink: true,
        },
      },
    ]);
  });
});

describe('the fatal dialog (section 8.4)', () => {
  const logs: string[] = [];
  const logger = createLogger({ sink: { append: (text) => void logs.push(text) } });
  const base = { appPath: '.', window: undefined, logger };

  it('shows the bootstrap text with a Close button once the app is ready', async () => {
    const dialog = new FakeDialog();
    await showFatalDialog({ ...base, dialog, ready: true, tag: 'pt-BR', reason: 'renderer_missing' });
    expect(dialog.messageBoxes).toHaveLength(1);
    expect(dialog.messageBoxes[0]?.options).toMatchObject({
      type: 'error',
      title: 'O ShipCheck não pode continuar',
      message: 'Os arquivos do aplicativo estão ausentes ou danificados. Reinstale o ShipCheck.',
      buttons: ['Fechar'],
    });
  });

  it('is in en for a tag without a bootstrap file', async () => {
    const dialog = new FakeDialog();
    await showFatalDialog({ ...base, dialog, ready: true, tag: 'fr', reason: 'unexpected' });
    expect(dialog.messageBoxes[0]?.options.buttons).toEqual(['Close']);
  });

  it('falls back to the plain error box before the ready event', async () => {
    const dialog = new FakeDialog();
    await showFatalDialog({ ...base, dialog, ready: false, tag: 'en', reason: 'unexpected' });
    expect(dialog.messageBoxes).toHaveLength(0);
    expect(dialog.errorBoxes).toEqual([
      {
        title: 'ShipCheck cannot continue',
        content: 'ShipCheck hit an unexpected error and will close. Details were written to the logs folder.',
      },
    ]);
  });

  it('as a last resort shows the product name and the message key when the catalogue is unusable', async () => {
    const dialog = new FakeDialog();
    await showFatalDialog({ ...base, appPath: '/nonexistent', dialog, ready: true, tag: 'en', reason: 'renderer_crashed' });
    expect(dialog.errorBoxes).toEqual([{ title: 'ShipCheck', content: 'dialog.fatal.renderer_crashed' }]);
    expect(logs.join('')).toContain('reason=renderer_crashed');
  });
});
