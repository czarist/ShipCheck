import { createRequire } from 'node:module';
import * as fs from 'node:fs';
import * as os from 'node:os';
import * as path from 'node:path';
import { Readable } from 'node:stream';
import { afterEach, describe, expect, it } from 'vitest';
import {
  asarHeaderHash,
  asarHeaderString,
  backendJarProblem,
  dllClosure,
  download,
  installerNames,
  parseDllNames,
  readWinIntegrity,
  sha256File,
  sha256Sums,
  SUMS_FILE,
  SYSTEM_DLL,
  verifyAsarIntegrity,
  verifyFile,
} from '../../packaging/lib.mjs';

const lane = path.resolve(import.meta.dirname, '../..');
const readJson = (name: string) => JSON.parse(fs.readFileSync(path.join(lane, name), 'utf8'));
const require = createRequire(import.meta.url);

const temp: string[] = [];
const tempDir = () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'pkg-test-'));
  temp.push(dir);
  return dir;
};
afterEach(() => {
  for (const dir of temp.splice(0)) fs.rmSync(dir, { recursive: true, force: true });
});

const HELLO = 'hello\n';
const HELLO_SHA = '5891b5b522d5df086d0ff0b110fbd9d21bb4fc7163af34d08286a2e846f6be03';
const fakeFetch = (body: string | null, status = 200) => async () => ({
  ok: status >= 200 && status < 300,
  status,
  body: body === null ? null : (Readable.toWeb(Readable.from([Buffer.from(body)])) as ReadableStream),
});

describe('packaging/lib.mjs (D3: pinned downloads and artifact checks)', () => {
  it('hashes and verifies a file against its pin', async () => {
    const file = path.join(tempDir(), 'a.txt');
    fs.writeFileSync(file, HELLO);
    expect(await sha256File(file)).toBe(HELLO_SHA);
    await expect(verifyFile(file, { sha256: HELLO_SHA, size: 6 })).resolves.toBeUndefined();
    await expect(verifyFile(file, { sha256: HELLO_SHA, size: 7 })).rejects.toThrow(/size .* differs/);
    await expect(verifyFile(file, { sha256: '0'.repeat(64) })).rejects.toThrow(/SHA-256 .* differs/);
  });

  it('downloads over https only, verifies before it keeps the file and leaves no partial file', async () => {
    const dir = tempDir();
    const dest = path.join(dir, 'out.bin');
    await expect(download('http://example.org/x', dest, { sha256: HELLO_SHA }, fakeFetch(HELLO))).rejects.toThrow(/not https/);
    await expect(download('https://example.org/x', dest, { sha256: HELLO_SHA }, fakeFetch(null, 404))).rejects.toThrow(/HTTP 404/);
    await expect(download('https://example.org/x', dest, { sha256: '1'.repeat(64) }, fakeFetch(HELLO))).rejects.toThrow(/SHA-256 .* differs/);
    expect(fs.readdirSync(dir)).toEqual([]);
    await download('https://example.org/x', dest, { sha256: HELLO_SHA, size: 6 }, fakeFetch(HELLO));
    expect(fs.readFileSync(dest, 'utf8')).toBe(HELLO);
    expect(fs.readdirSync(dir)).toEqual(['out.bin']);
  });

  it('reads DLL names from objdump output and follows the closure without system or supplied DLLs', () => {
    const dump = ['DLL Name: KERNEL32.dll', '\tDLL Name: libssl-3-x64.dll', 'DLL Name: VCRUNTIME140.dll', 'DLL Name: api-ms-win-crt-heap-l1-1-0.dll'].join('\n');
    expect(parseDllNames(dump)).toEqual(['KERNEL32.dll', 'libssl-3-x64.dll', 'VCRUNTIME140.dll', 'api-ms-win-crt-heap-l1-1-0.dll']);
    expect(SYSTEM_DLL.test('kernel32.dll')).toBe(true);
    const imports: Record<string, string[]> = {
      'postgres.exe': ['kernel32.dll', 'libssl-3-x64.dll', 'vcruntime140.dll', 'libmissing.dll'],
      'libssl-3-x64.dll': ['libcrypto-3-x64.dll'],
      'libcrypto-3-x64.dll': [],
    };
    const result = dllClosure(['postgres.exe'], ['postgres.exe', 'libssl-3-x64.dll', 'libcrypto-3-x64.dll'], (name) => imports[name] ?? []);
    expect(result.needed.sort()).toEqual(['libcrypto-3-x64.dll', 'libssl-3-x64.dll']);
    expect(result.missing).toEqual(['libmissing.dll']);
  });

  it('writes sha256sum-compatible lines and names the installers after the four-part version', () => {
    expect(sha256Sums([{ name: 'a', sha256: 'f'.repeat(64) }])).toBe(`${'f'.repeat(64)}  a\n`);
    expect(SUMS_FILE).toBe('SHA256SUMS.txt');
    expect(installerNames('0.1.0.0')).toEqual({
      appImage: 'ShipCheck-0.1.0.0-linux-x64.AppImage',
      deb: 'ShipCheck-0.1.0.0-linux-x64.deb',
      nsis: 'ShipCheck-0.1.0.0-win-x64-setup.exe',
    });
  });
});

describe('D10: the backend jar of a package carries the packaged version', () => {
  it('accepts exactly shipcheck-backend-<version>.jar', () => {
    expect(backendJarProblem(['shipcheck-backend-0.3.0.0.jar', 'quarkus.jar'], '0.3.0.0')).toBeUndefined();
  });

  it('refuses a stale jar from an old backend image, a second jar, and a missing one', () => {
    expect(backendJarProblem(['shipcheck-backend-0.1.0.0.jar'], '0.3.0.0')).toMatch(/expected exactly shipcheck-backend-0\.3\.0\.0\.jar, found shipcheck-backend-0\.1\.0\.0\.jar/);
    expect(backendJarProblem(['shipcheck-backend-0.3.0.0.jar', 'shipcheck-backend-0.1.0.0.jar'], '0.3.0.0')).toBeDefined();
    expect(backendJarProblem(['other.jar'], '0.3.0.0')).toMatch(/no shipcheck-backend jar/);
  });
});

describe('packaging inputs (D3: versions.json, components.json)', () => {
  const versions = readJson('packaging/versions.json');
  const components = readJson('packaging/components.json').components as Array<Record<string, string>>;

  it('pins every download by https URL and SHA-256', () => {
    for (const pin of [versions.zulu.windows, versions.postgres.linux, versions.postgres.windows]) {
      expect(pin.url).toMatch(/^https:\/\//);
      expect(pin.sha256).toMatch(/^[0-9a-f]{64}$/);
    }
    expect(versions.zulu.linux.sha256).toMatch(/^[0-9a-f]{64}$/);
    expect(versions.postgres.version).toBe('19.0.0');
    expect(versions.postgres.linux.url).toContain('embedded-postgres-binaries-linux-amd64/19.0.0/');
    expect(versions.postgres.windows.url).toContain('embedded-postgres-binaries-windows-amd64/19.0.0/');
  });

  it('records the JDK and PostgreSQL versions that the inventory names', () => {
    const find = (name: string) => components.find((row) => row.name === name);
    expect(find('postgresql')?.version).toMatch(/^19\./);
    expect(find('azul-zulu-jre-linux')?.version).toContain('27.0.1.1');
  });

  it('gives every component the four fields of the inventory', () => {
    for (const row of components) {
      for (const field of ['name', 'version', 'license', 'url']) expect(typeof row[field]).toBe('string');
    }
    expect(new Set(components.map((row) => `${row.name}@${row.version}@${row.license}`)).size).toBe(components.length);
  });

  it('names the Zulu runtime and never Temurin in the text that ships', () => {
    for (const file of ['packaging/legal/README.txt', 'packaging/legal/POSTGRESQL-LICENSE.txt']) {
      expect(fs.readFileSync(path.join(lane, file), 'utf8')).not.toMatch(/temurin|adoptium/i);
    }
    expect(fs.readFileSync(path.join(lane, 'packaging/legal/README.txt'), 'utf8')).toContain('Azul Zulu Community 27.0.1.1');
    expect(JSON.stringify(components)).not.toMatch(/temurin|adoptium/i);
  });

  it('compose pins the Linux JDK image to the pinned version', () => {
    const compose = fs.readFileSync(path.join(lane, 'docker-compose.package.yml'), 'utf8');
    expect(compose).toContain(versions.container.reference);
  });
});

describe('D3 acceptance: electron-builder.config.cjs (unsigned, no auto-update, hardened binaries)', () => {
  const config = (platform: string) => {
    process.env.SHIPCHECK_PKG_PLATFORM = platform;
    process.env.SHIPCHECK_PKG_OUT = '/release';
    const file = path.join(lane, 'electron-builder.config.cjs');
    delete require.cache[file];
    return require(file);
  };

  it('never publishes or updates, and ships the app as one asar', () => {
    const c = config('linux');
    expect(c.publish).toBeNull();
    expect(c.asar).toBe(true);
    const pkg = readJson('package.json');
    expect({ ...pkg.dependencies, ...pkg.devDependencies }).not.toHaveProperty('electron-updater');
  });

  it('turns off the Electron fuses that widen the attack surface and turns on the asar-only one', () => {
    const fuses = config('linux').electronFuses;
    expect(fuses).toMatchObject({
      runAsNode: false,
      enableNodeOptionsEnvironmentVariable: false,
      enableNodeCliInspectArguments: false,
      onlyLoadAppFromAsar: true,
      grantFileProtocolExtraPrivileges: false,
    });
  });

  it('uses the full VERSION as buildVersion and the first three parts as package version', () => {
    const c = config('linux');
    const info = readJson('build-info.json');
    expect(c.buildVersion).toBe(info.version);
    expect(readJson('package.json').version).toBe(info.version.split('.').slice(0, 3).join('.'));
  });

  it('builds AppImage and deb for Linux and NSIS for Windows, nothing else, unsigned', () => {
    const linux = config('linux');
    expect(linux.linux.target.map((t: { target: string }) => t.target).sort()).toEqual(['AppImage', 'deb']);
    const win = config('windows');
    expect(win.win.target.map((t: { target: string }) => t.target)).toEqual(['nsis']);
    expect(win.mac).toBeUndefined();
    expect(win.linux.target.map((t: { target: string }) => t.target).sort()).toEqual(['AppImage', 'deb']);
    expect(JSON.stringify(win)).not.toMatch(/certificate|signtool|signingHash/i);
  });

  it('deb declares the ALSA library (regression: libasound.so.2 missing on a clean Ubuntu 24.04)', () => {
    const deb = config('linux').deb;
    expect(deb.depends).toEqual([
      'libgtk-3-0', 'libnotify4', 'libnss3', 'libxss1', 'libxtst6', 'xdg-utils', 'libatspi2.0-0', 'libuuid1',
      'libsecret-1-0', 'libasound2t64 | libasound2',
    ]);
    expect(deb.recommends).toEqual(['libappindicator3-1']);
  });

  it('puts the backend where docs/desktop.md 2.6 expects it', () => {
    const resources = (platform: 'linux' | 'win') =>
      (config(platform === 'linux' ? 'linux' : 'windows')[platform].extraResources as Array<{ from: string; to: string }>).map((r) => r.to);
    for (const platform of ['linux', 'win'] as const) {
      expect(resources(platform)).toEqual(expect.arrayContaining(['backend/quarkus-app', 'backend/jre', 'backend/postgres', 'legal']));
    }
  });
});

describe('embedded asar integrity (D9: Windows fuse EnableEmbeddedAsarIntegrityValidation)', () => {
  const asar = require('@electron/asar');
  const pack = async (content: string) => {
    const dir = tempDir();
    fs.mkdirSync(path.join(dir, 'tree', 'dist'), { recursive: true });
    fs.writeFileSync(path.join(dir, 'tree', 'dist', 'main.js'), content);
    await asar.createPackage(path.join(dir, 'tree'), path.join(dir, 'app.asar'));
    return fs.readFileSync(path.join(dir, 'app.asar'));
  };

  it('hashes the header exactly as @electron/asar reads it', async () => {
    const archive = await pack('console.log(1);');
    const file = path.join(tempDir(), 'a.asar');
    fs.writeFileSync(file, archive);
    expect(asarHeaderString(archive)).toBe(asar.getRawHeader(file).headerString);
    expect(asarHeaderString(archive)).toContain('"main.js"');
    expect(asarHeaderHash(archive)).toMatch(/^[0-9a-f]{64}$/);
    expect(() => asarHeaderString(Buffer.alloc(8))).toThrow(/too short/);
    const cut = Buffer.from(archive.subarray(0, 20));
    expect(() => asarHeaderString(cut)).toThrow(/cut short/);
  });

  it('matches the untouched archive and detects a repacked one and a flipped header byte', async () => {
    const original = await pack('console.log(1);');
    const entries = [{ file: 'resources\\app.asar', alg: 'SHA256', value: asarHeaderHash(original) }];
    const against = (buffer: Buffer) => verifyAsarIntegrity(entries, '/r', () => buffer)[0];
    expect(against(original)).toMatchObject({ ok: true });
    expect(against(await pack('console.log(2);'))).toMatchObject({ ok: false, reason: expect.stringContaining('differs') });
    const flipped = Buffer.from(original);
    flipped[20] ^= 1;
    expect(against(flipped).ok).toBe(false);
  });

  it('reads the file name with either separator, and reports a missing file and an unknown algorithm', async () => {
    const original = await pack('x');
    const hash = asarHeaderHash(original);
    const seen: string[] = [];
    const read = (file: string) => {
      seen.push(file);
      return original;
    };
    verifyAsarIntegrity([{ file: 'resources\\app.asar', alg: 'SHA256', value: hash }], '/r', read);
    expect(seen).toEqual(['/r/resources/app.asar']);
    const missing = verifyAsarIntegrity([{ file: 'resources\\app.asar', alg: 'SHA256', value: hash }], '/r', () => {
      throw new Error('ENOENT');
    });
    expect(missing[0]).toMatchObject({ ok: false, reason: 'asar file missing' });
    expect(verifyAsarIntegrity([{ file: 'a.asar', alg: 'MD5', value: hash }], '/r', read)[0]).toMatchObject({ ok: false, reason: 'algorithm MD5' });
  });

  it('readWinIntegrity finds the ELECTRONASAR resource and says so when there is none', () => {
    const list = [{ file: 'resources\\app.asar', alg: 'SHA256', value: 'ab' }];
    const resedit = (entries: Array<{ type: string; id: string; bin: Buffer }>) => ({
      NtExecutable: { from: (buffer: Buffer) => buffer },
      NtExecutableResource: { from: () => ({ entries }) },
    });
    const withEntry = resedit([
      { type: 'ICON', id: '1', bin: Buffer.alloc(0) },
      { type: 'INTEGRITY', id: 'ELECTRONASAR', bin: Buffer.from(JSON.stringify(list)) },
    ]);
    expect(readWinIntegrity(Buffer.alloc(0), withEntry)).toEqual(list);
    expect(readWinIntegrity(Buffer.alloc(0), resedit([]))).toBeUndefined();
  });
});
