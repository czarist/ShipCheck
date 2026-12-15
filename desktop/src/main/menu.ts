import { KEYS } from './i18n/keys';

export interface MenuItemTemplate {
  id?: string;
  label?: string;
  role?: string;
  type?: 'normal' | 'separator' | 'radio';
  checked?: boolean;
  submenu?: MenuItemTemplate[];
  click?: () => void;
}

export interface MenuContext {
  /** Text from the frontend locale files in the active language (Localizer.t). */
  t(key: string): string;
  /** Manifest entries in manifest order; `name` is the autonym. */
  locales: ReadonlyArray<{ tag: string; name: string }>;
  /** The language last resolved from setLanguage. */
  activeTag: string;
  isPackaged: boolean;
  actions: {
    about(): void;
    openLogs(): void;
    /** The user clicked a language: ask the renderer to run its normal pick flow. */
    requestLanguage(tag: string): void;
  };
}

/** `&` before a letter is a mnemonic in menu labels; an autonym is a name, so escape it. */
export function escapeMnemonic(text: string): string {
  return text.replace(/&/g, '&&');
}

const SEPARATOR: MenuItemTemplate = { type: 'separator' };

/**
 * The application menu of docs/desktop.md section 8.3. Every label comes from a locale key,
 * built-in roles included; Reload and Toggle developer tools are the untranslated exception and
 * exist in unpackaged builds only.
 */
export function buildMenuTemplate(ctx: MenuContext): MenuItemTemplate[] {
  const { t } = ctx;

  const languageItems: MenuItemTemplate[] = ctx.locales.map((entry) => ({
    id: `language:${entry.tag}`,
    label: escapeMnemonic(entry.name),
    type: 'radio',
    checked: entry.tag === ctx.activeTag,
    click: () => ctx.actions.requestLanguage(entry.tag),
  }));

  const developmentItems: MenuItemTemplate[] = ctx.isPackaged
    ? []
    : [{ role: 'reload' }, { role: 'toggleDevTools' }, SEPARATOR];

  return [
    {
      label: t(KEYS.fileTitle),
      submenu: [{ role: 'quit', label: t(KEYS.fileQuit) }],
    },
    {
      label: t(KEYS.editTitle),
      submenu: [
        { role: 'undo', label: t(KEYS.editUndo) },
        { role: 'redo', label: t(KEYS.editRedo) },
        SEPARATOR,
        { role: 'cut', label: t(KEYS.editCut) },
        { role: 'copy', label: t(KEYS.editCopy) },
        { role: 'paste', label: t(KEYS.editPaste) },
        { role: 'selectAll', label: t(KEYS.editSelectAll) },
      ],
    },
    {
      label: t(KEYS.viewTitle),
      submenu: [
        ...developmentItems,
        { role: 'zoomIn', label: t(KEYS.viewZoomIn) },
        { role: 'zoomOut', label: t(KEYS.viewZoomOut) },
        { role: 'resetZoom', label: t(KEYS.viewZoomReset) },
        SEPARATOR,
        { role: 'togglefullscreen', label: t(KEYS.viewFullscreen) },
        SEPARATOR,
        { label: t(KEYS.viewLanguage), submenu: languageItems },
      ],
    },
    {
      label: t(KEYS.helpTitle),
      submenu: [
        { label: t(KEYS.helpAbout), click: () => ctx.actions.about() },
        { label: t(KEYS.helpOpenLogs), click: () => ctx.actions.openLogs() },
      ],
    },
  ];
}
