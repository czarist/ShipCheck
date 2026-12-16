import * as fs from 'node:fs';
import * as os from 'node:os';
import * as path from 'node:path';
import { Readable } from 'node:stream';
import { afterEach, describe, expect, it } from 'vitest';
import { candidateUrls, download, retryAfterMs } from '../../packaging/lib.mjs';

const HELLO = 'hello\n';
const HELLO_SHA = '5891b5b522d5df086d0ff0b110fbd9d21bb4fc7163af34d08286a2e846f6be03';
const JAR = 'https://repo1.maven.org/maven2/io/zonky/test/postgres/x/19.0.0/x-19.0.0.jar';
const APACHE = JAR.replace('repo1.maven.org', 'repo.maven.apache.org');
const GOOGLE = JAR.replace('https://repo1.maven.org/maven2/', 'https://maven-central.storage-download.googleapis.com/maven2/');

type Reply = { status: number; body?: string; retryAfter?: string } | Error;
const temp: string[] = [];
afterEach(() => {
  for (const dir of temp.splice(0)) fs.rmSync(dir, { recursive: true, force: true });
});
const dest = () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'dl-test-'));
  temp.push(dir);
  return path.join(dir, 'out.bin');
};
/** Scripted host: each URL has a queue of replies; the last one repeats. */
function scripted(plan: Record<string, Reply[]>) {
  const calls: string[] = [];
  const fetchImpl = async (url: string) => {
    calls.push(url);
    const queue = plan[url] ?? [{ status: 404 }];
    const reply = queue.length > 1 ? queue.shift()! : queue[0]!;
    if (reply instanceof Error) throw reply;
    return {
      ok: reply.status === 200,
      status: reply.status,
      headers: { get: (name: string) => (name === 'retry-after' ? (reply.retryAfter ?? null) : null) },
      body: reply.status === 200 ? (Readable.toWeb(Readable.from([Buffer.from(reply.body ?? HELLO)])) as ReadableStream) : null,
    };
  };
  return { calls, fetchImpl };
}
const waits = () => {
  const list: number[] = [];
  return { list, sleep: async (ms: number) => void list.push(ms) };
};
const pin = { sha256: HELLO_SHA };

describe('packaging download resilience (D3d)', () => {
  it('D3d regression: HTTP 429 from Maven Central no longer fails the stage on the first try', async () => {
    const { calls, fetchImpl } = scripted({ [JAR]: [{ status: 429 }, { status: 200 }], [APACHE]: [{ status: 429 }, { status: 200 }], [GOOGLE]: [{ status: 429 }, { status: 200 }] });
    const w = waits();
    const out = dest();
    await download(JAR, out, pin, fetchImpl, { sleep: w.sleep });
    expect(fs.readFileSync(out, 'utf8')).toBe(HELLO);
    expect(w.list).toEqual([5000]);
    expect(calls.length).toBe(4);
  });

  it('backs off 5, 10, 20, 40 and 60 s on 5xx and network errors, then gives up naming every URL', async () => {
    const { fetchImpl } = scripted({ [JAR]: [{ status: 503 }], [APACHE]: [new Error('ECONNRESET')], [GOOGLE]: [{ status: 429 }] });
    const w = waits();
    const error = await download(JAR, dest(), pin, fetchImpl, { sleep: w.sleep }).catch((e: Error) => e);
    expect(w.list).toEqual([5000, 10000, 20000, 40000, 60000]);
    for (const url of [JAR, APACHE, GOOGLE]) expect((error as Error).message).toContain(url);
    expect((error as Error).message).toContain('HTTP 503');
    expect((error as Error).message).toContain('ECONNRESET');
    expect((error as Error).message).toContain('HTTP 429');
  });

  it('falls back to a mirror when the first host keeps refusing', async () => {
    const { calls, fetchImpl } = scripted({ [JAR]: [{ status: 429 }], [APACHE]: [{ status: 200 }] });
    const out = dest();
    await download(JAR, out, pin, fetchImpl, { sleep: waits().sleep });
    expect(calls).toEqual([JAR, APACHE]);
    expect(fs.readFileSync(out, 'utf8')).toBe(HELLO);
  });

  it('honours Retry-After, capped at 60 s, instead of the backoff', async () => {
    const { fetchImpl } = scripted({ [JAR]: [{ status: 429, retryAfter: '7' }, { status: 200 }], [APACHE]: [{ status: 429, retryAfter: '9999' }, { status: 200 }], [GOOGLE]: [{ status: 429 }, { status: 200 }] });
    const w = waits();
    await download(JAR, dest(), pin, fetchImpl, { sleep: w.sleep });
    expect(w.list).toEqual([60000]);
    expect(retryAfterMs('7')).toBe(7000);
    expect(retryAfterMs('9999')).toBe(60000);
    expect(retryAfterMs('Wed, 21 Oct 2015 07:28:30 GMT', Date.parse('Wed, 21 Oct 2015 07:28:00 GMT'))).toBe(30000);
    expect(retryAfterMs('soon')).toBeNull();
    expect(retryAfterMs(undefined)).toBeNull();
  });

  it('refuses wrong bytes from a mirror, leaves no file, and never asks that host again', async () => {
    const { calls, fetchImpl } = scripted({ [JAR]: [{ status: 200, body: 'evil\n' }], [APACHE]: [{ status: 404 }], [GOOGLE]: [{ status: 200, body: 'evil2\n' }] });
    const out = dest();
    const error = await download(JAR, out, pin, fetchImpl, { sleep: waits().sleep }).catch((e: Error) => e);
    expect((error as Error).message).toMatch(/SHA-256 .* differs/);
    expect(calls).toEqual([JAR, APACHE, GOOGLE]);
    expect(fs.readdirSync(path.dirname(out))).toEqual([]);
  });

  it('accepts the right bytes from a mirror after another served wrong ones', async () => {
    const { fetchImpl } = scripted({ [JAR]: [{ status: 200, body: 'evil\n' }], [APACHE]: [{ status: 200 }] });
    const out = dest();
    await download(JAR, out, pin, fetchImpl, { sleep: waits().sleep });
    expect(fs.readFileSync(out, 'utf8')).toBe(HELLO);
  });

  it('gives only Maven Central URLs mirrors and passes a per-attempt timeout signal', async () => {
    expect(candidateUrls(JAR)).toEqual([JAR, APACHE, GOOGLE]);
    expect(candidateUrls('https://cdn.azul.com/zulu/a.zip')).toEqual(['https://cdn.azul.com/zulu/a.zip']);
    let init: { signal?: AbortSignal } | undefined;
    const fetchImpl = async (_u: string, i?: unknown) => {
      init = i as { signal?: AbortSignal };
      return { ok: true, status: 200, body: Readable.toWeb(Readable.from([Buffer.from(HELLO)])) as ReadableStream };
    };
    await download('https://cdn.azul.com/zulu/a.zip', dest(), pin, fetchImpl);
    expect(init?.signal).toBeInstanceOf(AbortSignal);
  });

  it('does not retry a plain 404 on a single-host URL', async () => {
    const { calls, fetchImpl } = scripted({ 'https://cdn.azul.com/a': [{ status: 404 }] });
    const w = waits();
    await expect(download('https://cdn.azul.com/a', dest(), pin, fetchImpl, { sleep: w.sleep })).rejects.toThrow(/HTTP 404/);
    expect(calls.length).toBe(1);
    expect(w.list).toEqual([]);
  });
});
