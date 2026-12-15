// The coverage gate of docs/testing.md "Coverage gate" for the frontend: at least 80% of lines, of functions
// (methods) and of "classes" (files with at least 80% of their functions executed). Reads the
// `coverage-summary.json` that the runner writes (Istanbul json-summary format).

export interface Measure {
  readonly total: number;
  readonly covered: number;
  readonly pct: number;
}

export interface FileSummary {
  readonly lines: Measure;
  readonly functions: Measure;
}

export type Summary = Readonly<Record<string, FileSummary>> & { readonly total: FileSummary };

export interface GateResult {
  readonly lines: number;
  readonly functions: number;
  readonly files: number;
  readonly fileCount: number;
  readonly uncoveredFiles: string[];
  readonly failures: string[];
}

const MINIMUM = 80;

const round = (value: number): number => Math.round(value * 100) / 100;

export function evaluate(summary: Summary, minimum: number = MINIMUM): GateResult {
  const files = Object.entries(summary).filter(([name]) => name !== 'total');
  const covered = files.filter(([, file]) => file.functions.pct >= minimum);
  const uncoveredFiles = files
    .filter(([, file]) => file.functions.pct < minimum)
    .map(([name]) => name)
    .sort();
  const fileShare = files.length === 0 ? 0 : (covered.length / files.length) * 100;
  const result = {
    lines: round(summary.total.lines.pct),
    functions: round(summary.total.functions.pct),
    files: round(fileShare),
    fileCount: files.length,
    uncoveredFiles,
  };
  const failures: string[] = [];
  if (files.length === 0) failures.push('the coverage report has no files');
  if (result.lines < minimum) failures.push(`lines ${result.lines}% is below ${minimum}%`);
  if (result.functions < minimum)
    failures.push(`functions ${result.functions}% is below ${minimum}%`);
  if (files.length > 0 && result.files < minimum)
    failures.push(`files (classes) ${result.files}% is below ${minimum}%`);
  return { ...result, failures };
}

export function describeResult(label: string, result: GateResult): string[] {
  const lines = [
    `coverage ${label}: lines ${result.lines}%, functions ${result.functions}%, files with >= 80% of their functions executed ${result.files}% (${result.fileCount} files)`,
  ];
  for (const failure of result.failures) lines.push(`coverage ${label}: FAIL ${failure}`);
  if (result.failures.length > 0)
    for (const file of result.uncoveredFiles)
      lines.push(`coverage ${label}:   under 80% of functions: ${file}`);
  return lines;
}
