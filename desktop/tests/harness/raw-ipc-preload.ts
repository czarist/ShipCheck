// Test-only preload (bundled to dist-test/raw-ipc-preload.cjs): gives a page in a second window
// raw access to ipcRenderer.invoke, which the real preload never does. The tests use it to prove
// that main answers `desktop.forbidden_sender` to every window except the app window.
import { contextBridge, ipcRenderer } from 'electron';

contextBridge.exposeInMainWorld('rawInvoke', (channel: string, ...args: unknown[]) =>
  ipcRenderer.invoke(channel, ...args),
);
