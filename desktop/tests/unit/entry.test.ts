import { beforeEach, describe, expect, it, vi } from 'vitest';
import { API_MEMBERS, CHANNELS } from '../../src/shared/ipc';

const spies = vi.hoisted(() => ({
  run: vi.fn(),
  exposeInMainWorld: vi.fn(),
  on: vi.fn(),
  invoke: vi.fn(),
}));

// Neither entry file can run under Node: `electron` is only a module inside the Electron binary.
vi.mock('electron', () => ({
  app: { getAppPath: () => '/opt/shipcheck/resources/app', isPackaged: true },
  contextBridge: { exposeInMainWorld: spies.exposeInMainWorld },
  ipcRenderer: { on: spies.on, invoke: spies.invoke },
}));
vi.mock('../../src/main/app', () => ({ run: spies.run }));

beforeEach(() => {
  vi.resetModules();
  for (const spy of Object.values(spies)) spy.mockReset();
});

describe('main entry (src/main/index.ts)', () => {
  it('hands the Electron API, the app path, the packaging flag, the environment and the process to run()', async () => {
    await import('../../src/main/index');
    expect(spies.run).toHaveBeenCalledTimes(1);
    const options = spies.run.mock.calls[0]?.[0] as {
      electron: { app: { getAppPath(): string } };
      appPath: string;
      isPackaged: boolean;
      env: unknown;
      platform: string;
      process: unknown;
    };
    expect(options.electron.app.getAppPath()).toBe('/opt/shipcheck/resources/app');
    expect(options.appPath).toBe('/opt/shipcheck/resources/app');
    expect(options.isPackaged).toBe(true);
    expect(options.env).toBe(process.env);
    expect(options.platform).toBe(process.platform);
    expect(options.process).toBe(process);
  });

  it('hands over the resources folder of the installed app (where backend/ lives)', async () => {
    Object.defineProperty(process, 'resourcesPath', { value: '/opt/shipcheck/resources', configurable: true });
    try {
      await import('../../src/main/index');
      const options = spies.run.mock.calls[0]?.[0] as { resourcesPath: string };
      expect(options.resourcesPath).toBe('/opt/shipcheck/resources');
    } finally {
      delete (process as unknown as Record<string, unknown>)['resourcesPath'];
    }
  });

  it('adds nothing else: no supervisor and no test hooks, so the supervisor of the configured mode applies', async () => {
    await import('../../src/main/index');
    const options = spies.run.mock.calls[0]?.[0] as Record<string, unknown>;
    expect(Object.keys(options).sort()).toEqual([
      'appPath', 'electron', 'env', 'isPackaged', 'platform', 'process', 'resourcesPath',
    ]);
  });
});

describe('preload entry (src/preload/index.ts)', () => {
  it('exposes one object, window.shipcheckDesktop, with the eight members of the contract', async () => {
    await import('../../src/preload/index');
    expect(spies.exposeInMainWorld).toHaveBeenCalledTimes(1);
    const [name, api] = spies.exposeInMainWorld.mock.calls[0] as [string, Record<string, unknown>];
    expect(name).toBe('shipcheckDesktop');
    expect(Object.keys(api).sort()).toEqual([...API_MEMBERS]);
    expect(Object.isFrozen(api)).toBe(true);
  });

  it('listens on the two push channels and nothing else', async () => {
    await import('../../src/preload/index');
    expect(spies.on.mock.calls.map((call) => call[0]).sort()).toEqual(
      [CHANNELS.backendStatus, CHANNELS.languageRequested].sort(),
    );
    expect(spies.invoke).not.toHaveBeenCalled();
  });
});
