export interface CoverageCounts {
  total: number;
  covered: number;
}

export interface FileSummary {
  lines: CoverageCounts;
  functions: CoverageCounts;
}

export interface GateResult {
  lines: number;
  functions: number;
  files: number;
  fileCount: number;
  weak: Array<{ file: string; functions: number; lines: number }>;
  ok: boolean;
}

export const THRESHOLD: number;
export function evaluate(summary: Record<string, FileSummary>, threshold?: number): GateResult;
