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
