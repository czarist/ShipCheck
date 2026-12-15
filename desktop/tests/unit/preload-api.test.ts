import { beforeEach, describe, expect, it, vi } from 'vitest';
import { createApi, type IpcRendererLike } from '../../src/preload/api';
import { API_MEMBERS, API_VERSION, CHANNELS } from '../../src/shared/ipc';
import type { BackendStatus, ShipCheckDesktop } from '../../src/shared/types';

type Handler = (event: unknown, ...args: unknown[]) => void;

class FakeIpcRenderer implements IpcRendererLike {
  handlers = new Map<string, Handler>();
  invocations: Array<{ channel: string; args: unknown[] }> = [];
  results = new Map<string, unknown>();

  on(channel: string, listener: Handler): unknown {
    this.handlers.set(channel, listener);
    return this;
  }

  async invoke(channel: string, ...args: unknown[]): Promise<unknown> {
    this.invocations.push({ channel, args });
    return this.results.get(channel);
  }

  push(channel: string, value: unknown): void {
    const handler = this.handlers.get(channel);
    if (handler === undefined) throw new Error(`nothing listens on ${channel}`);
    handler({}, value);
  }
}

let ipc: FakeIpcRenderer;
let api: ShipCheckDesktop;
beforeEach(() => {
  ipc = new FakeIpcRenderer();
  api = createApi(ipc);
});

const flush = () => new Promise<void>((resolve) => setImmediate(resolve));

describe('shape (section 4.1)', () => {
  it('CP16: has exactly the eight members of the contract', () => {
    expect(Object.keys(api).sort()).toEqual([
      'apiVersion',
      'getBackendConnection',
      'onBackendStatus',
      'onLanguageRequested',
      'pickFile',
      'pickFolder',
      'restartBackend',
      'setLanguage',
    ]);
    expect([...API_MEMBERS]).toEqual(Object.keys(api).sort());
    expect(api.apiVersion).toBe(API_VERSION);
    expect(api.apiVersion).toBe(1);
  });

  it('is frozen: members cannot be replaced, added or removed', () => {
    expect(Object.isFrozen(api)).toBe(true);
    // ES modules are strict, so a write to a frozen object throws instead of failing silently.
    const record = api as unknown as Record<string, unknown>;
    expect(() => {
      record['restartBackend'] = () => undefined;
    }).toThrow(TypeError);
    expect(() => {
      record['extra'] = 1;
    }).toThrow(TypeError);
    expect(() => {
      delete record['setLanguage'];
    }).toThrow(TypeError);
    expect(Object.keys(api)).toHaveLength(API_MEMBERS.length);
  });

  it('exposes only functions and the version number, never the ipc object', () => {
    for (const [name, value] of Object.entries(api)) {
      expect(['function', 'number'], name).toContain(typeof value);
      expect(value, name).not.toBe(ipc);
    }
  });

  it('listens on the two push channels only', () => {
    expect([...ipc.handlers.keys()].sort()).toEqual([CHANNELS.backendStatus, CHANNELS.languageRequested].sort());
  });
});

describe('onBackendStatus', () => {
  const READY: BackendStatus = { state: 'ready' };

  it('delivers nothing before the first status is known', async () => {
    const listener = vi.fn();
    api.onBackendStatus(listener);
    await flush();
    expect(listener).not.toHaveBeenCalled();
  });

  it('delivers the current status once, asynchronously, to a late subscriber', async () => {
    ipc.push(CHANNELS.backendStatus, READY);
    const listener = vi.fn();
    api.onBackendStatus(listener);
    expect(listener).not.toHaveBeenCalled(); // never synchronously
    await flush();
    expect(listener).toHaveBeenCalledTimes(1);
    expect(listener).toHaveBeenCalledWith(READY);
  });

  it('delivers every later change', async () => {
    const listener = vi.fn();
    api.onBackendStatus(listener);
    ipc.push(CHANNELS.backendStatus, { state: 'starting' });
    ipc.push(CHANNELS.backendStatus, READY);
    await flush();
    expect(listener.mock.calls.map((call) => call[0])).toEqual([{ state: 'starting' }, READY]);
  });

  it('a live event that arrives first is not followed by a stale copy of the current status', async () => {
    ipc.push(CHANNELS.backendStatus, { state: 'starting' });
    const listener = vi.fn();
    api.onBackendStatus(listener);
    ipc.push(CHANNELS.backendStatus, READY); // before the microtask runs
    await flush();
    expect(listener.mock.calls.map((call) => call[0])).toEqual([READY]);
  });

  it('does not deliver the same status twice in a row, but does after a different one in between', async () => {
    const listener = vi.fn();
    api.onBackendStatus(listener);
    ipc.push(CHANNELS.backendStatus, { state: 'restarting', attempt: 1 });
    ipc.push(CHANNELS.backendStatus, { state: 'restarting', attempt: 1 }); // the dom-ready replay
    ipc.push(CHANNELS.backendStatus, { state: 'restarting', attempt: 2 });
    ipc.push(CHANNELS.backendStatus, { state: 'restarting', attempt: 1 });
    await flush();
    expect(listener.mock.calls.map((call) => call[0])).toEqual([
      { state: 'restarting', attempt: 1 },
      { state: 'restarting', attempt: 2 },
      { state: 'restarting', attempt: 1 },
    ]);
  });

  it('stops delivering after unsubscribe, also before the first delivery', async () => {
    ipc.push(CHANNELS.backendStatus, READY);
    const early = vi.fn();
    api.onBackendStatus(early)();
    const later = vi.fn();
    const unsubscribe = api.onBackendStatus(later);
    await flush();
    unsubscribe();
    ipc.push(CHANNELS.backendStatus, { state: 'stopping' });
    expect(early).not.toHaveBeenCalled();
    expect(later).toHaveBeenCalledTimes(1);
  });

  it('keeps delivering to the other listeners when one throws', async () => {
    const survivor = vi.fn();
    api.onBackendStatus(() => {
      throw new Error('page bug');
    });
    api.onBackendStatus(survivor);
    ipc.push(CHANNELS.backendStatus, READY);
    expect(survivor).toHaveBeenCalledWith(READY);
    await flush();
  });

  it('does not let a throwing listener break the first delivery', async () => {
    ipc.push(CHANNELS.backendStatus, READY);
    expect(() =>
      api.onBackendStatus(() => {
        throw new Error('page bug');
      }),
    ).not.toThrow();
    await flush();
  });

  it.each([[undefined], [null], ['a string'], [42], [{}]])('refuses the listener %j', (listener) => {
    expect(() => api.onBackendStatus(listener as never)).toThrow('desktop.invalid_argument');
  });
});

describe('onLanguageRequested', () => {
  it('delivers each request to every listener until it unsubscribes', () => {
    const first = vi.fn();
    const second = vi.fn();
    const stop = api.onLanguageRequested(first);
    api.onLanguageRequested(second);
    ipc.push(CHANNELS.languageRequested, 'pt-BR');
    stop();
    ipc.push(CHANNELS.languageRequested, 'en');
    expect(first.mock.calls).toEqual([['pt-BR']]);
    expect(second.mock.calls).toEqual([['pt-BR'], ['en']]);
  });

  it('does not replay an earlier request to a new subscriber', async () => {
    ipc.push(CHANNELS.languageRequested, 'pt-BR');
    const listener = vi.fn();
    api.onLanguageRequested(listener);
    await flush();
    expect(listener).not.toHaveBeenCalled();
  });

  it('survives a throwing listener', () => {
    const survivor = vi.fn();
    api.onLanguageRequested(() => {
      throw new Error('page bug');
    });
    api.onLanguageRequested(survivor);
    ipc.push(CHANNELS.languageRequested, 'en');
    expect(survivor).toHaveBeenCalledWith('en');
  });

  it.each([[undefined], [null], ['x']])('refuses the listener %j', (listener) => {
    expect(() => api.onLanguageRequested(listener as never)).toThrow('desktop.invalid_argument');
  });
});

describe('getBackendConnection', () => {
  it('resolves with the connection from main', async () => {
    const value = { baseUrl: 'http://127.0.0.1:4242/api/v1', token: 'T'.repeat(43) };
    ipc.results.set(CHANNELS.getConnection, { ok: true, value });
    await expect(api.getBackendConnection()).resolves.toEqual(value);
    expect(ipc.invocations).toEqual([{ channel: CHANNELS.getConnection, args: [] }]);
  });

  it.each(['desktop.not_ready', 'desktop.forbidden_sender'])('rejects with Error(%s)', async (code) => {
    ipc.results.set(CHANNELS.getConnection, { ok: false, code });
    const error = await api.getBackendConnection().catch((caught: unknown) => caught);
    expect(error).toBeInstanceOf(Error);
    expect((error as Error).message).toBe(code);
  });

  it.each([[undefined], [null], ['garbage'], [{ ok: 'yes' }]])(
    'treats an unusable answer %j as a forbidden sender',
    async (answer) => {
      ipc.results.set(CHANNELS.getConnection, answer);
      await expect(api.getBackendConnection()).rejects.toThrow('desktop.forbidden_sender');
    },
  );
});

describe('restartBackend', () => {
  it('resolves with nothing', async () => {
    ipc.results.set(CHANNELS.restartBackend, { ok: true, value: null });
    await expect(api.restartBackend()).resolves.toBeUndefined();
    expect(ipc.invocations).toEqual([{ channel: CHANNELS.restartBackend, args: [] }]);
  });

  it('rejects with desktop.not_applicable', async () => {
    ipc.results.set(CHANNELS.restartBackend, { ok: false, code: 'desktop.not_applicable' });
    await expect(api.restartBackend()).rejects.toThrow('desktop.not_applicable');
  });
});

describe('pickFolder and pickFile (section 8.5)', () => {
  const methods = [
    ['pickFolder', CHANNELS.pickFolder],
    ['pickFile', CHANNELS.pickFile],
  ] as const;

  it.each(methods)('%s resolves the path main answers, on its fixed channel', async (method, channel) => {
    ipc.results.set(channel, { ok: true, value: 'C:\\Games\\build' });
    await expect(api[method]()).resolves.toBe('C:\\Games\\build');
    expect(ipc.invocations).toEqual([{ channel, args: [] }]);
  });

  it.each(methods)('%s resolves null when the dialog was cancelled', async (method, channel) => {
    ipc.results.set(channel, { ok: true, value: null });
    await expect(api[method]()).resolves.toBeNull();
  });

  it.each(methods)('%s forwards no argument, whatever the page passes', async (method, channel) => {
    ipc.results.set(channel, { ok: true, value: null });
    await (api[method] as (...args: unknown[]) => Promise<unknown>)('/etc', { multiSelections: true });
    expect(ipc.invocations).toEqual([{ channel, args: [] }]);
  });

  it.each(methods)('%s rejects with the code main answers', async (method, channel) => {
    for (const code of ['desktop.busy', 'desktop.not_applicable', 'desktop.dialog_failed', 'desktop.forbidden_sender']) {
      ipc.results.set(channel, { ok: false, code });
      await expect(api[method]()).rejects.toThrow(code);
    }
  });

  it.each(methods)('%s rejects desktop.forbidden_sender when main answers nothing', async (method, channel) => {
    ipc.results.delete(channel);
    await expect(api[method]()).rejects.toThrow('desktop.forbidden_sender');
  });
});

describe('setLanguage', () => {
  it('sends a well-formed tag and resolves with nothing', async () => {
    ipc.results.set(CHANNELS.setLanguage, { ok: true, value: null });
    await expect(api.setLanguage('pt-BR')).resolves.toBeUndefined();
    expect(ipc.invocations).toEqual([{ channel: CHANNELS.setLanguage, args: ['pt-BR'] }]);
  });

  it.each([[''], ['EN'], ['en_US'], ['a'.repeat(36)], [42], [null], [undefined], [{}]])(
    'rejects %j without calling main',
    async (tag) => {
      await expect(api.setLanguage(tag as never)).rejects.toThrow('desktop.invalid_argument');
      expect(ipc.invocations).toEqual([]);
    },
  );

  it('rejects with the code main answers', async () => {
    ipc.results.set(CHANNELS.setLanguage, { ok: false, code: 'desktop.forbidden_sender' });
    await expect(api.setLanguage('en')).rejects.toThrow('desktop.forbidden_sender');
  });
});
