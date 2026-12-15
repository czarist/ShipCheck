import { effect, inject, untracked } from '@angular/core';
import { DesktopBridge } from './desktop-bridge';

/**
 * Runs `load` when API calls may go out, and again whenever its signals change (`track` reads them) or the
 * backend becomes ready again after a restart; runs `forget` while it is not ready. Outside Electron the
 * backend is always ready. Call it in an injection context (a constructor).
 */
export function whenBackendReady(
  load: () => void,
  options: { track?: () => unknown; forget?: () => void } = {},
): void {
  const desktop = inject(DesktopBridge);
  effect(() => {
    const ready = desktop.ready();
    options.track?.();
    if (ready) untracked(load);
    else if (options.forget) untracked(options.forget);
  });
}
