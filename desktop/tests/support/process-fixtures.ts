// Real-process fixtures for the lifecycle tests (docs/desktop.md 10.1, DECISIONS.md #25 point 5):
// a workspace that runs the fake backend (tests/fixtures/fake-backend/backend.cjs) under a unique
// marker, reads back what the fake saw, lists the processes that carry the marker, and builds the
// packaged layout of section 2.6 with a `java` that is the fake. Nothing here starts the real
// backend or PostgreSQL.
import { execFileSync } from 'node:child_process';
import * as fs from 'node:fs';
import * as os from 'node:os';
import * as path from 'node:path';

export const FAKE_BACKEND_SCRIPT = path.join(process.cwd(), 'tests', 'fixtures', 'fake-backend', 'backend.cjs');

/** What `FAKE_BACKEND` may carry; every member is read by backend.cjs. */
export interface FakeBehavior {
  startDelayMs?: number;
  healthDownMs?: number;
  neverUp?: boolean;
  failFirstSpawns?: number;
  failExitCode?: number;
  crashSpawns?: number[];
  crashMode?: 'exit0' | 'exit1' | 'exit78' | 'exit69' | 'sigkill';
  crashAfterReadyMs?: number;
  ignoreStdinEof?: boolean;
  ignoreSigterm?: boolean;
  postgres?: boolean;
  postgresIgnoresTerm?: boolean;
  printToken?: boolean;
  floodBytes?: number;
  cacheable?: boolean;
  squatter?: boolean;
  healthWithoutToken?: boolean;
  rejectValidToken?: boolean;
  settingsMarker?: string;
  /** Where the fake listens: 127.0.0.1 (default) or another loopback address (127.0.0.2 stands for a Compose service name). */
  listenHost?: string;
}

export interface FakeInfo {
  spawn: number;
  pid: number;
  ppid: number;
  argv: string[];
  cwd: string;
  address: { address: string; family: string; port: number } | null;
  envNames: string[];
  env: Record<string, string | null>;
  tokenLength: number;
  token: string | null;
}

export interface FakeRequest {
  spawn: number;
  method: string;
  url: string;
  host: string;
  origin: string | null;
  auth: 'none' | 'valid' | 'invalid';
  remote: string;
  local: string;
}

export interface ProcessRow {
  pid: number;
  ppid: number;
  pgid: number;
  stat: string;
  args: string;
}

const sleep = (ms: number): Promise<void> => new Promise((resolve) => setTimeout(resolve, ms));

/** Polls until `check` returns a value other than undefined/false; throws with `what` on timeout. */
export async function waitFor<T>(
  check: () => T | undefined | false | Promise<T | undefined | false>,
  what: string,
  timeoutMs = 20_000,
  intervalMs = 50,
): Promise<T> {
  const deadline = Date.now() + timeoutMs;
  for (;;) {
    const value = await check();
    if (value !== undefined && value !== false) return value;
    if (Date.now() >= deadline) throw new Error(`timed out after ${timeoutMs} ms waiting for ${what}`);
    await sleep(intervalMs);
  }
}

/** Every process on the machine (the container), zombies included; `stat` starts with Z for them. */
export function listProcesses(): ProcessRow[] {
  const text = execFileSync('ps', ['-eo', 'pid=,ppid=,pgid=,stat=,args='], { encoding: 'utf8' });
  const rows: ProcessRow[] = [];
  for (const line of text.split('\n')) {
    const match = /^\s*(\d+)\s+(\d+)\s+(\d+)\s+(\S+)\s+(.*)$/.exec(line);
    if (match) {
      rows.push({
        pid: Number(match[1]),
        ppid: Number(match[2]),
        pgid: Number(match[3]),
        stat: match[4] as string,
        args: match[5] as string,
      });
    }
  }
  return rows;
}

/** Living (not zombie) processes whose command line contains `needle`. */
export function processesWith(needle: string): ProcessRow[] {
  return listProcesses().filter((row) => !row.stat.startsWith('Z') && row.args.includes(needle));
}

/**
 * SIGKILLs the living processes whose command line contains `needle` (never this process) and
 * returns the pids it signalled. Only for what a test started and gave a needle of its own.
 */
export function killProcessesWith(needle: string): number[] {
  if (needle === '') return [];
  const killed: number[] = [];
  for (const row of processesWith(needle)) {
    if (row.pid === process.pid) continue;
    try {
      process.kill(row.pid, 'SIGKILL');
      killed.push(row.pid);
    } catch {
      // gone between the listing and the signal
    }
  }
  return killed;
}

/** Files under `root` (regular files only) whose bytes contain any needle. */
export function filesContaining(root: string, needles: readonly string[]): string[] {
  const found: string[] = [];
  const wanted = needles.filter((needle) => needle !== '').map((needle) => Buffer.from(needle));
  const visit = (current: string): void => {
    let entries: fs.Dirent[];
    try {
      entries = fs.readdirSync(current, { withFileTypes: true });
    } catch {
      return;
    }
    for (const entry of entries) {
      const full = path.join(current, entry.name);
      if (entry.isDirectory()) visit(full);
      else if (entry.isFile()) {
        let bytes: Buffer;
        try {
          bytes = fs.readFileSync(full);
        } catch {
          continue;
        }
        if (wanted.some((needle) => bytes.includes(needle))) found.push(full);
      }
    }
  };
  visit(root);
  return found;
}

/** Every regular file under `root`, relative, for the assertions about what exists. */
export function listFiles(root: string): string[] {
  const out: string[] = [];
  const visit = (current: string): void => {
    let entries: fs.Dirent[];
    try {
      entries = fs.readdirSync(current, { withFileTypes: true });
    } catch {
      return;
    }
    for (const entry of entries) {
      const full = path.join(current, entry.name);
      if (entry.isDirectory()) visit(full);
      else if (entry.isFile()) out.push(path.relative(root, full));
    }
  };
  visit(root);
  return out.sort();
}

let counter = 0;

/**
 * One run of the fake backend: a report folder outside any `<userData>` and a unique marker that
 * is on the command line of the backend and of its PostgreSQL stand-in, so a process listing finds
 * exactly the processes of this test and nothing else.
 */
export class FakeWorkspace {
  readonly dir: string;
  readonly reportDir: string;
  readonly marker: string;
  behavior: FakeBehavior;

  private constructor(behavior: FakeBehavior) {
    counter += 1;
    this.dir = fs.mkdtempSync(path.join(os.tmpdir(), `shipcheck-fake-${process.pid}-${counter}-`));
    this.reportDir = path.join(this.dir, 'report');
    fs.mkdirSync(this.reportDir);
    this.marker = path.basename(this.dir);
    this.behavior = behavior;
  }

  static create(behavior: FakeBehavior = {}): FakeWorkspace {
    return new FakeWorkspace(behavior);
  }

  get markerArg(): string {
    return `--marker=${this.marker}`;
  }

  /** The JSON of `FAKE_BACKEND`. */
  behaviorJson(): string {
    return JSON.stringify({ reportDir: this.reportDir, ...this.behavior });
  }

  /** The command of the `spawn-dev` mode: `node backend.cjs --marker=...`. */
  commandJson(): string {
    return JSON.stringify([process.execPath, FAKE_BACKEND_SCRIPT, this.markerArg]);
  }

  /** Environment that makes the supervisor spawn the fake in `spawn-dev` mode. */
  devEnv(): Record<string, string> {
    return { SHIPCHECK_DESKTOP_BACKEND_COMMAND: this.commandJson(), FAKE_BACKEND: this.behaviorJson() };
  }

  /**
   * The packaged layout of section 2.6 under a new `resources` folder: `backend/jre/bin/java` is a
   * script that runs the fake (the allowlisted environment of a packaged backend carries no
   * `FAKE_BACKEND`, so the behavior is written into the script), `quarkus-app/quarkus-run.jar` is empty.
   */
  packagedResources(): string {
    const resources = path.join(this.dir, 'resources');
    const bin = path.join(resources, 'backend', 'jre', 'bin');
    fs.mkdirSync(bin, { recursive: true });
    fs.mkdirSync(path.join(resources, 'backend', 'quarkus-app'), { recursive: true });
    fs.writeFileSync(path.join(resources, 'backend', 'quarkus-app', 'quarkus-run.jar'), '');
    const java = path.join(bin, 'java');
    fs.writeFileSync(
      java,
      [
        `#!${process.execPath}`,
        `process.env.FAKE_BACKEND = ${JSON.stringify(this.behaviorJson())};`,
        `process.argv.push(${JSON.stringify(this.markerArg)});`,
        `require(${JSON.stringify(FAKE_BACKEND_SCRIPT)});`,
        '',
      ].join('\n'),
      { mode: 0o755 },
    );
    return resources;
  }

  spawns(): number {
    try {
      return Number(fs.readFileSync(path.join(this.reportDir, 'spawns'), 'utf8'));
    } catch {
      return 0;
    }
  }

  info(spawn: number): FakeInfo | undefined {
    try {
      return JSON.parse(fs.readFileSync(path.join(this.reportDir, `info-${spawn}.json`), 'utf8')) as FakeInfo;
    } catch {
      return undefined;
    }
  }

  requests(): FakeRequest[] {
    try {
      return fs
        .readFileSync(path.join(this.reportDir, 'requests.jsonl'), 'utf8')
        .split('\n')
        .filter((line) => line !== '')
        .map((line) => JSON.parse(line) as FakeRequest);
    } catch {
      return [];
    }
  }

  events(): string[] {
    try {
      return fs
        .readFileSync(path.join(this.reportDir, 'events.log'), 'utf8')
        .split('\n')
        .filter((line) => line !== '');
    } catch {
      return [];
    }
  }

  postgresPid(spawn: number): number | undefined {
    try {
      return Number(fs.readFileSync(path.join(this.reportDir, `postgres-${spawn}.pid`), 'utf8'));
    } catch {
      return undefined;
    }
  }

  /** Living processes of this workspace: the fake backend(s) and the PostgreSQL stand-in(s). */
  processes(): ProcessRow[] {
    return processesWith(this.marker);
  }

  /** The token the fake saw in spawn `n` (the tests may keep it here: the folder is not `<userData>`). */
  tokenOf(spawn: number): string {
    const token = this.info(spawn)?.token;
    if (!token) throw new Error(`the fake of spawn ${spawn} wrote no token`);
    return token;
  }

  /** Test cleanup: kills what is left of this workspace's own processes, then removes the folder. */
  dispose(): void {
    for (const row of this.processes()) {
      try {
        process.kill(row.pid, 'SIGKILL');
      } catch {
        // already gone
      }
    }
    fs.rmSync(this.dir, { recursive: true, force: true });
  }
}
