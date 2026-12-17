// Pure helpers of the packaging scripts (task D3): checksums, downloads, the DLL check of the
// Windows PostgreSQL, the checksums file and the names of the installers. No Docker, no Electron:
// tests/unit/packaging.test.ts runs them as they are.
import { createHash } from 'node:crypto';
import { createReadStream, createWriteStream, renameSync, rmSync, statSync } from 'node:fs';
import { pipeline } from 'node:stream/promises';
import { Readable } from 'node:stream';

/** SHA-256 of a file, as lowercase hexadecimal. */
export async function sha256File(file) {
  const hash = createHash('sha256');
  await pipeline(createReadStream(file), hash);
  return hash.digest('hex');
}

/** Throws unless the file has the pinned SHA-256 (and size, when the pin has one). */
export async function verifyFile(file, pin) {
  if (typeof pin.sha256 !== 'string' || !/^[0-9a-f]{64}$/.test(pin.sha256)) {
    throw new Error(`the pin of ${file} has no valid SHA-256`);
  }
  if (pin.size !== undefined && statSync(file).size !== pin.size) {
    throw new Error(`${file}: size ${statSync(file).size} differs from the pinned ${pin.size}`);
  }
  const actual = await sha256File(file);
  if (actual !== pin.sha256) {
    throw new Error(`${file}: SHA-256 ${actual} differs from the pinned ${pin.sha256}`);
  }
}

const MAVEN_CENTRAL = 'https://repo1.maven.org/maven2/';
/** Same list as the backend image (backend/Dockerfile): Maven Central, its Apache alias and Google's mirror. */
export const MAVEN_MIRRORS = [
  MAVEN_CENTRAL,
  'https://repo.maven.apache.org/maven2/',
  'https://maven-central.storage-download.googleapis.com/maven2/',
];
export const RETRY_DELAYS_MS = [5000, 10000, 20000, 40000, 60000];
export const MAX_WAIT_MS = 60000;
export const ATTEMPT_TIMEOUT_MS = 5 * 60 * 1000;

/** The URL itself, plus the same path on every other Maven mirror when it is a Maven Central URL. */
export function candidateUrls(url) {
  if (!url.startsWith(MAVEN_CENTRAL)) return [url];
  const path = url.slice(MAVEN_CENTRAL.length);
  return MAVEN_MIRRORS.map((base) => base + path);
}

/** Retry-After (seconds or an HTTP date) in milliseconds, capped at MAX_WAIT_MS; null when absent or unusable. */
export function retryAfterMs(value, now = Date.now()) {
  if (typeof value !== 'string' || value.trim() === '') return null;
  const seconds = Number(value);
  const ms = Number.isFinite(seconds) ? seconds * 1000 : Date.parse(value) - now;
  if (!Number.isFinite(ms)) return null;
  return Math.min(Math.max(ms, 0), MAX_WAIT_MS);
}

class TryError extends Error {
  constructor(message, { retry, waitMs = null }) {
    super(message);
    this.retry = retry;
    this.waitMs = waitMs;
  }
}

async function tryOnce(url, part, pin, fetchImpl, timeoutMs) {
  let response;
  try {
    response = await fetchImpl(url, { redirect: 'follow', signal: AbortSignal.timeout(timeoutMs) });
  } catch (error) {
    throw new TryError(`${url}: ${error?.message ?? error}`, { retry: true });
  }
  if (!response.ok || response.body === null) {
    const retry = response.status === 429 || response.status >= 500;
    const waitMs = retry ? retryAfterMs(response.headers?.get?.('retry-after')) : null;
    throw new TryError(`${url}: HTTP ${response.status}`, { retry, waitMs });
  }
  try {
    await pipeline(Readable.fromWeb(response.body), createWriteStream(part));
  } catch (error) {
    rmSync(part, { force: true });
    throw new TryError(`${url}: ${error?.message ?? error}`, { retry: true });
  }
  try {
    await verifyFile(part, pin);
  } catch (error) {
    rmSync(part, { force: true });
    // wrong bytes from this host: it is not asked again, the next mirror may serve the right file
    throw new TryError(`${url}: ${error.message}`, { retry: false });
  }
}

/**
 * Downloads `url` to `dest` through a temporary file that is renamed only after `verifyFile` passed,
 * so a wrong or half-written download never sits under the final name; every mirror is untrusted until
 * its bytes match the pin. 429, 5xx and network errors are retried with backoff (Retry-After honoured,
 * capped at 60 s) over the Maven mirrors; 404 and a hash mismatch drop that URL. `fetchImpl`, `sleep`
 * and the timings are injectable.
 */
export async function download(url, dest, pin, fetchImpl = fetch, options = {}) {
  if (!url.startsWith('https://')) throw new Error(`refusing a download that is not https: ${url}`);
  const delays = options.delays ?? RETRY_DELAYS_MS;
  const timeoutMs = options.timeoutMs ?? ATTEMPT_TIMEOUT_MS;
  const sleep = options.sleep ?? ((ms) => new Promise((resolve) => setTimeout(resolve, ms)));
  const part = `${dest}.part`;
  rmSync(part, { force: true });
  let urls = candidateUrls(url);
  const log = [];
  for (let attempt = 0; attempt <= delays.length && urls.length > 0; attempt++) {
    let waitMs = null;
    const next = [];
    for (const candidate of urls) {
      try {
        await tryOnce(candidate, part, pin, fetchImpl, timeoutMs);
        renameSync(part, dest);
        return;
      } catch (error) {
        if (!(error instanceof TryError)) throw error;
        log.push(`attempt ${attempt + 1}: ${error.message}`);
        if (error.retry) {
          next.push(candidate);
          if (error.waitMs !== null) waitMs = Math.max(waitMs ?? 0, error.waitMs);
        }
      }
    }
    urls = next;
    if (urls.length > 0 && attempt < delays.length) await sleep(waitMs ?? delays[attempt]);
  }
  throw new Error(`download failed for ${url}; tried ${candidateUrls(url).join(', ')}: ${log.join('; ')}`);
}

/** The `DLL Name:` lines of `objdump -p`. */
export function parseDllNames(objdumpOutput) {
  return [...objdumpOutput.matchAll(/^\s*DLL Name:\s*(\S+)\s*$/gm)].map((match) => match[1]);
}

/** DLLs that Windows itself provides (and so need not be shipped). */
export const SYSTEM_DLL =
  /^(api-ms-win-[\w-]+|ext-ms-win-[\w-]+|kernel32|advapi32|ws2_32|wsock32|wldap32|secur32|sspicli|dbghelp|bcrypt|ncrypt|crypt32|user32|gdi32|shell32|shlwapi|ole32|oleaut32|ntdll|msvcrt|ucrtbase|iphlpapi|userenv|version|rpcrt4|winmm|imm32|normaliz|mswsock|netapi32|psapi|setupapi|cfgmgr32|powrprof|comctl32|comdlg32|wintrust|dnsapi|nsi|wevtapi)\.dll$/i;

/** The Visual C++ runtime that the PostgreSQL programs need and the jlink'd JRE brings (docs/desktop.md 14). */
export const SUPPLIED_DLL = /^(vcruntime140|vcruntime140_1|msvcp140)\.dll$/i;

/**
 * The DLLs a set of programs needs, found by following imports through the DLLs in the same folder.
 * `present` is the set of file names in the folder (any case); `importsOf(name)` gives the DLL names
 * a file imports. Returns the DLLs reached in the folder (`needed`) and the imports that are neither
 * in the folder, nor Windows' own, nor supplied by the package (`missing`).
 */
export function dllClosure(roots, present, importsOf) {
  const byLower = new Map([...present].map((name) => [name.toLowerCase(), name]));
  const needed = new Set();
  const missing = new Set();
  const queue = [...roots];
  while (queue.length > 0) {
    const name = queue.pop();
    for (const imported of importsOf(name)) {
      const real = byLower.get(imported.toLowerCase());
      if (real !== undefined) {
        if (!needed.has(real)) {
          needed.add(real);
          queue.push(real);
        }
      } else if (!SYSTEM_DLL.test(imported) && !SUPPLIED_DLL.test(imported)) {
        missing.add(imported);
      }
    }
  }
  return { needed: [...needed].sort(), missing: [...missing].sort() };
}

/** `<sha256>  <name>` lines, sorted by name, as `sha256sum -c` reads them. */
export function sha256Sums(entries) {
  return `${[...entries]
    .sort((a, b) => (a.name < b.name ? -1 : a.name > b.name ? 1 : 0))
    .map((entry) => `${entry.sha256}  ${entry.name}`)
    .join('\n')}\n`;
}

/** The file names of the installers for a four-part version (docs/desktop.md 14.6). */
export function installerNames(version) {
  return {
    appImage: `ShipCheck-${version}-linux-x64.AppImage`,
    deb: `ShipCheck-${version}-linux-x64.deb`,
    nsis: `ShipCheck-${version}-win-x64-setup.exe`,
  };
}

/** The checksums file that sits beside the installers. */
export const SUMS_FILE = 'SHA256SUMS.txt';

// ---- Embedded asar integrity (task D9; docs/desktop.md 14.7) ----------------------------------------
// electron-builder 26 writes, into the Windows executable only, an `INTEGRITY` / `ELECTRONASAR` resource
// with the SHA-256 of the header of every asar; the fuse `EnableEmbeddedAsarIntegrityValidation` makes
// Electron compare it at start. Linux has no such support, so the fuse stays off there.

/** The header of an asar file as Electron hashes it: the JSON text after the two size prefixes. */
export function asarHeaderString(buffer) {
  if (buffer.length < 16) throw new Error('not an asar file: too short');
  const length = buffer.readUInt32LE(12);
  if (buffer.length < 16 + length) throw new Error('not an asar file: header cut short');
  return buffer.subarray(16, 16 + length).toString('utf8');
}

/** SHA-256 (lowercase hexadecimal) of the asar header, the value stored in the executable. */
export function asarHeaderHash(buffer) {
  return createHash('sha256').update(asarHeaderString(buffer)).digest('hex');
}

/** The integrity entries (`{ file, alg, value }`) of a Windows executable, or undefined when it has none. `resedit` is the resedit module. */
export function readWinIntegrity(exeBuffer, resedit) {
  const resource = resedit.NtExecutableResource.from(resedit.NtExecutable.from(exeBuffer));
  const entry = resource.entries.find((candidate) => candidate.type === 'INTEGRITY' && candidate.id === 'ELECTRONASAR');
  return entry === undefined ? undefined : JSON.parse(Buffer.from(entry.bin).toString('utf8'));
}

/**
 * Compares the integrity entries with the asar files, named relative to `resourcesParent` (the folder that holds `resources`; `read(path)` gives a Buffer).
 * Returns one `{ file, ok, reason }` per entry; an entry for a missing file is not ok.
 */
export function verifyAsarIntegrity(entries, resourcesParent, read) {
  return entries.map((entry) => {
    const path = `${resourcesParent}/${entry.file.replaceAll('\\', '/')}`;
    let buffer;
    try {
      buffer = read(path);
    } catch {
      return { file: entry.file, ok: false, reason: 'asar file missing' };
    }
    if (entry.alg !== 'SHA256') return { file: entry.file, ok: false, reason: `algorithm ${entry.alg}` };
    const actual = asarHeaderHash(buffer);
    return actual === entry.value
      ? { file: entry.file, ok: true, reason: 'header hash matches' }
      : { file: entry.file, ok: false, reason: `header hash ${actual} differs from the embedded ${entry.value}` };
  });
}

// ---- The backend jar carries the version being packaged (task D10; docs/desktop.md 14.8) ------------
/**
 * The problem with the backend application jars found in a package, or undefined when there is exactly one
 * and it is `shipcheck-backend-<version>.jar`. A local build once shipped a 0.1.0.0 jar from a stale image.
 * @param {string[]} names file names (not paths) of the `*.jar` files of the fast-jar's `app/` folder
 * @param {string} version the four-part version of the root VERSION file
 */
export function backendJarProblem(names, version) {
  const wanted = `shipcheck-backend-${version}.jar`;
  const found = names.filter((name) => /^shipcheck-backend-.*\.jar$/.test(name));
  if (found.length === 1 && found[0] === wanted) return undefined;
  return `expected exactly ${wanted}, found ${found.length === 0 ? 'no shipcheck-backend jar' : found.join(', ')}`;
}
