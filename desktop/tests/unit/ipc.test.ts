import { beforeEach, describe, expect, it } from 'vitest';
import { createLogger } from '../../src/main/log/logger';
import { registerIpc, type Ipc } from '../../src/main/ipc';
import { PickError, type PickKind } from '../../src/main/picker';
import type { FrameLike, IpcEventLike } from '../../src/main/electron-like';
import { CHANNELS, INVOKE_CHANNELS } from '../../src/shared/ipc';
import { FakeContents, FakeIpcMain, trustedEvent } from '../support/fake-electron';
import { FakeSupervisor } from '../support/fake-supervisor';

const CONNECTION = { baseUrl: 'http://127.0.0.1:4242/api/v1', token: 'T'.repeat(43) };

interface Rig {
  ipcMain: FakeIpcMain;
  contents: FakeContents;
  supervisor: FakeSupervisor;
  languages: string[];
  lines: string[];
  ipc: Ipc;
  getContents: { current: FakeContents | undefined };
  /** What the fake picker was asked, and what it answers next (a value, or an error to throw). */
  picks: PickKind[];
  pickAnswer: { current: string | null | Error };
}

function rig(): Rig {
  const ipcMain = new FakeIpcMain();
  const contents = new FakeContents();
  const supervisor = new FakeSupervisor();
  const languages: string[] = [];
  const lines: string[] = [];
  const getContents: { current: FakeContents | undefined } = { current: contents };
  const logger = createLogger({ sink: { append: (line) => void lines.push(line) }, level: 'debug' });
  const picks: PickKind[] = [];
  const pickAnswer: { current: string | null | Error } = { current: null };
  const ipc = registerIpc({
    ipcMain,
    getContents: () => getContents.current,
    supervisor,
    setLanguage: (tag) => void languages.push(tag),
    picker: {
      pick: async (kind) => {
        picks.push(kind);
        if (pickAnswer.current instanceof Error) throw pickAnswer.current;
        return pickAnswer.current;
      },
    },
    logger,
  });
  return { ipcMain, contents, supervisor, languages, lines, ipc, getContents, picks, pickAnswer };
}

function untrusted(contents: FakeContents, overrides: Partial<FrameLike> & { senderId?: number }): IpcEventLike {
  const frame: FrameLike = {
    url: contents.mainFrame.url,
    processId: contents.mainFrame.processId,
    routingId: contents.mainFrame.routingId,
    parent: null,
    send: () => undefined,
    ...overrides,
  };
  return { sender: { id: overrides.senderId ?? contents.id }, senderFrame: frame };
}

let t: Rig;
beforeEach(() => {
  t = rig();
});

describe('registration', () => {
  it('CP22: handles exactly the five invoke channels of the contract', () => {
    expect([...t.ipcMain.handlers.keys()].sort()).toEqual(
      [
        'shipcheck:get-connection',
        'shipcheck:pick-file',
        'shipcheck:pick-folder',
        'shipcheck:restart-backend',
        'shipcheck:set-language',
      ],
    );
    expect([...INVOKE_CHANNELS].sort()).toEqual([...t.ipcMain.handlers.keys()].sort());
  });

  it('removes the handlers on dispose', () => {
    t.ipc.dispose();
    expect(t.ipcMain.handlers.size).toBe(0);
    expect(t.ipcMain.removed.sort()).toEqual([...INVOKE_CHANNELS].sort());
  });
});

describe('get-connection', () => {
  it('returns the connection only in the ready state', async () => {
    t.supervisor.connection = CONNECTION;
    t.supervisor.status = { state: 'ready' };
    expect(await t.ipcMain.invoke(CHANNELS.getConnection, trustedEvent(t.contents))).toEqual({
      ok: true,
      value: CONNECTION,
    });
  });

  it('returns only baseUrl and token, nothing else the supervisor holds', async () => {
    t.supervisor.connection = { ...CONNECTION, extra: 'secret' } as typeof CONNECTION;
    t.supervisor.status = { state: 'ready' };
    const result = (await t.ipcMain.invoke(CHANNELS.getConnection, trustedEvent(t.contents))) as {
      value: Record<string, unknown>;
    };
    expect(Object.keys(result.value).sort()).toEqual(['baseUrl', 'token']);
  });

  it.each([
    [{ state: 'starting' }],
    [{ state: 'restarting', attempt: 1 }],
    [{ state: 'failed', code: 'backend.not_found', params: {} }],
    [{ state: 'stopping' }],
  ] as const)('is desktop.not_ready in the state %o', async (status) => {
    t.supervisor.connection = CONNECTION;
    t.supervisor.status = status;
    expect(await t.ipcMain.invoke(CHANNELS.getConnection, trustedEvent(t.contents))).toEqual({
      ok: false,
      code: 'desktop.not_ready',
    });
  });

  it('is desktop.not_ready when ready but the supervisor has no connection', async () => {
    t.supervisor.status = { state: 'ready' };
    expect(await t.ipcMain.invoke(CHANNELS.getConnection, trustedEvent(t.contents))).toEqual({
      ok: false,
      code: 'desktop.not_ready',
    });
  });
});

describe('restart-backend', () => {
  it('restarts only in the failed state', async () => {
    t.supervisor.status = { state: 'failed', code: 'backend.start_failed', params: {} };
    expect(await t.ipcMain.invoke(CHANNELS.restartBackend, trustedEvent(t.contents))).toEqual({
      ok: true,
      value: null,
    });
    expect(t.supervisor.restartCalls).toBe(1);
  });

  it.each([
    [{ state: 'starting' }],
    [{ state: 'ready' }],
    [{ state: 'restarting', attempt: 2 }],
    [{ state: 'stopping' }],
  ] as const)('is desktop.not_applicable in the state %o', async (status) => {
    t.supervisor.status = status;
    expect(await t.ipcMain.invoke(CHANNELS.restartBackend, trustedEvent(t.contents))).toEqual({
      ok: false,
      code: 'desktop.not_applicable',
    });
    expect(t.supervisor.restartCalls).toBe(0);
  });
});

describe('set-language', () => {
  it('hands a well-formed tag to main', async () => {
    expect(await t.ipcMain.invoke(CHANNELS.setLanguage, trustedEvent(t.contents), 'pt-BR')).toEqual({
      ok: true,
      value: null,
    });
    expect(t.languages).toEqual(['pt-BR']);
  });

  it.each([
    [''],
    ['x'],
    ['EN'],
    ['en_US'],
    ['en-'],
    ['en-us-<script>'],
    ['a'.repeat(36)],
    [' en'],
    ['en\n'],
    [42],
    [null],
    [undefined],
    [{ toString: () => 'en' }],
    [['en']],
  ])('refuses %j as desktop.invalid_argument', async (tag) => {
    expect(await t.ipcMain.invoke(CHANNELS.setLanguage, trustedEvent(t.contents), tag)).toEqual({
      ok: false,
      code: 'desktop.invalid_argument',
    });
    expect(t.languages).toEqual([]);
  });

  it('accepts a tag of 35 characters and refuses one of 36', async () => {
    const longest = `en-${'a'.repeat(8)}-${'b'.repeat(8)}-${'c'.repeat(8)}-${'d'.repeat(5)}`;
    expect(longest).toHaveLength(35);
    expect(await t.ipcMain.invoke(CHANNELS.setLanguage, trustedEvent(t.contents), longest)).toEqual({
      ok: true,
      value: null,
    });
    expect(await t.ipcMain.invoke(CHANNELS.setLanguage, trustedEvent(t.contents), `${longest}d`)).toEqual({
      ok: false,
      code: 'desktop.invalid_argument',
    });
    expect(t.languages).toEqual([longest]);
  });

  it('refuses a call without an argument', async () => {
    expect(await t.ipcMain.invoke(CHANNELS.setLanguage, trustedEvent(t.contents))).toEqual({
      ok: false,
      code: 'desktop.invalid_argument',
    });
  });
});

describe('pick-folder and pick-file (section 8.5)', () => {
  const channels: Array<[string, PickKind]> = [
    [CHANNELS.pickFolder, 'folder'],
    [CHANNELS.pickFile, 'file'],
  ];

  it.each(channels)('%s hands the call to the picker with its kind and returns the path', async (channel, kind) => {
    t.pickAnswer.current = '/home/me/build';
    expect(await t.ipcMain.invoke(channel, trustedEvent(t.contents))).toEqual({
      ok: true,
      value: '/home/me/build',
    });
    expect(t.picks).toEqual([kind]);
  });

  it.each(channels)('%s resolves null when the picker was cancelled', async (channel) => {
    t.pickAnswer.current = null;
    expect(await t.ipcMain.invoke(channel, trustedEvent(t.contents))).toEqual({ ok: true, value: null });
  });

  it.each(channels)('%s ignores whatever the page sends', async (channel, kind) => {
    t.pickAnswer.current = null;
    await t.ipcMain.invoke(channel, trustedEvent(t.contents), { defaultPath: '/etc', properties: ['multiSelections'] }, 'x');
    expect(t.picks).toEqual([kind]);
  });

  it.each([
    ['desktop.busy'],
    ['desktop.not_applicable'],
    ['desktop.dialog_failed'],
  ])('carries the code %s of a refused pick', async (code) => {
    t.pickAnswer.current = new PickError(code);
    expect(await t.ipcMain.invoke(CHANNELS.pickFolder, trustedEvent(t.contents))).toEqual({
      ok: false,
      code,
    });
  });

  it('turns an unexpected error into desktop.dialog_failed and logs only its class, never a path from its message or stack', async () => {
    class NativeError extends Error {
      override name = 'NativeError';
    }
    t.pickAnswer.current = new NativeError('cannot read /home/dev/secret-folder-4711/game.zip');
    expect(await t.ipcMain.invoke(CHANNELS.pickFile, trustedEvent(t.contents))).toEqual({
      ok: false,
      code: 'desktop.dialog_failed',
    });
    const line = t.lines.find((candidate) => candidate.includes('pick failed')) as string;
    expect(line).toContain('kind=file');
    expect(line).toContain('reason=dialog_error');
    expect(line).toContain('error=NativeError');
    const everything = t.lines.join('\n');
    expect(everything).not.toContain('secret-folder-4711');
    expect(everything).not.toContain('game.zip');
    expect(everything).not.toContain('cannot read');
    expect(everything).not.toMatch(/\bat .*\(.*:\d+:\d+\)/); // no stack frame
  });
});

describe('sender check (section 4.3)', () => {
  const forbidden = { ok: false, code: 'desktop.forbidden_sender' };

  async function everyChannel(event: IpcEventLike): Promise<unknown[]> {
    t.supervisor.status = { state: 'failed', code: 'backend.start_failed', params: {} };
    t.supervisor.connection = CONNECTION;
    const results: unknown[] = [];
    for (const channel of INVOKE_CHANNELS) {
      results.push(await t.ipcMain.invoke(channel, event, 'en'));
    }
    return results;
  }

  const cases: Array<[string, (contents: FakeContents) => IpcEventLike]> = [
    ['another webContents', (c) => untrusted(c, { senderId: c.id + 1 })],
    ['a sub frame', (c) => untrusted(c, { parent: c.mainFrame })],
    ['another process', (c) => untrusted(c, { processId: c.mainFrame.processId + 1 })],
    ['another routing id', (c) => untrusted(c, { routingId: c.mainFrame.routingId + 1 })],
    ['an http page', (c) => untrusted(c, { url: 'http://127.0.0.1:4242/' })],
    ['a file page', (c) => untrusted(c, { url: 'file:///C:/evil.html' })],
    ['another app host', (c) => untrusted(c, { url: 'app://evil/index.html' })],
    ['a lookalike host', (c) => untrusted(c, { url: 'app://shipcheck.evil.example/index.html' })],
    ['userinfo in the URL', (c) => untrusted(c, { url: 'app://shipcheck@evil/index.html' })],
    ['an about:blank page', (c) => untrusted(c, { url: 'about:blank' })],
    ['a missing frame', (c) => ({ sender: { id: c.id }, senderFrame: null })],
  ];

  it.each(cases)('rejects %s on every channel and does nothing', async (_name, make) => {
    const results = await everyChannel(make(t.contents));
    expect(results).toEqual(Array(5).fill(forbidden));
    expect(t.supervisor.restartCalls).toBe(0);
    expect(t.languages).toEqual([]);
    expect(t.picks).toEqual([]);
    expect(t.lines.filter((line) => line.includes('IPC from an untrusted sender'))).toHaveLength(5);
  });

  it('rejects everything once the window is destroyed', async () => {
    t.contents.destroyed = true;
    expect(await everyChannel(trustedEvent(t.contents))).toEqual(Array(5).fill(forbidden));
  });

  it('rejects everything while there is no window', async () => {
    const event = trustedEvent(t.contents);
    t.getContents.current = undefined;
    expect(await everyChannel(event)).toEqual(Array(5).fill(forbidden));
  });

  it('logs the URL of the sender without its query string', async () => {
    await everyChannel(untrusted(t.contents, { url: 'https://evil.example/page?token=abc#frag' }));
    const line = t.lines.find((candidate) => candidate.includes('untrusted sender')) as string;
    expect(line).toContain('https://evil.example/page');
    expect(line).not.toContain('token=abc');
    expect(line).not.toContain('frag');
  });
});

describe('pushes to the renderer', () => {
  it('sends the status and the language request on the fixed channels, to the main frame', () => {
    t.ipc.sendStatus({ state: 'restarting', attempt: 2 });
    t.ipc.sendLanguageRequested('pt-BR');
    expect(t.contents.mainFrame.sent).toEqual([
      { channel: CHANNELS.backendStatus, args: [{ state: 'restarting', attempt: 2 }] },
      { channel: CHANNELS.languageRequested, args: ['pt-BR'] },
    ]);
  });

  it('does nothing without a window or with a destroyed one', () => {
    t.contents.destroyed = true;
    t.ipc.sendStatus({ state: 'ready' });
    t.getContents.current = undefined;
    t.ipc.sendStatus({ state: 'ready' });
    t.ipc.sendLanguageRequested('en');
    expect(t.contents.mainFrame.sent).toEqual([]);
  });

  it('swallows a failed send (frame disposed) and logs it at debug level', () => {
    t.contents.mainFrame.throwOnSend = true;
    expect(() => t.ipc.sendStatus({ state: 'ready' })).not.toThrow();
    expect(t.lines.some((line) => line.includes('send to renderer failed'))).toBe(true);
  });
});
