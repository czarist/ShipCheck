// Names shared by the main process and the sandboxed preload (docs/desktop.md section 4).
// No Node import here: the preload bundle includes this file.

/** IPC channels, all prefixed `shipcheck:` (section 4.3). */
export const CHANNELS = {
  backendStatus: 'shipcheck:backend-status',
  getConnection: 'shipcheck:get-connection',
  restartBackend: 'shipcheck:restart-backend',
  setLanguage: 'shipcheck:set-language',
  languageRequested: 'shipcheck:language-requested',
  pickFolder: 'shipcheck:pick-folder',
  pickFile: 'shipcheck:pick-file',
} as const;

/** Channels main handles with ipcMain.handle (invoke). */
export const INVOKE_CHANNELS = [
  CHANNELS.getConnection,
  CHANNELS.restartBackend,
  CHANNELS.setLanguage,
  CHANNELS.pickFolder,
  CHANNELS.pickFile,
] as const;

export const API_VERSION = 1 as const;

/** The exact member list of window.shipcheckDesktop (section 4.1), sorted. */
export const API_MEMBERS = [
  'apiVersion',
  'getBackendConnection',
  'onBackendStatus',
  'onLanguageRequested',
  'pickFile',
  'pickFolder',
  'restartBackend',
  'setLanguage',
] as const;

/** Error codes of the `desktop` group, carried as the Error message. */
export const DESKTOP_ERRORS = {
  notReady: 'desktop.not_ready',
  notApplicable: 'desktop.not_applicable',
  invalidArgument: 'desktop.invalid_argument',
  forbiddenSender: 'desktop.forbidden_sender',
  busy: 'desktop.busy',
  dialogFailed: 'desktop.dialog_failed',
} as const;

/** The `LanguageTag` pattern of docs/api.openapi.yaml and its length limit. */
export const LANGUAGE_TAG_PATTERN = /^[a-z]{2,3}(-[A-Za-z0-9]{2,8})*$/;
export const LANGUAGE_TAG_MAX = 35;

export function isWellFormedTag(value: unknown): value is string {
  return (
    typeof value === 'string' &&
    value.length <= LANGUAGE_TAG_MAX &&
    LANGUAGE_TAG_PATTERN.test(value)
  );
}
