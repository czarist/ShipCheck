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
  fetchImpl?: (url: string, init?: unknown) => Promise<{ ok: boolean; status: number; body: ReadableStream | null }>,
): Promise<void>;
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
