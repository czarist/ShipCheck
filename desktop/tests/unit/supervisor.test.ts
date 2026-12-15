import { describe, expect, it, vi } from 'vitest';
import {
  CONFIG_INVALID_STATUS,
  Listeners,
  NOT_FOUND_STATUS,
  NotConfiguredSupervisor,
} from '../../src/main/supervisor';
import type { BackendStatus } from '../../src/shared/types';

describe('Listeners', () => {
  it('calls every listener with the value, in order', () => {
    const list = new Listeners<number>();
    const seen: string[] = [];
    list.add((value) => seen.push(`a${value}`));
    list.add((value) => seen.push(`b${value}`));
    list.emit(1);
    expect(seen).toEqual(['a1', 'b1']);
  });

  it('stops calling a listener after it is removed', () => {
    const list = new Listeners<number>();
    const listener = vi.fn();
    const remove = list.add(listener);
    remove();
    remove(); // idempotent
    list.emit(1);
    expect(listener).not.toHaveBeenCalled();
  });

  it('a listener removed during an emit does not break the iteration', () => {
    const list = new Listeners<number>();
    const second = vi.fn();
    let removeSecond: () => void = () => undefined;
    list.add(() => removeSecond());
    removeSecond = list.add(second);
    expect(() => list.emit(1)).not.toThrow();
    list.emit(2);
    expect(second).toHaveBeenCalledTimes(1); // the snapshot of the first emit still held it
  });
});

describe('NotConfiguredSupervisor (D1 stub, section 2.1 mode none)', () => {
  it('starts as starting and reports backend.not_found once started', async () => {
    const supervisor = new NotConfiguredSupervisor();
    expect(supervisor.mode).toBe('none');
    expect(supervisor.getStatus()).toEqual({ state: 'starting' });

    const seen: BackendStatus[] = [];
    supervisor.onStatus((status) => seen.push(status));
    await supervisor.start();
    expect(supervisor.getStatus()).toEqual({ state: 'failed', code: 'backend.not_found', params: {} });
    expect(seen).toEqual([NOT_FOUND_STATUS]);
  });

  it('has no connection and no origin', async () => {
    const supervisor = new NotConfiguredSupervisor();
    await supervisor.start();
    expect(supervisor.getConnection()).toBeUndefined();
    expect(supervisor.getOrigin()).toBeUndefined();
  });

  it('restart goes through starting, so the same failure again is still a change (regression: a_failed_restart_that_fails_again_with_the_same_code_never_reached_the_page)', async () => {
    const supervisor = new NotConfiguredSupervisor();
    const seen: BackendStatus[] = [];
    supervisor.onStatus((status) => seen.push(status));
    await supervisor.start();
    await supervisor.restart();
    expect(seen).toEqual([NOT_FOUND_STATUS, { state: 'starting' }, NOT_FOUND_STATUS]);
  });

  it('prepare has nothing to prepare', async () => {
    const supervisor = new NotConfiguredSupervisor();
    await expect(supervisor.prepare()).resolves.toBeUndefined();
    expect(supervisor.getStatus()).toEqual({ state: 'starting' });
  });

  it('can carry another failure and mode: the invalid configuration of section 2.1', async () => {
    const supervisor = new NotConfiguredSupervisor(CONFIG_INVALID_STATUS, 'invalid');
    expect(supervisor.mode).toBe('invalid');
    await supervisor.start();
    expect(supervisor.getStatus()).toEqual({ state: 'failed', code: 'backend.config_invalid', params: {} });
  });

  it('stop reports stopping and starts nothing', async () => {
    const supervisor = new NotConfiguredSupervisor();
    await supervisor.stop('quit');
    expect(supervisor.getStatus()).toEqual({ state: 'stopping' });
  });

  it('unsubscribes status listeners and never reports an origin change', async () => {
    const supervisor = new NotConfiguredSupervisor();
    const status = vi.fn();
    const origin = vi.fn();
    supervisor.onStatus(status)();
    supervisor.onOriginChange(origin);
    await supervisor.start();
    await supervisor.restart();
    await supervisor.stop('quit');
    expect(status).not.toHaveBeenCalled();
    expect(origin).not.toHaveBeenCalled();
  });

  it('NOT_FOUND_STATUS is the failure code of the contract (section 7)', () => {
    expect(NOT_FOUND_STATUS).toEqual({ state: 'failed', code: 'backend.not_found', params: {} });
  });
});
