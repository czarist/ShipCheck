import * as fs from 'node:fs';
import * as path from 'node:path';
import { spawnSync } from 'node:child_process';
import { crc32 } from 'node:zlib';
import { describe, expect, it } from 'vitest';
import { ORIGIN, STOP_GRACE_MS } from '../../src/main/constants';
import { ENV, INHERITED_NAMES } from '../../src/main/backend/env';
import { readDoc } from '../support/docs';

// D5: scripts/smoke-windows.ps1 cannot run in this container (no Windows). These tests keep it honest: it exists,
// it is Windows PowerShell 5.1 syntax, it covers every check the task names, it sets the environment that the
// Electron main sets, and its two embedded zips are the ones of the Linux smoke.
const lane = path.resolve(import.meta.dirname, '../..');
const script = fs.readFileSync(path.join(lane, 'scripts', 'smoke-windows.ps1'), 'utf8');
const lines = script.split(/\r?\n/);

/** The script without comments and string contents, to check the shape of the syntax and the operators. */
function stripped(text: string): string {
  let out = '';
  let i = 0;
  while (i < text.length) {
    const rest = text.slice(i, i + 4);
    if (rest.startsWith('<#')) {
      const end = text.indexOf('#>', i);
      i = end < 0 ? text.length : end + 2;
    } else if (/^@['"]\r?\n/.test(rest)) {
      const end = text.indexOf(`\n${rest[1]}@`, i);
      i = end < 0 ? text.length : end + 3;
    } else if (text[i] === '#') {
      while (i < text.length && text[i] !== '\n') i += 1;
    } else if (text[i] === "'") {
      i += 1;
      while (i < text.length && !(text[i] === "'" && text[i + 1] !== "'")) i += text[i] === "'" ? 2 : 1;
      i += 1;
      out += "''";
    } else if (text[i] === '"') {
      i += 1;
      while (i < text.length && text[i] !== '"') i += text[i] === '`' ? 2 : 1;
      i += 1;
      out += '""';
    } else {
      out += text[i];
      i += 1;
    }
  }
  return out;
}

const code = stripped(script);

describe('D5 smoke-windows.ps1: acceptance, the script is in place and covers the checks', () => {
  it('exists and is plain ASCII (Windows PowerShell 5.1 reads a file without a BOM as ANSI)', () => {
    expect(script.length).toBeGreaterThan(5000);
    expect([...script].filter((c) => c.charCodeAt(0) > 126)).toEqual([]);
  });

  it('installs silently into a chosen folder, with /D last and unquoted', () => {
    expect(script).toContain('-ArgumentList "/S /D=$InstallDir"');
    expect(script).toContain('ShipCheck-*-win-x64-setup.exe');
  });

  it.each([
    'ShipCheck.exe',
    'LICENSES.chromium.html',
    'resources\\backend\\jre\\bin\\java.exe',
    'resources\\backend\\postgres\\bin\\postgres.exe',
    'resources\\backend\\postgres\\bin\\initdb.exe',
    'resources\\backend\\postgres\\bin\\pg_ctl.exe',
    'resources\\backend\\quarkus-app\\quarkus-run.jar',
    'resources\\legal\\LICENSE.txt',
    'resources\\legal\\THIRD_PARTY_NOTICES.md',
    'resources\\legal\\README.txt',
    'resources\\legal\\POSTGRESQL-LICENSE.txt',
    'resources\\backend\\jre\\legal\\java.base\\LICENSE',
    'resources\\backend\\jre\\legal\\java.base\\ASSEMBLY_EXCEPTION',
  ])('checks the installed file %s', (file) => {
    expect(script).toContain(`'${file}'`);
  });

  it('covers the backend and lifecycle checks of the Linux smoke', () => {
    for (const piece of [
      "'/health'",
      "'/projects'",
      'path = (Join-Path $inputs $run.Item)',
      'a folder',
      'a plain zip',
      'a zip with a Latin-1 entry name',
      '-eq 201',
      '-eq 202',
      "'completed'",
      '$backend.StandardInput.Close()',
      '$backend.WaitForExit($StopGraceSec * 1000)',
      "@('java.exe', 'postgres.exe')",
      'embedded PostgreSQL 19',
      'Successfully applied',
      'Uninstall*.exe',
      '_?=$InstallDir',
      'taskkill.exe',
      'supervisor status state=ready',
      'CloseMainWindow',
      'shutting down reason=',
      '-SkipApp',
      'exit $exitCode',
    ]) {
      expect(script, piece).toContain(piece);
    }
  });

  it('prints one ok or FAIL line per check and ends with PASS or FAIL', () => {
    expect(script).toContain('Write-Host "ok   $Message"');
    expect(script).toContain("Write-Host ('FAIL ' + (Hide-Secret $Message))");
    expect(script).toContain("Write-Host 'PASS smoke-windows'");
    expect(script).toContain("$ErrorActionPreference = 'Stop'");
  });

  it('never prints the token: it is only generated, set in the environment, sent as a header and redacted', () => {
    const uses = lines.filter((line) => line.includes('$script:Token') && !line.trim().startsWith('#'));
    expect(uses.length).toBeGreaterThan(3);
    for (const line of uses) {
      expect(line, line).not.toMatch(/Write-(Host|Output|Verbose|Debug|Warning)|Out-File|Set-Content|Add-Content|echo/i);
    }
    expect(script).toContain("Replace($script:Token, '<token>')");
    // Everything that can carry backend output is redacted before it is written or shown.
    expect(script).toContain('$log = Hide-Secret');
    expect(script).not.toMatch(/-Verbose|\$VerbosePreference|Start-Transcript|\$DebugPreference/);
  });
});

describe('D5 smoke-windows.ps1: safety of the machine it runs on', () => {
  const mainPart = script.slice(script.indexOf('$WorkChildPattern ='));
  const readme = fs.readFileSync(path.join(lane, 'README.md'), 'utf8');
  const contract = readDoc('desktop.md');

  it('sends requests only to the 127.0.0.1 base and switches the default proxy off, so the token never leaves the machine', () => {
    expect(script).toContain('[System.Net.WebRequest]::DefaultWebProxy = $null');
    const calls = lines.filter((line) => /Invoke-(WebRequest|RestMethod)|Start-BitsTransfer|DownloadFile|Net\.WebClient|\bcurl\b|\bwget\b/i.test(line) && !line.trim().startsWith('#'));
    expect(calls.map((line) => line.trim())).toEqual(['$response = Invoke-WebRequest @request']);
    expect(lines.filter((line) => /^\s*Uri\s*=/.test(line)).map((line) => line.trim())).toEqual(['Uri             = $script:Base + $Path']);
    expect(lines.filter((line) => line.includes('$script:Base =')).map((line) => line.trim())).toEqual(['$script:Base = "http://127.0.0.1:$port/api/v1"']);
    for (const url of script.match(/https?:\/\/[^\s"'<)]*/g) ?? []) expect(url, url).toBe('http://127.0.0.1:$port/api/v1');
  });

  it('removes only the unique child folder it created, never -WorkDir', () => {
    expect(script).toContain("[guid]::NewGuid().ToString('N')");
    expect(script).toContain("$child = Join-Path $parent ('shipcheck-smoke-' +");
    expect(script).toContain("$WorkChildPattern = '^shipcheck-smoke-[0-9a-f]{32}$'");
    const removals = lines.filter((line) => /Remove-Item|\brmdir\b|\bdel\b/i.test(line) && !line.trim().startsWith('#'));
    expect(removals.map((line) => line.trim())).toEqual(['Remove-Item -LiteralPath $work -Recurse -Force -ErrorAction Stop']);
    expect(mainPart).toContain('if ((Split-Path -Leaf $work) -match $WorkChildPattern)');
    expect(mainPart).not.toMatch(/Remove-Item[^\n]*\$(WorkDir|parent)/);
    // $work is only ever set from the child.
    expect(lines.filter((line) => /^\s*\$work = /.test(line)).map((line) => line.trim())).toEqual(['$work = $null', '$work = Get-LongPath $child']);
  });

  it('runs every native program through Invoke-Native, which cannot throw under ErrorActionPreference Stop', () => {
    const natives = lines.filter((line) => /taskkill|2>&1/.test(line) && !/^\s*(#|Write-Host)/.test(line));
    expect(natives.length).toBeGreaterThan(1);
    for (const line of natives) expect(line, line).toMatch(/Invoke-Native|& \$File @Arguments 2>&1 \| Out-Null/);
    expect(script).toContain("$ErrorActionPreference = 'Continue'");
    expect(script).toContain('finally { $ErrorActionPreference = $previous }');
  });

  it('cleans up without throwing: every cleanup step is in a try/catch and the exit code is always reached', () => {
    const finallyPart = mainPart.slice(mainPart.indexOf('} finally {'), mainPart.indexOf('exit $exitCode'));
    expect(finallyPart.match(/\btry \{/g)?.length).toBe(2);
    expect(finallyPart.match(/\} catch \{/g)?.length).toBe(2);
    expect(mainPart.trimEnd().endsWith('exit $exitCode')).toBe(true);
  });

  it('refuses to touch a machine that already has a ShipCheck, before anything is created or installed', () => {
    expect(script).toContain('function Assert-NoExistingShipCheck');
    expect(script).toContain("Get-Process -Name 'ShipCheck'");
    expect(script).toContain("'HKCU:\\Software\\Microsoft\\Windows\\CurrentVersion\\Uninstall'");
    expect(script).toContain("'HKLM:\\Software\\Microsoft\\Windows\\CurrentVersion\\Uninstall'");
    const at = (needle: string) => mainPart.indexOf(needle);
    const call = at('  Assert-NoExistingShipCheck');
    expect(call).toBeGreaterThan(0);
    expect(call).toBeLessThan(at('New-Item'));
    expect(call).toBeLessThan(at('Install-ShipCheck $installerPath'));
    // The throw becomes a FAIL line and exit code 2.
    expect(mainPart).toMatch(/catch \{\s*Write-Fail \$_\.Exception\.Message\s*\$exitCode = 2/);
  });

  it('checks its claims: loopback-only sockets, per-user install, a clean uninstall, and makes no sandbox claim', () => {
    expect(script).toContain('Get-NetTCPConnection -State Listen');
    expect(script).toContain("$_.LocalAddress -ne '127.0.0.1'");
    expect(script).toContain("Test-LoopbackOnly $backendDir 'backend run'");
    expect(script).toContain("Test-LoopbackOnly $backendDir 'app run'");
    expect(script).toContain('Test-PerUser $script:InstallDir $work');
    expect(script).toContain("Find-UninstallKeys 'HKCU'");
    expect(script).toContain("Find-UninstallKeys 'HKLM'");
    expect(script).toContain('[switch]$RequireNonElevated');
    expect(script).toContain('Find-Shortcuts');
    expect(script).toContain('no ShipCheck uninstall key is left in HKCU or HKLM after the uninstall');
    expect(script).toContain('nothing of the install folder runs after the uninstall');
    // Chromium's sandbox is not checked, so it is not claimed anywhere.
    for (const text of [script, readme, contract]) expect(text).not.toMatch(/sandbox (is )?on\b/i);
    expect(script).not.toMatch(/sandbox stays on/i);
  });

  it('reads API answers through Get-Prop, so a missing field is a FAIL and not a throw', () => {
    expect(script).toContain('function Get-Prop');
    expect(script).toContain("Get-Prop $created.Json 'id'");
    expect(script).toContain("Get-Prop $created.Json 'status'");
    expect(script).toContain("Get-Prop $polled.Json 'status'");
    expect(code).not.toMatch(/\$(project|created|polled)\.Json\.(id|status)/);
  });

  it('waits up to 30 s for the uninstall to finish, names what is left (at most 20 paths), and checks the runs wrote nothing into the install folder', () => {
    expect(script).toContain('$deadline = (Get-Date).AddSeconds(30)');
    expect(script).toContain("Join-Path $InstallDir 'resources\\backend')))) { Start-Sleep");
    expect(script).toContain('left: $(Format-Limited $remaining)');
    expect(script).toContain('[int]$Limit = 20');
    expect(script).toContain("Test-InstallUnchanged $script:InstallDir $itemsBefore 'the backend run'");
    expect(script).toContain("Test-InstallUnchanged $script:InstallDir $itemsBefore 'the app run'");
    // The wait comes before the judgement.
    expect(script.indexOf('AddSeconds(30)')).toBeLessThan(script.indexOf("'ShipCheck.exe is gone after the uninstall'"));
  });

  describe('preflight: the install path must fit the uninstaller (MAX_PATH 259)', () => {
    const constant = (name: string): number => Number(new RegExp(`\\$${name} = (\\d+)`).exec(script)?.[1]);

    /** What the script computes: install folder, a separator, the longest path of the package. */
    const longestPath = (installDir: string) => installDir.length + 1 + constant('MaxPackagePath');
    const fits = (installDir: string) => longestPath(installDir) <= constant('MaxWindowsPath');
    // The work folder the script builds: <WorkDir>\\shipcheck-smoke-<32 hex>\\install.
    const installFor = (workDir: string) => `${workDir}\\shipcheck-smoke-${'0'.repeat(32)}\\install`;

    it('pins the limit and the margin over the longest path of the staged package', () => {
      expect(constant('MaxWindowsPath')).toBe(259);
      expect(constant('MaxPackagePath')).toBeGreaterThanOrEqual(128 + 8);
      expect(constant('MaxPackagePath')).toBeLessThan(200);
      const staged = path.join(lane, 'build', 'stage');
      const roots: Record<string, string> = {
        'backend-app': 'resources\\backend\\quarkus-app',
        'jre-windows': 'resources\\backend\\jre',
        'postgres-windows': 'resources\\backend\\postgres',
      };
      let longest = 0;
      for (const [dir, prefix] of Object.entries(roots)) {
        const root = path.join(staged, dir);
        if (!fs.existsSync(root)) continue;
        for (const entry of fs.readdirSync(root, { recursive: true, withFileTypes: true })) {
          if (!entry.isFile()) continue;
          const relative = path.relative(root, path.join(entry.parentPath, entry.name)).replaceAll('/', '\\');
          longest = Math.max(longest, `${prefix}\\${relative}`.length);
        }
      }
      // Skipped silently when the package was never staged (a clean checkout): the constant is then only pinned above.
      expect(constant('MaxPackagePath')).toBeGreaterThanOrEqual(longest);
    });

    it('runs before the work folder is created and before the installer', () => {
      const main = script.slice(script.indexOf('$WorkChildPattern ='));
      const call = main.indexOf('Assert-InstallPathFits (Join-Path $child ');
      expect(call).toBeGreaterThan(0);
      expect(call).toBeLessThan(main.indexOf('New-Item -ItemType Directory -Path $child'));
      expect(call).toBeLessThan(main.indexOf('Install-ShipCheck $installerPath'));
      expect(script).toContain('$longest = $InstallDir.Length + 1 + $MaxPackagePath');
      expect(script).toContain('if ($longest -gt $MaxWindowsPath) {');
    });

    it('fails with the computed length and a hint, which the main catch turns into exit 2', () => {
      expect(script).toContain('use a shorter -WorkDir');
      expect(script).toContain('is $($InstallDir.Length) characters');
      expect(script).toMatch(/throw "the install folder \$InstallDir is/);
    });

    it('accepts the short folders of a runner and of the docs, and rejects the deep one that left files behind', () => {
      expect(fits(installFor('C:\\sc-smoke'))).toBe(true);
      expect(fits(installFor('D:\\a\\_temp'))).toBe(true);
      expect(fits(installFor('C:\\Users\\someone\\AppData\\Local\\Temp'))).toBe(true);
      // The by-hand run that left 69 files: a work folder deep enough for a 262 character path.
      const deep = `C:\\${'d'.repeat(120)}`;
      expect(fits(installFor(deep))).toBe(false);
      // The edge: exactly 259 passes, 260 does not.
      const room = constant('MaxWindowsPath') - 1 - constant('MaxPackagePath');
      expect(fits('x'.repeat(room))).toBe(true);
      expect(fits('x'.repeat(room + 1))).toBe(false);
    });
  });

  it('has no empty else branch and no stale "not run" claim', () => {
    expect(code).not.toMatch(/else\s*\{\s*\}/);
    expect(script).not.toMatch(/has not run on Windows yet/i);
    expect(readme).not.toMatch(/unproved until someone runs|never started\*\*/);
    expect(contract).not.toMatch(/never started|Until a person runs the Windows installer/);
  });
});

describe('D5 smoke-windows.ps1: the backend gets the environment of the Electron main', () => {
  it('sets exactly the variables of src/main/backend/env.ts, with the same values', () => {
    for (const name of [ENV.port, ENV.token, ENV.origins, ENV.dataDir, ENV.profile]) {
      expect(script, name).toContain(`EnvironmentVariables['${name}']`);
    }
    expect(script).toContain(`$Origin = '${ORIGIN}'`);
    expect(script).toContain("EnvironmentVariables['QUARKUS_PROFILE'] = 'desktop'");
    // SHIPCHECK_ALLOWED_HOSTS is absent, not empty.
    expect(script).not.toContain(`EnvironmentVariables['${ENV.hosts}']`);
    expect(script).toContain('$info.EnvironmentVariables.Clear()');
  });

  it('inherits only the allowlist of env.ts', () => {
    const match = /\$inherited = @\(([^)]*)\)/.exec(script);
    expect(match).not.toBeNull();
    const names = [...(match?.[1] ?? '').matchAll(/'([^']+)'/g)].map((m) => m[1]);
    expect([...names].sort()).toEqual([...INHERITED_NAMES].sort());
    expect(script).toContain("StartsWith('LC_'");
  });

  it('starts the packaged command: bundled java -jar quarkus-run.jar, cwd resources\\backend, stdin kept open', () => {
    expect(script).toContain("Join-Path $BackendDir 'jre\\bin\\java.exe'");
    expect(script).toContain("'-jar \"' + (Join-Path $BackendDir 'quarkus-app\\quarkus-run.jar') + '\"'");
    expect(script).toContain('$info.WorkingDirectory = $BackendDir');
    expect(script).toContain('$info.UseShellExecute = $false');
    expect(script).toContain('$info.RedirectStandardInput = $true');
    expect(script).toContain("Join-Path $InstallDir 'resources\\backend'");
  });

  it('uses the grace period of the contract and a 43 character base64url token on a free loopback port', () => {
    expect(script).toContain(`$StopGraceSec = ${STOP_GRACE_MS / 1000}`);
    expect(script).toContain('New-Object byte[] 32');
    expect(script).toContain(".TrimEnd('=').Replace('+', '-').Replace('/', '_')");
    expect(script).toContain('[System.Net.IPAddress]::Loopback, 0');
    expect(script).toContain('http://127.0.0.1:$port/api/v1');
  });
});

describe('D5 smoke-windows.ps1: Windows PowerShell 5.1 syntax only', () => {
  it('uses no automatic variable in a param() default (PSScriptRoot is empty there in 5.1)', () => {
    const start = script.indexOf('param(');
    expect(start).toBeGreaterThan(0);
    let depth = 0;
    let end = start;
    for (let i = start + 5; i < script.length; i += 1) {
      if (script[i] === '(') depth += 1;
      if (script[i] === ')') {
        if (depth === 0) {
          end = i;
          break;
        }
        depth -= 1;
      }
    }
    const block = script.slice(start, end);
    expect(block).not.toMatch(/\$PSScriptRoot|\$MyInvocation|\$PSCommandPath|\$PWD|\$PSBoundParameters|\$env:/i);
    expect(block).not.toMatch(/=\s*\(/);
  });

  it('uses no PowerShell 7 operator or parameter', () => {
    expect(code).not.toMatch(/\?\?|\?\.|\?\[|&&|\|\||-Parallel|-AsHashtable|-SkipHttpErrorCheck|-NoProxy|\$IsWindows|\bpwsh\b/);
    // A ternary needs ` ? ` followed by ` : `.
    expect(code).not.toMatch(/\)\s+\?\s+[^|\n]+\s:\s/);
  });

  it('declares no module and no install: nothing beyond what Windows ships', () => {
    expect(code).not.toMatch(/Install-Module|Install-Package|Import-Module|#requires|choco|winget|scoop|npm |\bnode\b|Invoke-Expression|\biex\b/i);
    expect(script).not.toMatch(/Invoke-WebRequest[^\n]*https?:\/\//);
  });

  it('has balanced braces, parentheses and brackets', () => {
    const count = (char: string) => code.split(char).length - 1;
    expect(count('{')).toBe(count('}'));
    expect(count('(')).toBe(count(')'));
    expect(count('[')).toBe(count(']'));
  });

  it('parses without errors when a PowerShell is on the path', (context) => {
    const probe = ['pwsh', 'powershell'].find((exe) => {
      const result = spawnSync(exe, ['-NoProfile', '-Command', '1'], { encoding: 'utf8' });
      return result.error === undefined && result.status === 0;
    });
    if (probe === undefined) return context.skip();
    const file = path.join(lane, 'scripts', 'smoke-windows.ps1');
    const command =
      `$e = $null; $t = $null; [void][System.Management.Automation.Language.Parser]::ParseFile('${file.replaceAll("'", "''")}', [ref]$t, [ref]$e); ` +
      `if ($e.Count -gt 0) { $e | ForEach-Object { $_.Message + ' line ' + $_.Extent.StartLineNumber }; exit 1 }`;
    const result = spawnSync(probe, ['-NoProfile', '-Command', command], { encoding: 'utf8' });
    expect(result.stdout + result.stderr).toBe('');
    expect(result.status).toBe(0);
  });
});

describe('D5 smoke-windows.ps1: the embedded zip fixtures', () => {
  const embedded = (name: string): Buffer => {
    const match = new RegExp(`\\$${name} = '([A-Za-z0-9+/=]+)'`).exec(script);
    expect(match, name).not.toBeNull();
    return Buffer.from(match?.[1] ?? '', 'base64');
  };

  /** Reads the single stored entry of a zip written like tinyZip in packaging/smoke.mjs, checking every field. */
  function readTinyZip(zip: Buffer) {
    expect(zip.readUInt32LE(0)).toBe(0x04034b50);
    expect(zip.readUInt16LE(6) & 0x0800, 'no UTF-8 flag').toBe(0);
    expect(zip.readUInt16LE(8), 'stored').toBe(0);
    const crc = zip.readUInt32LE(14);
    const size = zip.readUInt32LE(18);
    const nameLength = zip.readUInt16LE(26);
    const name = zip.subarray(30, 30 + nameLength);
    const data = zip.subarray(30 + nameLength, 30 + nameLength + size);
    expect(crc32(data)).toBe(crc);
    const central = 30 + nameLength + size;
    expect(zip.readUInt32LE(central)).toBe(0x02014b50);
    expect(zip.readUInt32LE(central + 16)).toBe(crc);
    expect(zip.readUInt16LE(central + 28)).toBe(nameLength);
    expect(zip.subarray(central + 46, central + 46 + nameLength).equals(name)).toBe(true);
    const end = central + 46 + nameLength;
    expect(zip.readUInt32LE(end)).toBe(0x06054b50);
    expect(zip.readUInt32LE(end + 16), 'central directory offset').toBe(central);
    expect(zip.length).toBe(end + 22);
    return { name, data: data.toString('utf8') };
  }

  it('the plain zip holds readme.txt', () => {
    const { name, data } = readTinyZip(embedded('PlainZipBase64'));
    expect(name.toString('latin1')).toBe('readme.txt');
    expect(data).toBe('a tiny build\n');
  });

  it('the Latin-1 zip names its entry caf(e acute).txt in Latin-1, which is not valid UTF-8', () => {
    const { name, data } = readTinyZip(embedded('Latin1ZipBase64'));
    expect([...name]).toEqual([0x63, 0x61, 0x66, 0xe9, 0x2e, 0x74, 0x78, 0x74]);
    expect(() => new TextDecoder('utf-8', { fatal: true }).decode(name)).toThrow();
    expect(data).toBe('a tiny build\n');
  });

  it('the folder fixture has the same content as the Linux smoke', () => {
    expect(script).toContain('GetBytes("a tiny build`n")');
    expect(fs.readFileSync(path.join(lane, 'packaging', 'smoke.mjs'), 'utf8')).toContain("'a tiny build\\n'");
  });
});
