import { TestBed } from '@angular/core/testing';
import { describe, expect, it } from 'vitest';
import { SESSION_TOKEN, configureHarness, createFakeDesktop } from '../../testing/harness';
import { BackendNotReadyError, DesktopBridge } from './desktop-bridge';

describe('DesktopBridge outside Electron', () => {
  it('is inert: always ready, no connection, nothing to call', async () => {
    configureHarness();
    const bridge = TestBed.inject(DesktopBridge);
    expect(bridge.available).toBe(false);
    expect(bridge.incompatible).toBe(false);
    expect(bridge.ready()).toBe(true);
    expect(bridge.status()).toBeNull();
    await expect(bridge.getConnection()).rejects.toBeInstanceOf(BackendNotReadyError);
    await expect(bridge.restartBackend()).resolves.toBeUndefined();
    await expect(bridge.setLanguage('pt-BR')).resolves.toBeUndefined();
    expect(bridge.onLanguageRequested(() => undefined)()).toBeUndefined();
  });
});

describe('DesktopBridge with an unknown preload API version', () => {
  it('refuses it: incompatible, not available, and it subscribes to nothing', async () => {
    const desktop = createFakeDesktop({ apiVersion: 2 });
    configureHarness({ desktop });
    const bridge = TestBed.inject(DesktopBridge);
    expect(bridge.available).toBe(false);
    expect(bridge.incompatible).toBe(true);
    expect(desktop.statusListeners.size).toBe(0);
    await expect(bridge.getConnection()).rejects.toThrow('no desktop shell');
    await bridge.setLanguage('en');
    await bridge.restartBackend();
    expect(desktop.setLanguage).not.toHaveBeenCalled();
    expect(desktop.restartBackend).not.toHaveBeenCalled();
    expect(desktop.languageListeners.size).toBe(0);
    bridge.onLanguageRequested(() => undefined);
    expect(desktop.languageListeners.size).toBe(0);
  });
});

describe('DesktopBridge in Electron', () => {
  it('follows the backend status and is ready only when it is ready', () => {
    const desktop = createFakeDesktop();
    configureHarness({ desktop });
    const bridge = TestBed.inject(DesktopBridge);
    expect(bridge.available).toBe(true);
    expect(bridge.ready()).toBe(false);
    desktop.emitStatus({ state: 'starting' });
    expect(bridge.status()).toEqual({ state: 'starting' });
    expect(bridge.ready()).toBe(false);
    desktop.emitStatus({ state: 'ready' });
    expect(bridge.ready()).toBe(true);
    desktop.emitStatus({ state: 'restarting', attempt: 1 });
    expect(bridge.ready()).toBe(false);
    desktop.emitStatus({ state: 'stopping' });
    expect(bridge.ready()).toBe(false);
  });

  it('refuses a connection until the backend is ready, then hands out the base URL and token', async () => {
    const desktop = createFakeDesktop();
    configureHarness({ desktop });
    const bridge = TestBed.inject(DesktopBridge);
    await expect(bridge.getConnection()).rejects.toThrow('not ready');
    expect(desktop.getBackendConnection).not.toHaveBeenCalled();
    desktop.emitStatus({ state: 'ready' });
    await expect(bridge.getConnection()).resolves.toEqual({
      baseUrl: 'http://127.0.0.1:18080/api/v1',
      token: SESSION_TOKEN,
    });
  });

  it('keeps the connection in memory while ready, and drops it as soon as the backend is not ready', async () => {
    const desktop = createFakeDesktop();
    configureHarness({ desktop });
    const bridge = TestBed.inject(DesktopBridge);
    desktop.emitStatus({ state: 'ready' });
    await bridge.getConnection();
    await bridge.getConnection();
    expect(desktop.getBackendConnection).toHaveBeenCalledTimes(1);

    desktop.emitStatus({ state: 'restarting', attempt: 1 });
    desktop.emitStatus({ state: 'ready' });
    await bridge.getConnection();
    expect(desktop.getBackendConnection).toHaveBeenCalledTimes(2);
  });

  it('turns a refusal of the shell into BackendNotReadyError and asks again next time', async () => {
    const desktop = createFakeDesktop();
    configureHarness({ desktop });
    const bridge = TestBed.inject(DesktopBridge);
    desktop.emitStatus({ state: 'ready' });
    desktop.getBackendConnection.mockRejectedValueOnce(new Error('backend is not ready'));
    await expect(bridge.getConnection()).rejects.toThrow(
      'Backend connection is not available: backend is not ready',
    );
    desktop.getBackendConnection.mockRejectedValueOnce('oops');
    await expect(bridge.getConnection()).rejects.toThrow('rejected');
    await expect(bridge.getConnection()).resolves.toMatchObject({ token: SESSION_TOKEN });
    expect(desktop.getBackendConnection).toHaveBeenCalledTimes(3);
  });

  it('passes restart, language and menu requests to the shell, and stops listening when destroyed', async () => {
    const desktop = createFakeDesktop();
    configureHarness({ desktop });
    const bridge = TestBed.inject(DesktopBridge);
    await bridge.restartBackend();
    await bridge.setLanguage('pt-BR');
    expect(desktop.restartBackend).toHaveBeenCalledTimes(1);
    expect(desktop.setLanguage).toHaveBeenCalledWith('pt-BR');

    const requested: string[] = [];
    const stop = bridge.onLanguageRequested((tag) => requested.push(tag));
    desktop.requestLanguage('en');
    stop();
    desktop.requestLanguage('pt-BR');
    expect(requested).toEqual(['en']);

    expect(desktop.statusListeners.size).toBe(1);
    TestBed.resetTestingModule();
    expect(desktop.statusListeners.size).toBe(0);
  });
});

describe('DesktopBridge system choosers (F3, docs/desktop.md 4.1 and 4.2)', () => {
  const bridgeOf = (desktop = createFakeDesktop()) => {
    configureHarness({ desktop });
    return { desktop, bridge: TestBed.inject(DesktopBridge) };
  };

  it('are offered only by a shell that has both functions', () => {
    expect(bridgeOf().bridge.canPick).toBe(true);
    TestBed.resetTestingModule();
    const old = createFakeDesktop();
    Reflect.deleteProperty(old, 'pickFile');
    expect(bridgeOf(old).bridge.canPick).toBe(false);
    TestBed.resetTestingModule();
    configureHarness();
    expect(TestBed.inject(DesktopBridge).canPick).toBe(false);
    TestBed.resetTestingModule();
    expect(bridgeOf(createFakeDesktop({ apiVersion: 2 })).bridge.canPick).toBe(false);
  });

  it('return the chosen path, or cancelled when the user closes the chooser', async () => {
    const { desktop, bridge } = bridgeOf();
    await expect(bridge.pickFolder()).resolves.toEqual({
      kind: 'chosen',
      path: '/home/dev/builds/chosen',
    });
    await expect(bridge.pickFile()).resolves.toEqual({
      kind: 'chosen',
      path: '/home/dev/builds/chosen.zip',
    });
    desktop.pickFolder.mockResolvedValueOnce(null);
    desktop.pickFile.mockResolvedValueOnce(null);
    await expect(bridge.pickFolder()).resolves.toEqual({ kind: 'cancelled' });
    await expect(bridge.pickFile()).resolves.toEqual({ kind: 'cancelled' });
  });

  it('pass on the codes the shell documents and turn every other failure into desktop.dialog_failed', async () => {
    const { desktop, bridge } = bridgeOf();
    for (const code of ['desktop.busy', 'desktop.not_applicable', 'desktop.dialog_failed']) {
      desktop.pickFolder.mockRejectedValueOnce(new Error(code));
      await expect(bridge.pickFolder()).resolves.toEqual({ kind: 'failed', code });
    }
    desktop.pickFile.mockRejectedValueOnce(new Error('something else'));
    await expect(bridge.pickFile()).resolves.toEqual({
      kind: 'failed',
      code: 'desktop.dialog_failed',
    });
    desktop.pickFile.mockRejectedValueOnce('not an Error');
    await expect(bridge.pickFile()).resolves.toEqual({
      kind: 'failed',
      code: 'desktop.dialog_failed',
    });
  });

  it('never return a path that is not a non-empty string', async () => {
    const { desktop, bridge } = bridgeOf();
    for (const value of ['', 42, { path: '/x' }, undefined, ['/x']]) {
      desktop.pickFolder.mockResolvedValueOnce(value as never);
      await expect(bridge.pickFolder()).resolves.toEqual({
        kind: 'failed',
        code: 'desktop.dialog_failed',
      });
    }
  });

  it('do nothing in a plain browser or with a shell that has no chooser', async () => {
    configureHarness();
    await expect(TestBed.inject(DesktopBridge).pickFile()).resolves.toEqual({
      kind: 'failed',
      code: 'desktop.dialog_failed',
    });
    TestBed.resetTestingModule();
    const old = createFakeDesktop();
    Reflect.deleteProperty(old, 'pickFolder');
    const { bridge } = bridgeOf(old);
    await expect(bridge.pickFolder()).resolves.toEqual({
      kind: 'failed',
      code: 'desktop.dialog_failed',
    });
    expect(old.pickFile).not.toHaveBeenCalled();
  });
});
