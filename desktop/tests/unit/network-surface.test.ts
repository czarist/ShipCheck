// CP17, the static half (docs/desktop.md 10.1): Electron opens no listening socket besides the
// port probe and makes no request except the health check. The runtime half is in
// tests/functional/backend-lifecycle.spec.ts. This test reads the source, so a new use of a
// network API anywhere in `src/` fails here until it is reviewed.
import * as fs from 'node:fs';
import * as path from 'node:path';
import { describe, expect, it } from 'vitest';

const SRC = path.join(process.cwd(), 'src');

function sources(dir: string): string[] {
  return fs.readdirSync(dir, { withFileTypes: true }).flatMap((entry) => {
    const full = path.join(dir, entry.name);
    return entry.isDirectory() ? sources(full) : entry.name.endsWith('.ts') ? [full] : [];
  });
}

/** The code of a file without its comments (a comment may mention `listen(` freely). */
function code(file: string): string {
  return fs
    .readFileSync(file, 'utf8')
    .replace(/\/\*[\s\S]*?\*\//g, '')
    .split('\n')
    .map((line) => line.replace(/(^|[^:'"`\\])\/\/.*$/, '$1'))
    .join('\n');
}

const files = sources(SRC).map((file) => ({ name: path.relative(SRC, file).split(path.sep).join('/'), text: code(file) }));
const where = (pattern: RegExp): string[] => files.filter((file) => pattern.test(file.text)).map((file) => file.name);

describe('CP17 (static): the network surface of src/', () => {
  it('sees the source files at all', () => {
    expect(files.length).toBeGreaterThan(20);
    expect(where(/ManagedSupervisor/)).toContain('main/backend/managed.ts');
  });

  it('only the port probe listens: `.listen(` and `createServer(` appear in backend/port.ts alone', () => {
    expect(where(/\.listen\s*\(/)).toEqual(['main/backend/port.ts']);
    expect(where(/\bcreateServer\s*\(/)).toEqual(['main/backend/port.ts']);
  });

  it('the probe binds 127.0.0.1 only, exclusively, and closes at once', () => {
    const port = files.find((file) => file.name === 'main/backend/port.ts')?.text ?? '';
    expect(port).toContain("export const LOOPBACK = '127.0.0.1'");
    expect(port).toMatch(/server\.listen\(\{ host, port, exclusive: true \}/);
    expect(port).toMatch(/server\.close\(/);
    expect(port).not.toMatch(/0\.0\.0\.0|::|localhost/);
  });

  it('network modules are imported by two files only: node:net by the probe, node:http by the health client', () => {
    expect(where(/from 'node:net'|require\('node:net'\)|from 'net'/)).toEqual(['main/backend/port.ts']);
    expect(where(/from 'node:http'|require\('node:http'\)|from 'http'/)).toEqual(['main/backend/health.ts']);
    for (const module of ['https', 'http2', 'dgram', 'tls', 'dns', 'cluster', 'worker_threads']) {
      expect(where(new RegExp(`from '(node:)?${module}'|require\\('(node:)?${module}'\\)`)), module).toEqual([]);
    }
  });

  it('there is exactly one request in the code, to the health path of the supervised backend', () => {
    expect(where(/\bhttp\.request\s*\(/)).toEqual(['main/backend/health.ts']);
    const health = files.find((file) => file.name === 'main/backend/health.ts')?.text ?? '';
    expect(health.match(/\bhttp\.request\s*\(/g)).toHaveLength(1);
    expect(health).toMatch(/path: HEALTH_PATH/);
    expect(health).toMatch(/method: 'GET'/);
    expect(health).toContain("export const HEALTH_PATH = '/api/v1/health'");
    expect(health).not.toMatch(/\bhttp\.(get|createServer|Agent)\b|new http\./);
  });

  it('no other way out: fetch, XMLHttpRequest, WebSocket, Electron net, session fetch, downloads, updater', () => {
    const forbidden: [string, RegExp][] = [
      ['fetch(', /(^|[^.\w])fetch\s*\(/],
      ['.fetch(', /\.fetch\s*\(/],
      ['XMLHttpRequest', /XMLHttpRequest/],
      ['WebSocket', /WebSocket/],
      ['EventSource', /EventSource/],
      ["electron 'net'", /\bnet\.(request|fetch|connect|createConnection)\b|\{[^}]*\bnet\b[^}]*\}\s*from\s*'electron'/],
      ['net.Socket', /new net\.Socket|net\.connect|net\.createConnection/],
      ['downloadURL', /downloadURL|will-download/],
      ['autoUpdater', /autoUpdater|electron-updater/],
      ['setProxy', /setProxy|resolveProxy/],
    ];
    for (const [name, pattern] of forbidden) expect(where(pattern), name).toEqual([]);
  });

  it('child processes: spawn is in backend/process.ts, taskkill in backend/ladder.ts, nothing else', () => {
    expect(where(/from 'node:child_process'/).sort()).toEqual(['main/backend/ladder.ts', 'main/backend/process.ts']);
    expect(where(/(?<![.\w])exec(Sync)?\s*\(|(?<![.\w])spawnSync\s*\(|(?<![.\w])fork\s*\(/)).toEqual([]);
    const ladder = files.find((file) => file.name === 'main/backend/ladder.ts')?.text ?? '';
    expect(ladder).toMatch(/execFile\(/);
    expect(ladder).not.toMatch(/shell:\s*true/);
    const process = files.find((file) => file.name === 'main/backend/process.ts')?.text ?? '';
    expect(process).toMatch(/shell:\s*false/);
    expect(where(/shell:\s*true/)).toEqual([]);
  });
});
