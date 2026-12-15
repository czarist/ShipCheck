import * as electron from 'electron';
import { run } from './app';
import type { ElectronLike } from './electron-like';

// The production entry (package.json "main", bundled to dist/main.js): hands the real Electron
// API to the start sequence. Nothing else happens here.
void run({
  electron: electron as unknown as ElectronLike,
  appPath: electron.app.getAppPath(),
  resourcesPath: process.resourcesPath,
  isPackaged: electron.app.isPackaged,
  env: process.env,
  platform: process.platform,
  process,
});
