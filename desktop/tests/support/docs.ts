import * as fs from 'node:fs';
import * as path from 'node:path';

/** The repository's documents, mounted read-only at /repo/docs (see docker-compose.yml). */
export function repoRoot(): string {
  return process.env['SHIPCHECK_REPO_ROOT'] ?? '/repo';
}

export function readDoc(name: string): string {
  return fs.readFileSync(path.join(repoRoot(), 'docs', name), 'utf8');
}

/** The lines of a section: from its heading line up to the next heading of any level. */
export function section(markdown: string, heading: string): string[] {
  const lines = markdown.split('\n');
  const start = lines.findIndex((line) => line.trim() === heading);
  if (start === -1) throw new Error(`heading not found: ${heading}`);
  const out: string[] = [];
  for (let i = start + 1; i < lines.length; i += 1) {
    const line = lines[i] as string;
    if (/^#{1,6} /.test(line)) break;
    out.push(line);
  }
  return out;
}

/** The cells of every table row in `lines`, header and separator rows removed. */
export function tableRows(lines: string[]): string[][] {
  const rows = lines
    .filter((line) => line.startsWith('|'))
    .map((line) =>
      line
        .slice(1, line.endsWith('|') ? -1 : undefined)
        .split('|')
        .map((cell) => cell.trim()),
    );
  return rows.filter((cells) => !cells.every((cell) => /^:?-+:?$/.test(cell))).slice(1);
}

/** The first fenced code block of `lines`. */
export function codeBlock(lines: string[]): string {
  const start = lines.findIndex((line) => line.startsWith('```'));
  const end = lines.findIndex((line, index) => index > start && line.startsWith('```'));
  if (start === -1 || end === -1) throw new Error('no code block');
  return lines.slice(start + 1, end).join('\n');
}

/** Removes the Markdown backticks around a cell. */
export function plain(cell: string): string {
  return cell.replace(/`/g, '').trim();
}
