import { describe, expect, it } from 'vitest';
import {
  BRAND_BACKGROUND,
  PARTITION,
  RENDERER_CRASH_LIMIT,
  RENDERER_CRASH_WINDOW_MS,
  WINDOW_DEFAULT,
  WINDOW_MIN,
} from '../../src/main/constants';
import { CrashTracker, buildWebPreferences, createMainWindow } from '../../src/main/window';
import { plain, readDoc, section, tableRows } from '../support/docs';
import { createFakeElectron } from '../support/fake-electron';

const PRELOAD = '/opt/app/dist/preload.js';

describe('buildWebPreferences (section 5.4)', () => {
  it('has exactly the hardened values, packaged', () => {
    expect(buildWebPreferences({ isPackaged: true, preloadPath: PRELOAD })).toEqual({
      partition: 'persist:shipcheck',
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true,
      webSecurity: true,
      allowRunningInsecureContent: false,
      nodeIntegrationInWorker: false,
      nodeIntegrationInSubFrames: false,
      webviewTag: false,
      navigateOnDragDrop: false,
      spellcheck: false,
      devTools: false,
      preload: PRELOAD,
    });
  });

  it('only devTools changes when unpackaged', () => {
    const packaged = buildWebPreferences({ isPackaged: true, preloadPath: PRELOAD });
    const unpackaged = buildWebPreferences({ isPackaged: false, preloadPath: PRELOAD });
    expect({ ...unpackaged, devTools: false }).toEqual(packaged);
    expect(unpackaged['devTools']).toBe(true);
  });

  it('uses the partition constant', () => {
    expect(buildWebPreferences({ isPackaged: true, preloadPath: PRELOAD })['partition']).toBe(PARTITION);
  });

  it('never enables a dangerous option', () => {
    const preferences = buildWebPreferences({ isPackaged: false, preloadPath: PRELOAD });
    for (const dangerous of [
      'nodeIntegration',
      'nodeIntegrationInWorker',
      'nodeIntegrationInSubFrames',
      'webviewTag',
      'allowRunningInsecureContent',
      'navigateOnDragDrop',
      'enableRemoteModule',
      'experimentalFeatures',
    ]) {
      expect([undefined, false], dangerous).toContain(preferences[dangerous]);
    }
    expect(preferences['contextIsolation']).toBe(true);
    expect(preferences['sandbox']).toBe(true);
    expect(preferences['webSecurity']).toBe(true);
  });

  it('matches the values written in the contract table', () => {
    const rows = tableRows(section(readDoc('desktop.md'), '### 5.4 Window and session'));
    const cell = rows.find((cells) => plain(cells[0] as string) === 'webPreferences');
    expect(cell).toBeDefined();
    const text = plain(cell?.[1] as string);
    const preferences = buildWebPreferences({ isPackaged: true, preloadPath: PRELOAD });
    for (const [name, value] of Object.entries(preferences)) {
      if (name === 'devTools' || name === 'preload' || name === 'partition') continue;
      expect(text, name).toContain(`${name}: ${String(value)}`);
    }
    expect(text).toContain("partition: 'persist:shipcheck'");
    expect(text).toContain('devTools: !app.isPackaged');
  });
});

describe('createMainWindow', () => {
  it('creates one hidden window with the contract size and background', () => {
    const fake = createFakeElectron('/tmp/logs');
    const window = createMainWindow(fake.electron, { isPackaged: true, preloadPath: PRELOAD });
    expect(fake.windows).toHaveLength(1);
    expect(fake.windows[0]).toBe(window);
    const options = fake.windows[0]?.options;
    expect(options).toMatchObject({
      width: WINDOW_DEFAULT.width,
      height: WINDOW_DEFAULT.height,
      minWidth: WINDOW_MIN.width,
      minHeight: WINDOW_MIN.height,
      show: false,
      backgroundColor: BRAND_BACKGROUND,
      autoHideMenuBar: false,
    });
    expect(options?.webPreferences).toEqual(buildWebPreferences({ isPackaged: true, preloadPath: PRELOAD }));
  });

  it('uses the brand background of logos/cores.css as written in the contract', () => {
    expect(readDoc('desktop.md')).toContain(`backgroundColor: '${BRAND_BACKGROUND}'`);
  });
});

describe('CrashTracker (section 6.2)', () => {
  it('is fatal at the limit inside the window, not before', () => {
    let now = 0;
    const tracker = new CrashTracker(() => now);
    for (let crash = 1; crash < RENDERER_CRASH_LIMIT; crash += 1) {
      now += 1000;
      expect(tracker.record(), `crash ${crash}`).toBe(false);
    }
    now += 1000;
    expect(tracker.record()).toBe(true);
  });

  it('forgets crashes older than the window', () => {
    let now = 0;
    const tracker = new CrashTracker(() => now);
    for (let crash = 0; crash < RENDERER_CRASH_LIMIT - 1; crash += 1) tracker.record();
    now += RENDERER_CRASH_WINDOW_MS + 1;
    expect(tracker.record()).toBe(false);
  });

  it('counts a crash exactly at the edge of the window', () => {
    let now = 0;
    const tracker = new CrashTracker(() => now);
    for (let crash = 0; crash < RENDERER_CRASH_LIMIT - 1; crash += 1) tracker.record();
    now += RENDERER_CRASH_WINDOW_MS;
    expect(tracker.record()).toBe(true);
  });

  it('uses the real clock by default', () => {
    expect(new CrashTracker().record()).toBe(false);
  });

  it('accepts a custom limit', () => {
    const tracker = new CrashTracker(() => 0, 1, 10);
    expect(tracker.record()).toBe(true);
  });
});
