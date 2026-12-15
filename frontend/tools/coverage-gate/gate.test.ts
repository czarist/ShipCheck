import { describe, expect, it } from 'vitest';
import { type FileSummary, type Summary, describeResult, evaluate } from './gate.ts';

const measure = (covered: number, total: number) => ({
  covered,
  total,
  pct: total === 0 ? 100 : (covered / total) * 100,
});
const file = (lines: [number, number], functions: [number, number]): FileSummary => ({
  lines: measure(...lines),
  functions: measure(...functions),
});

describe('evaluate', () => {
  it('passes when lines, functions and files are all at least 80%', () => {
    const summary: Summary = {
      total: file([90, 100], [8, 10]),
      'a.ts': file([10, 10], [4, 5]),
      'b.ts': file([5, 5], [0, 0]),
    };
    const result = evaluate(summary);
    expect(result).toMatchObject({
      lines: 90,
      functions: 80,
      files: 100,
      fileCount: 2,
      failures: [],
    });
  });

  it('fails each measure on its own, and lists the files under the bar', () => {
    const summary: Summary = {
      total: file([79, 100], [7, 10]),
      'a.ts': file([1, 1], [10, 10]),
      'b.ts': file([0, 5], [1, 5]),
      'c.ts': file([1, 1], [1, 5]),
    };
    const result = evaluate(summary);
    expect(result.failures).toEqual([
      'lines 79% is below 80%',
      'functions 70% is below 80%',
      'files (classes) 33.33% is below 80%',
    ]);
    expect(result.uncoveredFiles).toEqual(['b.ts', 'c.ts']);
    expect(describeResult('app', result)).toEqual([
      'coverage app: lines 79%, functions 70%, files with >= 80% of their functions executed 33.33% (3 files)',
      'coverage app: FAIL lines 79% is below 80%',
      'coverage app: FAIL functions 70% is below 80%',
      'coverage app: FAIL files (classes) 33.33% is below 80%',
      'coverage app:   under 80% of functions: b.ts',
      'coverage app:   under 80% of functions: c.ts',
    ]);
  });

  it('fails an empty report', () => {
    const result = evaluate({ total: file([0, 0], [0, 0]) });
    expect(result.failures).toEqual(['the coverage report has no files']);
    expect(
      describeResult(
        'tools',
        evaluate({ total: file([100, 100], [10, 10]), 'x.ts': file([1, 1], [1, 1]) }),
      ),
    ).toEqual([
      'coverage tools: lines 100%, functions 100%, files with >= 80% of their functions executed 100% (1 files)',
    ]);
  });

  it('takes the minimum as a parameter', () => {
    expect(
      evaluate({ total: file([50, 100], [5, 10]), 'a.ts': file([1, 2], [1, 2]) }, 50).failures,
    ).toEqual([]);
  });
});
