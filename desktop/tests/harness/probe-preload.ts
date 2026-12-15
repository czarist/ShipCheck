// Test-only preload (bundled to dist-test/probe-preload.cjs): reports what a sandboxed preload can
// reach, so a test can prove the window really runs with `sandbox: true` semantics. It exposes the
// findings as `window.probe`; it is never part of the shipped app.
import { contextBridge } from 'electron';

const findings: Record<string, string | boolean | number> = {};

function attempt(name: string, probe: () => string | boolean | number): void {
  try {
    findings[name] = probe();
  } catch (error) {
    findings[name] = `error: ${String(error)}`;
  }
}

attempt('sandboxed', () => (process as unknown as { sandboxed?: boolean }).sandboxed === true);
attempt('contextIsolated', () => (process as unknown as { contextIsolated?: boolean }).contextIsolated === true);
attempt('processType', () => String(process.type));
// A sandboxed preload has a tiny `require`: electron and a few safe built-ins, no `fs`.
attempt('requireFs', () => typeof require('fs').readFileSync);
attempt('requireChildProcess', () => typeof require('child_process').exec);
attempt('requireOs', () => typeof require('os').homedir);
attempt('requirePath', () => typeof require('path').join);

contextBridge.exposeInMainWorld('probe', findings);
