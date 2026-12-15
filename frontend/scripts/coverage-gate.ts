// `node scripts/coverage-gate.ts <label>=<coverage-summary.json> ...`: fails when any report is under the gate.
import { existsSync, readFileSync } from 'node:fs';
import { describeResult, evaluate, type Summary } from '../tools/coverage-gate/gate.ts';

let failed = false;
const args = process.argv.slice(2);
if (args.length === 0) {
  console.error('coverage-gate: usage: coverage-gate.ts <label>=<coverage-summary.json> ...');
  failed = true;
}
for (const arg of args) {
  const [label = '', path = ''] = arg.split('=');
  if (!existsSync(path)) {
    console.error(`coverage ${label}: FAIL ${path} not found (did the tests run with coverage?)`);
    failed = true;
    continue;
  }
  const result = evaluate(JSON.parse(readFileSync(path, 'utf8')) as Summary);
  for (const line of describeResult(label, result)) console.log(line);
  if (result.failures.length > 0) failed = true;
}
process.exitCode = failed ? 1 : 0;
