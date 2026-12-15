// Types of scripts/external-check.mjs, for the unit tests (tsc does not read the .mjs).
export const ORIGIN: string;
export const CONTRACT: Readonly<{ PORT_MAX: number; START_TIMEOUT_MS: number; URL_MAX_CHARS: number; EXTERNAL_TOKEN_MAX_CHARS: number }>;
export const VAR_URL: string;
export const VAR_TOKEN: string;
export const VAR_COMMAND: string;
export const VAR_RENDERER_DIR: string;
export const VAR_APP_DIR: string;
export const VAR_READY_MS: string;
export const VAR_PAGE_MS: string;
export const VAR_LAUNCH_MS: string;

export type ResultKey =
  | 'ok'
  | 'internal_error'
  | 'config_invalid'
  | 'electron_failed'
  | 'backend_unreachable'
  | 'backend_not_ready'
  | 'backend_mismatch'
  | 'token_rejected'
  | 'host_refused'
  | 'origin_refused'
  | 'page_call_failed'
  | 'page_call_missing'
  | 'preflight_mismatch';

export interface ResultEntry {
  readonly key: ResultKey;
  readonly exit: number;
  readonly meaning: string;
}
export const RESULTS: readonly ResultEntry[];
export const EXIT: Readonly<Record<ResultKey, number>>;
export const DEFAULTS: Readonly<{ readyMs: number; pageMs: number; launchMs: number }>;
export const BUDGET_MIN_MS: number;
export const BUDGET_MAX_MS: number;
export const CHROMIUM_FLAGS: readonly string[];

export interface BackendTarget {
  origin: string;
  hostname: string;
  port: number;
}
export function parseBackendUrl(raw: unknown): BackendTarget | undefined;
export function isValidToken(token: unknown): boolean;

export interface CheckConfig extends BackendTarget {
  token: string;
  appDir: string;
  rendererDir: string;
  readyMs: number;
  pageMs: number;
  launchMs: number;
  electronEnv: Record<string, string>;
}
export type ParsedConfig = { ok: true; config: CheckConfig } | { ok: false; problems: string[] };
export function parseConfig(env: Readonly<Record<string, string | undefined>>, defaults: { appDir: string }): ParsedConfig;
export function checkApp(config: Pick<CheckConfig, 'appDir' | 'rendererDir'>, fsApi?: { existsSync(path: string): boolean }): string[];

export function redact(text: string, token: string | undefined): string;
export interface Reporter {
  info(line: string): void;
  fail(line: string): void;
  tail(lines: readonly string[]): void;
}
export function createReporter(options: { out(text: string): void; err(text: string): void; token: string | undefined }): Reporter;
export interface RedactingWriter {
  write(chunk: string | Uint8Array): void;
  flush(): void;
}
export function createRedactingWriter(write: (text: string) => void, token: string | undefined): RedactingWriter;
export interface WritableLike {
  write: (chunk: string | Uint8Array, encoding?: unknown, callback?: unknown) => boolean;
}
export interface OutputGuard {
  out(text: string): void;
  err(text: string): void;
  flush(): void;
}
export function guardOutput(proc: { stdout: WritableLike; stderr: WritableLike }, token: string | undefined): OutputGuard;
export interface CrashProcess {
  on(event: 'uncaughtException' | 'unhandledRejection', listener: (error: unknown) => void): unknown;
}
export function installCrashHandlers(options: { proc: CrashProcess; reporter: Reporter; exit(code: number): void }): void;

export function reasonOf(error: unknown): string;

export type HttpResult =
  | { ok: true; status: number; headers: Record<string, string | string[] | undefined>; body: string }
  | { ok: false; reason: string };
export interface HttpRequestOptions {
  hostname: string;
  port: number;
  method: string;
  path: string;
  headers?: Record<string, string>;
  timeoutMs?: number;
}
export type Requester = (options: HttpRequestOptions) => Promise<HttpResult>;
export const httpRequest: Requester;

export type Answer =
  | { kind: 'network'; reason: string }
  | {
      kind: 'http';
      status: number;
      code: string | undefined;
      state: string | undefined;
      allowOrigin: string | undefined;
      allowMethods: string | undefined;
      allowHeaders: string | undefined;
    };
export function describeAnswer(result: HttpResult): Answer;
export interface HealthProbe {
  phase1: Answer;
  phase2?: Answer;
}
export function probeHealth(config: CheckConfig, request: Requester): Promise<HealthProbe>;
export type PreflightProbe = Answer & { ok: boolean };
export function probePreflight(config: CheckConfig, request: Requester): Promise<PreflightProbe>;

export interface Verdict {
  key: ResultKey;
  exit: number;
  detail: string;
}
export function verdict(key: ResultKey, detail: string): Verdict;
export function classifyHealthProbe(probe: HealthProbe, config: CheckConfig): Verdict | undefined;
export function classifyPreflight(pre: PreflightProbe, config: CheckConfig): Verdict | undefined;

export type BackendStatus =
  | { state: 'starting' }
  | { state: 'ready' }
  | { state: 'restarting'; attempt: number }
  | { state: 'failed'; code: string; params?: Record<string, string | number | boolean> }
  | { state: 'stopping' };
export type ShellOutcome =
  | { kind: 'status'; status: BackendStatus }
  | { kind: 'timeout'; last?: BackendStatus }
  | { kind: 'no_api' };
export type PageOutcome =
  | { kind: 'response'; status: number; pageOrigin: string; code?: string }
  | { kind: 'failed'; error: string }
  | { kind: 'none' };
export function verdictForShell(shell: ShellOutcome, probe: HealthProbe, config: CheckConfig): Verdict;
export function verdictForPage(page: PageOutcome, pre: PreflightProbe, config: CheckConfig): Verdict;

export interface Driver {
  waitForShell(ms: number): Promise<ShellOutcome>;
  observePageHealth(ms: number): Promise<PageOutcome>;
  logTail(): Promise<string[]>;
  close(): Promise<void>;
}
export interface RunDeps {
  open(config: CheckConfig): Promise<Driver>;
  request: Requester;
  reporter: Reporter;
}
export function runCheck(config: CheckConfig, deps: RunDeps): Promise<number>;

export function isHealthUrl(url: string, origin: string): boolean;
export function originOfPage(url: string): string;
export function lastLines(text: string, count: number): string[];
export function openWithPlaywright(config: CheckConfig): Promise<Driver>;

export interface MainIo {
  out?(text: string): void;
  err?(text: string): void;
  fs?: { existsSync(path: string): boolean };
  open?(config: CheckConfig): Promise<Driver>;
  request?: Requester;
}
export function main(env: Readonly<Record<string, string | undefined>>, io?: MainIo): Promise<number>;
export function runCli(
  proc: { stdout: WritableLike; stderr: WritableLike; exit(code: number): unknown; on: CrashProcess['on'] },
  env: Readonly<Record<string, string | undefined>>,
  run?: (env: Readonly<Record<string, string | undefined>>, io: MainIo) => Promise<number>,
): Promise<void>;
