// The frontend locale keys that main uses: the `menu.*`, `dialog.about.*` and `dialog.pick_*` keys of
// "Keys supplied to the desktop" in docs/i18n.md (Appendix A.1 of docs/desktop.md), and the
// five `dialog.fatal.*` keys of the desktop-owned bootstrap catalogue (Appendix A.3).
// A unit test compares both lists with the contracts and checks that code references every key.

export const KEYS = {
  fileTitle: 'menu.file.title',
  fileQuit: 'menu.file.quit',
  editTitle: 'menu.edit.title',
  editUndo: 'menu.edit.undo',
  editRedo: 'menu.edit.redo',
  editCut: 'menu.edit.cut',
  editCopy: 'menu.edit.copy',
  editPaste: 'menu.edit.paste',
  editSelectAll: 'menu.edit.select_all',
  viewTitle: 'menu.view.title',
  viewZoomIn: 'menu.view.zoom_in',
  viewZoomOut: 'menu.view.zoom_out',
  viewZoomReset: 'menu.view.zoom_reset',
  viewFullscreen: 'menu.view.fullscreen',
  viewLanguage: 'menu.view.language',
  helpTitle: 'menu.help.title',
  helpAbout: 'menu.help.about',
  helpOpenLogs: 'menu.help.open_logs',
  aboutTitle: 'dialog.about.title',
  aboutMessage: 'dialog.about.message',
  aboutDetail: 'dialog.about.detail',
  aboutClose: 'dialog.about.close',
  pickFolderTitle: 'dialog.pick_folder.title',
  pickFolderSelect: 'dialog.pick_folder.select',
  pickFileTitle: 'dialog.pick_file.title',
  pickFileSelect: 'dialog.pick_file.select',
  pickFileFilterZip: 'dialog.pick_file.filter_zip',
} as const;

export type MessageKey = (typeof KEYS)[keyof typeof KEYS];

/** Every key main references in the frontend locale files; `en.json` must contain all of them. */
export const REFERENCED_KEYS: readonly string[] = Object.values(KEYS);

export const FATAL_KEYS = {
  close: 'dialog.fatal.close',
  rendererCrashed: 'dialog.fatal.renderer_crashed',
  rendererMissing: 'dialog.fatal.renderer_missing',
  title: 'dialog.fatal.title',
  unexpected: 'dialog.fatal.unexpected',
} as const;

export type FatalReason = 'renderer_missing' | 'renderer_crashed' | 'unexpected';

export const FATAL_REASON_KEYS: Record<FatalReason, string> = {
  renderer_missing: FATAL_KEYS.rendererMissing,
  renderer_crashed: FATAL_KEYS.rendererCrashed,
  unexpected: FATAL_KEYS.unexpected,
};
