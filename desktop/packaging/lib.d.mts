export interface Pin {
  sha256: string;
  size?: number;
}
export function sha256File(file: string): Promise<string>;
export function verifyFile(file: string, pin: Pin): Promise<void>;
export function download(
  url: string,
  dest: string,
  pin: Pin,
  fetchImpl?: (
    url: string,
    init?: unknown,
  ) => Promise<{ ok: boolean; status: number; body: ReadableStream | null; headers?: { get(name: string): string | null } }>,
  options?: { delays?: number[]; timeoutMs?: number; sleep?: (ms: number) => Promise<void> },
): Promise<void>;
export const MAVEN_MIRRORS: string[];
export const RETRY_DELAYS_MS: number[];
export const MAX_WAIT_MS: number;
export function candidateUrls(url: string): string[];
export function retryAfterMs(value: unknown, now?: number): number | null;
export function parseDllNames(objdumpOutput: string): string[];
export const SYSTEM_DLL: RegExp;
export const SUPPLIED_DLL: RegExp;
export function dllClosure(
  roots: Iterable<string>,
  present: Iterable<string>,
  importsOf: (name: string) => string[],
): { needed: string[]; missing: string[] };
export function sha256Sums(entries: Array<{ name: string; sha256: string }>): string;
export function installerNames(version: string): { appImage: string; deb: string; nsis: string };
export const SUMS_FILE: string;
export interface WinIntegrityEntry {
  file: string;
  alg: string;
  value: string;
}
export function asarHeaderString(buffer: Buffer): string;
export function asarHeaderHash(buffer: Buffer): string;
export function readWinIntegrity(exeBuffer: Buffer, resedit: unknown): WinIntegrityEntry[] | undefined;
export function verifyAsarIntegrity(
  entries: WinIntegrityEntry[],
  resourcesParent: string,
  read: (path: string) => Buffer,
): Array<{ file: string; ok: boolean; reason: string }>;
export function backendJarProblem(names: string[], version: string): string | undefined;
