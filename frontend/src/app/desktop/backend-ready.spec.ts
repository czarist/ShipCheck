import { Component, signal } from '@angular/core';
import { afterEach, describe, expect, it } from 'vitest';
import { createFakeDesktop, renderComponent, settle } from '../../testing/harness';
import { whenBackendReady } from './backend-ready';

afterEach(() => {
  document.body.innerHTML = '';
});

@Component({ selector: 'app-ready-host', template: '' })
class Host {
  loads = 0;
  forgets = 0;
  readonly value = signal(1);

  constructor() {
    whenBackendReady(
      () => {
        this.loads += 1;
      },
      {
        track: () => this.value(),
        forget: () => {
          this.forgets += 1;
        },
      },
    );
  }
}

@Component({ selector: 'app-plain-host', template: '' })
class PlainHost {
  loads = 0;

  constructor() {
    whenBackendReady(() => {
      this.loads += 1;
    });
  }
}

describe('whenBackendReady', () => {
  it('loads at once outside Electron, and again whenever a tracked signal changes', async () => {
    const { fixture } = await renderComponent(Host);
    expect(fixture.componentInstance.loads).toBe(1);
    fixture.componentInstance.value.set(2);
    await settle(fixture);
    expect(fixture.componentInstance.loads).toBe(2);
    expect(fixture.componentInstance.forgets).toBe(0);
  });

  it('in Electron waits for the ready status, forgets while the engine restarts and loads again when it is back', async () => {
    const desktop = createFakeDesktop();
    const { fixture } = await renderComponent(Host, { desktop });
    expect(fixture.componentInstance.loads).toBe(0);
    expect(fixture.componentInstance.forgets).toBe(1);

    desktop.emitStatus({ state: 'ready' });
    await settle(fixture);
    expect(fixture.componentInstance.loads).toBe(1);

    desktop.emitStatus({ state: 'restarting', attempt: 1 });
    await settle(fixture);
    expect(fixture.componentInstance.forgets).toBe(2);

    desktop.emitStatus({ state: 'ready' });
    await settle(fixture);
    expect(fixture.componentInstance.loads).toBe(2);
  });

  it('works without a tracked signal or a forget function', async () => {
    const desktop = createFakeDesktop();
    const { fixture } = await renderComponent(PlainHost, { desktop });
    expect(fixture.componentInstance.loads).toBe(0);
    desktop.emitStatus({ state: 'ready' });
    await settle(fixture);
    expect(fixture.componentInstance.loads).toBe(1);
    desktop.emitStatus({ state: 'restarting', attempt: 1 });
    await settle(fixture);
    expect(fixture.componentInstance.loads).toBe(1);
  });
});
