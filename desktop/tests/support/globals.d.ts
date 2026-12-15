import type { BackendStatus, ShipCheckDesktop } from '../../src/shared/types';

declare global {
  interface Window {
    shipcheckDesktop?: ShipCheckDesktop;
    /** Set by the fixture renderer's main.js. */
    __fixture?: { statuses: BackendStatus[]; languageRequests: string[] };
    /** Set by the fixture renderer's early.js: every `securitypolicyviolation` event. */
    __violations?: Array<{ directive: string; blocked: string; disposition: string }>;
    // Set by the fixture's probe page (what the CSP must forbid).
    __inlineRan?: boolean;
    __handlerRan?: boolean;
    __evalResult?: unknown;
    __evalError?: string;
    __functionResult?: unknown;
    __functionError?: string;
    /** Exposed by tests/harness/probe-preload.ts. */
    probe?: Record<string, string | boolean | number>;
    /** Exposed by tests/harness/raw-ipc-preload.ts. */
    rawInvoke?: (channel: string, ...args: unknown[]) => Promise<unknown>;
  }
}

export {};
