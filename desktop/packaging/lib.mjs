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

/**
 * Downloads `url` to `dest` through a temporary file that is renamed only after `verifyFile` passed,
 * so a wrong or half-written download never sits under the final name. `fetchImpl` is injectable.
 */
export async function download(url, dest, pin, fetchImpl = fetch) {
  if (!url.startsWith('https://')) throw new Error(`refusing a download that is not https: ${url}`);
  const part = `${dest}.part`;
  rmSync(part, { force: true });
  const response = await fetchImpl(url, { redirect: 'follow' });
  if (!response.ok || response.body === null) throw new Error(`${url}: HTTP ${response.status}`);
  await pipeline(Readable.fromWeb(response.body), createWriteStream(part));
  try {
    await verifyFile(part, pin);
  } catch (error) {
    rmSync(part, { force: true });
    throw error;
  }
  renameSync(part, dest);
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
