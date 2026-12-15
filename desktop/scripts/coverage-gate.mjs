// The coverage gate of docs/testing.md: lines, functions and files must each be at least 80%.
// A file counts as covered when some of its code ran and at least 80% of its functions ran
// (a file without functions only needs executed lines). Reads the vitest `json-summary` report.
import { readFileSync } from 'node:fs';
import { pathToFileURL } from 'node:url';

export const THRESHOLD = 80;

const pct = (covered, total) => (total === 0 ? 100 : (covered / total) * 100);

export function evaluate(summary, threshold = THRESHOLD) {
  let lineTotal = 0;
  let lineCovered = 0;
  let functionTotal = 0;
  let functionCovered = 0;
  let fileCount = 0;
  let fileCovered = 0;
  const weak = [];
  for (const [file, data] of Object.entries(summary)) {
    if (file === 'total') continue;
    fileCount += 1;
    lineTotal += data.lines.total;
    lineCovered += data.lines.covered;
    functionTotal += data.functions.total;
    functionCovered += data.functions.covered;
    const functionPct = pct(data.functions.covered, data.functions.total);
    const ran = data.functions.total === 0 ? data.lines.covered > 0 : data.functions.covered > 0;
    if (ran && functionPct >= threshold) fileCovered += 1;
    else weak.push({ file, functions: functionPct, lines: pct(data.lines.covered, data.lines.total) });
  }
  const result = {
    lines: pct(lineCovered, lineTotal),
    functions: pct(functionCovered, functionTotal),
    files: pct(fileCovered, fileCount),
    fileCount,
    weak,
  };
  result.ok = result.lines >= threshold && result.functions >= threshold && result.files >= threshold;
  return result;
}

function main(argv) {
  const report = argv[2] ?? 'coverage/coverage-summary.json';
  const result = evaluate(JSON.parse(readFileSync(report, 'utf8')));
  const row = (name, value) => `  ${name.padEnd(10)} ${value.toFixed(2).padStart(7)} %  (minimum ${THRESHOLD} %)`;
  console.log(`coverage gate (${result.fileCount} files)`);
  console.log(row('lines', result.lines));
  console.log(row('functions', result.functions));
  console.log(row('files', result.files));
  for (const entry of result.weak) {
    console.log(`  below the file rule: ${entry.file} (functions ${entry.functions.toFixed(1)} %, lines ${entry.lines.toFixed(1)} %)`);
  }
  console.log(result.ok ? 'coverage gate: ok' : 'coverage gate: FAILED');
  process.exit(result.ok ? 0 : 1);
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  main(process.argv);
}
