<#
.SYNOPSIS
  Proves that the Windows installer of ShipCheck installs and that the packaged backend runs (task D5).

.DESCRIPTION
  Windows PowerShell 5.1 compatible, no module and no tool beyond what Windows ships. It is the Windows
  twin of desktop/packaging/smoke.mjs (docs/desktop.md 14.9):

    1. install the NSIS installer silently (/S, /D=<folder>), per user, no administrator rights
    2. check the installed layout (program, Java runtime, PostgreSQL, backend jar, legal files, file version)
    3. start the bundled backend with the bundled Java runtime, the way the Electron main does (docs/desktop.md 2.5, 2.6):
       profile desktop, cwd <resources>\backend, stdin kept open as the lifeline, a generated token and a free
       port, SHIPCHECK_ALLOWED_ORIGINS=app://shipcheck, SHIPCHECK_DATA_DIR=<work>\backend-data
    4. wait for GET /api/v1/health, then a project and three runs (folder, plain zip, zip whose entry name is not UTF-8)
    5. stop it by closing stdin: exit 0 within the grace period (10 s), no java.exe or postgres.exe of the install left
    6. start ShipCheck.exe itself on a fresh user-data folder, wait for the shell to log `ready`, check the
       processes it spawned, close the window, check exit 0 and that nothing is left (skip with -SkipApp)
    7. silently uninstall

  It prints one `ok` or `FAIL` line per check, always runs every check it can, never prints the token and
  exits 1 when any check failed (2 when it could not even start: no installer, no install).

  It passed once by hand on a Windows 11 developer machine (2026-12-16, 0.2.0.1); the run on a GitHub
  runner is task X7's (desktop/README.md). It refuses to run (exit 2, before touching anything) when a
  ShipCheck is already installed (an uninstall key under HKCU or HKLM) or running on the machine.

.PARAMETER Installer
  Path of ShipCheck-<version>-win-x64-setup.exe. Default: the one file of that name in -ReleaseDir.

.PARAMETER ReleaseDir
  Where to look for the installer when -Installer is not given. Default: desktop\release.

.PARAMETER WorkDir
  A parent folder. The script creates one new child folder in it (shipcheck-smoke-<guid>) for everything it
  writes (install folder, data, logs) and removes only that child at the end, never -WorkDir itself, unless
  -KeepWorkDir is given. Default parent: $env:RUNNER_TEMP or the temporary folder.

.PARAMETER RequireNonElevated
  Fail when the script itself runs elevated. Without it the elevation state is only reported (a CI runner's
  user is an administrator), and the no-administrator claim is then not proved by that run.

.PARAMETER ReadyTimeoutSec
  How long to wait for the backend (and the app) to become ready. Default 240 (the first start builds the
  database cluster).

.PARAMETER SkipApp
  Do not start ShipCheck.exe itself (step 6).

.PARAMETER KeepWorkDir
  Keep the work folder (logs of both runs are in it) instead of removing it.
#>
[CmdletBinding()]
param(
  [string]$Installer,
  [string]$ReleaseDir,
  [string]$WorkDir,
  [int]$ReadyTimeoutSec = 240,
  [switch]$SkipApp,
  [switch]$KeepWorkDir,
  [switch]$RequireNonElevated
)

Set-StrictMode -Version 2.0
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
# The session token must never reach a proxy: no request of this script uses one (and every URI is 127.0.0.1).
[System.Net.WebRequest]::DefaultWebProxy = $null

# The numbers of docs/desktop.md 2.9 (STOP_GRACE_MS) and of the Linux smoke.
$StopGraceSec = 10
$AppStopTimeoutSec = 30
$Origin = 'app://shipcheck'
# The NSIS uninstaller cannot delete a file whose full path is longer than 259 characters (MAX_PATH): it leaves it
# and every folder above it. The longest path inside the package, relative to the install folder, measured on the
# staged files (desktop/build/stage, 2026-12-16), is 128 characters
# (resources\backend\quarkus-app\lib\main\org.eclipse.microprofile.context-propagation.microprofile-context-propagation-api-1.3.jar).
# 144 leaves room for longer dependency names; tests/unit/smoke-windows.test.ts pins it against the staged files.
$MaxPackagePath = 144
$MaxWindowsPath = 259

$script:Failures = 0
$script:Token = ''
$script:InstallDir = ''

# ---- reporting ---------------------------------------------------------------------------------------------------

function Write-Ok([string]$Message) { Write-Host "ok   $Message" }

function Write-Fail([string]$Message) {
  $script:Failures++
  Write-Host ('FAIL ' + (Hide-Secret $Message))
}

# One ok or FAIL line; returns the condition so that a caller can skip what depends on it.
function Test-Check([bool]$Condition, [string]$Message) {
  if ($Condition) { Write-Ok $Message } else { Write-Fail $Message }
  return $Condition
}

# The token is never printed: every text that can carry backend output goes through here.
function Hide-Secret([string]$Text) {
  if ([string]::IsNullOrEmpty($Text)) { return '' }
  if ($script:Token.Length -gt 0) { return $Text.Replace($script:Token, '<token>') }
  return $Text
}

function Show-Tail([string]$Title, [string]$Text, [int]$Lines = 30) {
  $all = @((Hide-Secret $Text) -split "\r?\n")
  $tail = $all | Select-Object -Last $Lines
  Write-Host "--- $Title (last $Lines lines) ---"
  foreach ($line in $tail) { Write-Host $line }
}

function Get-FileText([string]$Path) {
  if (Test-Path -LiteralPath $Path) {
    try {
      $stream = New-Object System.IO.FileStream($Path, [System.IO.FileMode]::Open, [System.IO.FileAccess]::Read, [System.IO.FileShare]::ReadWrite)
      try { return (New-Object System.IO.StreamReader($stream)).ReadToEnd() } finally { $stream.Dispose() }
    } catch { return '' }
  }
  return ''
}

# ---- paths and processes -----------------------------------------------------------------------------------------

Add-Type -Namespace ShipCheck -Name Native -MemberDefinition @'
[System.Runtime.InteropServices.DllImport("kernel32.dll", CharSet = System.Runtime.InteropServices.CharSet.Unicode)]
public static extern uint GetLongPathName(string shortPath, System.Text.StringBuilder longPath, uint length);
'@

# Process paths are reported with long names; a temporary folder may be given with 8.3 names (RUNNER~1).
function Get-LongPath([string]$Path) {
  $builder = New-Object System.Text.StringBuilder 1024
  $length = [ShipCheck.Native]::GetLongPathName($Path, $builder, 1024)
  if ($length -gt 0 -and $length -lt 1024) { return $builder.ToString() }
  return $Path
}

# The processes whose program lives under $Root (and, when given, is one of $Names).
function Get-ProcessesUnder([string]$Root, [string[]]$Names) {
  $prefix = $Root.TrimEnd('\') + '\'
  $found = @()
  foreach ($proc in @(Get-CimInstance -ClassName Win32_Process)) {
    $path = [string]$proc.ExecutablePath
    if ([string]::IsNullOrEmpty($path)) { continue }
    if (-not $path.StartsWith($prefix, [System.StringComparison]::OrdinalIgnoreCase)) { continue }
    if ($null -ne $Names -and $Names.Count -gt 0 -and -not ($Names -contains $proc.Name)) { continue }
    $found += $proc
  }
  return $found
}

# A native program under $ErrorActionPreference = 'Stop': in Windows PowerShell 5.1 its stderr (2>&1) becomes a
# terminating error. Never throws; the exit code is $LASTEXITCODE for the caller that wants it.
function Invoke-Native([string]$File, [string[]]$Arguments) {
  $previous = $ErrorActionPreference
  $ErrorActionPreference = 'Continue'
  try { & $File @Arguments 2>&1 | Out-Null } catch { Write-Host "note $File could not run: $($_.Exception.Message)" } finally { $ErrorActionPreference = $previous }
}

function Stop-ProcessTree([int]$ProcessId) {
  Invoke-Native "$env:SystemRoot\System32\taskkill.exe" @('/PID', [string]$ProcessId, '/T', '/F')
}

# Every listening TCP socket owned by the java.exe and postgres.exe of $Root is on 127.0.0.1 (docs/desktop.md 2.4, 2.9).
function Test-LoopbackOnly([string]$Root, [string]$Label) {
  $owned = @(Get-ProcessesUnder $Root @('java.exe', 'postgres.exe') | ForEach-Object { [int]$_.ProcessId })
  if (-not (Test-Check ($owned.Count -gt 0) "${Label}: java.exe or postgres.exe of the install run, so their sockets can be checked")) { return }
  $listening = @()
  try { $listening = @(Get-NetTCPConnection -State Listen -ErrorAction Stop | Where-Object { $owned -contains [int]$_.OwningProcess }) } catch { $listening = @() }
  if (-not (Test-Check ($listening.Count -gt 0) "${Label}: the backend processes listen on at least one TCP socket")) { return }
  $others = @($listening | Where-Object { $_.LocalAddress -ne '127.0.0.1' })
  $ports = (@($listening | ForEach-Object { [string]$_.LocalPort } | Sort-Object -Unique)) -join ', '
  $bad = (@($others | ForEach-Object { "$($_.LocalAddress):$($_.LocalPort)" })) -join ', '
  [void](Test-Check ($others.Count -eq 0) "${Label}: all $($listening.Count) listening sockets of the install (ports $ports) are on 127.0.0.1 $(if ($others.Count -gt 0) { '(not: ' + $bad + ')' })")
}

function Stop-ProcessesUnder([string]$Root) {
  foreach ($proc in @(Get-ProcessesUnder $Root $null)) {
    Stop-ProcessTree ([int]$proc.ProcessId)
  }
}

function Format-Processes($Processes) {
  return (@($Processes) | ForEach-Object { "$($_.ProcessId) $($_.Name)" }) -join '; '
}

# ---- the machine: existing install, per-user proof, shortcuts ------------------------------------------------------

$UninstallRoots = @(
  @{ Hive = 'HKCU'; Path = 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Uninstall' },
  @{ Hive = 'HKLM'; Path = 'HKLM:\Software\Microsoft\Windows\CurrentVersion\Uninstall' },
  @{ Hive = 'HKLM'; Path = 'HKLM:\Software\WOW6432Node\Microsoft\Windows\CurrentVersion\Uninstall' }
)

# A property of an object, or $null when it has none (StrictMode makes a missing property a throw).
function Get-Prop($Object, [string]$Name) {
  if ($null -eq $Object) { return $null }
  $property = $Object.PSObject.Properties[$Name]
  if ($null -eq $property) { return $null }
  return $property.Value
}

# The uninstall keys whose DisplayName starts with ShipCheck, in HKCU or HKLM; each is @{ Hive; Key }.
function Find-UninstallKeys([string]$OnlyHive) {
  $found = @()
  foreach ($root in $UninstallRoots) {
    if ($OnlyHive -and $root.Hive -ne $OnlyHive) { continue }
    if (-not (Test-Path -LiteralPath $root.Path)) { continue }
    foreach ($key in @(Get-ChildItem -LiteralPath $root.Path -ErrorAction SilentlyContinue)) {
      $name = [string](Get-Prop (Get-ItemProperty -LiteralPath $key.PSPath -ErrorAction SilentlyContinue) 'DisplayName')
      if ($name.StartsWith('ShipCheck', [System.StringComparison]::OrdinalIgnoreCase)) { $found += @{ Hive = $root.Hive; Key = $key.Name } }
    }
  }
  return $found
}

# Start Menu and Desktop shortcuts named ShipCheck*, of this user and of all users.
function Find-Shortcuts {
  $folders = @()
  foreach ($special in @('Programs', 'CommonPrograms', 'Desktop', 'CommonDesktopDirectory')) {
    try { $folders += [Environment]::GetFolderPath($special) } catch { }
  }
  $found = @()
  foreach ($folder in @($folders | Where-Object { $_ -and (Test-Path -LiteralPath $_) } | Select-Object -Unique)) {
    $found += @(Get-ChildItem -LiteralPath $folder -Filter 'ShipCheck*.lnk' -Recurse -Depth 1 -ErrorAction SilentlyContinue | ForEach-Object { $_.FullName })
  }
  return $found
}

function Test-Elevated {
  $principal = New-Object System.Security.Principal.WindowsPrincipal([System.Security.Principal.WindowsIdentity]::GetCurrent())
  return $principal.IsInRole([System.Security.Principal.WindowsBuiltInRole]::Administrator)
}

# The install folder must be shallow enough for the uninstaller (see $MaxPackagePath). Throws (exit 2) before the
# installer runs.
function Assert-InstallPathFits([string]$InstallDir) {
  $longest = $InstallDir.Length + 1 + $MaxPackagePath
  if ($longest -gt $MaxWindowsPath) {
    throw "the install folder $InstallDir is $($InstallDir.Length) characters; with the longest path of the package below it ($MaxPackagePath) a file would have $longest, over the $MaxWindowsPath that the uninstaller can delete and it would leave files behind; use a shorter -WorkDir (for example C:\sc-smoke)"
  }
  Write-Ok "the install folder is $($InstallDir.Length) characters; the longest path of the package would be $longest (limit $MaxWindowsPath)"
}

# Before anything is touched: a ShipCheck that is installed or running is somebody's, and an uninstall at the end
# would remove it. Throws (exit 2) with the reason.
function Assert-NoExistingShipCheck {
  $keys = @(Find-UninstallKeys '')
  if ($keys.Count -gt 0) {
    throw "a ShipCheck is already installed on this machine ($(($keys | ForEach-Object { $_.Key }) -join '; ')); uninstall it first, this script would otherwise replace it"
  }
  $running = @(Get-Process -Name 'ShipCheck' -ErrorAction SilentlyContinue)
  if ($running.Count -gt 0) {
    throw "ShipCheck.exe is already running ($(($running | ForEach-Object { $_.Id }) -join ', ')); close it first"
  }
}

# ---- fixtures ----------------------------------------------------------------------------------------------------

# The two zips of the Linux smoke (tinyZip in packaging/smoke.mjs), one stored entry "readme.txt" with the
# content "a tiny build\n". The second one is named "caf<0xE9>.txt" in Latin-1, without the UTF-8 flag, so its
# entry name is not valid UTF-8. tests/unit/smoke-windows.test.ts decodes them and checks every field.
$PlainZipBase64 = 'UEsDBBQAAAAAAAAAAADldYPdDQAAAA0AAAAKAAAAcmVhZG1lLnR4dGEgdGlueSBidWlsZApQSwECFAAUAAAAAAAAAAAA5XWD3Q0AAAANAAAACgAAAAAAAAAAAAAAAAAAAAAAcmVhZG1lLnR4dFBLBQYAAAAAAQABADgAAAA1AAAAAAA='
$Latin1ZipBase64 = 'UEsDBBQAAAAAAAAAAADldYPdDQAAAA0AAAAIAAAAY2Fm6S50eHRhIHRpbnkgYnVpbGQKUEsBAhQAFAAAAAAAAAAAAOV1g90NAAAADQAAAAgAAAAAAAAAAAAAAAAAAAAAAGNhZukudHh0UEsFBgAAAAABAAEANgAAADMAAAAAAA=='

function New-Fixtures([string]$Root) {
  $folder = Join-Path $Root 'folder'
  New-Item -ItemType Directory -Path $folder -Force | Out-Null
  [System.IO.File]::WriteAllBytes((Join-Path $folder 'readme.txt'), [System.Text.Encoding]::ASCII.GetBytes("a tiny build`n"))
  [System.IO.File]::WriteAllBytes((Join-Path $Root 'plain.zip'), [Convert]::FromBase64String($PlainZipBase64))
  [System.IO.File]::WriteAllBytes((Join-Path $Root 'latin1.zip'), [Convert]::FromBase64String($Latin1ZipBase64))
}

# ---- the backend API ---------------------------------------------------------------------------------------------

# One request; returns @{ Status; Json } and never throws on an HTTP error status (Status 0: no answer).
function Invoke-Api([string]$Method, [string]$Path, $Body = $null, [int]$TimeoutSec = 30) {
  $request = @{
    Uri             = $script:Base + $Path
    Method          = $Method
    Headers         = @{ Authorization = "Bearer $($script:Token)" }
    UseBasicParsing = $true
    TimeoutSec      = $TimeoutSec
  }
  if ($null -ne $Body) {
    $request['Body'] = ($Body | ConvertTo-Json -Depth 5 -Compress)
    $request['ContentType'] = 'application/json'
  }
  $status = 0
  $content = ''
  try {
    $response = Invoke-WebRequest @request
    $status = [int]$response.StatusCode
    $content = [string]$response.Content
  } catch {
    $failure = $_.Exception
    if ($failure -is [System.Net.WebException] -and $null -ne $failure.Response) {
      $status = [int]$failure.Response.StatusCode
      try { $content = (New-Object System.IO.StreamReader($failure.Response.GetResponseStream())).ReadToEnd() } catch { $content = '' }
    }
  }
  $json = $null
  if ($content.Length -gt 0) { try { $json = $content | ConvertFrom-Json } catch { $json = $null } }
  return @{ Status = $status; Json = $json }
}

# ---- steps -------------------------------------------------------------------------------------------------------

function Find-Installer {
  if (-not [string]::IsNullOrEmpty($Installer)) {
    if (-not (Test-Path -LiteralPath $Installer -PathType Leaf)) { throw "the installer $Installer does not exist" }
    return (Resolve-Path -LiteralPath $Installer).Path
  }
  # $PSScriptRoot is empty inside param() defaults in Windows PowerShell 5.1, so the default is resolved here.
  $releaseDir = $ReleaseDir
  if ([string]::IsNullOrEmpty($releaseDir)) { $releaseDir = Join-Path (Split-Path -Parent $PSScriptRoot) 'release' }
  $candidates = @(Get-ChildItem -LiteralPath $releaseDir -Filter 'ShipCheck-*-win-x64-setup.exe' -File -ErrorAction SilentlyContinue)
  if ($candidates.Count -ne 1) { throw "expected one ShipCheck-<version>-win-x64-setup.exe in $releaseDir, found $($candidates.Count)" }
  return $candidates[0].FullName
}

function Install-ShipCheck([string]$InstallerPath, [string]$InstallDir) {
  # NSIS: /S is silent; /D= sets the install folder, must be the last argument, takes the rest of the line
  # and takes no quotes. The installer is per user (docs/desktop.md 14.1), so it needs no administrator rights.
  $started = Get-Date
  $process = Start-Process -FilePath $InstallerPath -ArgumentList "/S /D=$InstallDir" -Wait -PassThru
  $seconds = [int]((Get-Date) - $started).TotalSeconds
  [void](Test-Check ($process.ExitCode -eq 0) "installer exited 0 after $seconds s (exit code $($process.ExitCode))")
  # The installer may hand over to a copy of itself; wait for the program to appear.
  $deadline = (Get-Date).AddSeconds(60)
  while (-not (Test-Path -LiteralPath (Join-Path $InstallDir 'ShipCheck.exe')) -and (Get-Date) -lt $deadline) { Start-Sleep -Milliseconds 500 }
  $installed = Test-Check (Test-Path -LiteralPath (Join-Path $InstallDir 'ShipCheck.exe') -PathType Leaf) 'the installer honoured /D: ShipCheck.exe is in the chosen folder'
  # The installer must not start the application in a silent install.
  Start-Sleep -Seconds 2
  $running = @(Get-ProcessesUnder $InstallDir $null)
  if ($running.Count -gt 0) {
    Write-Host "note the installer left processes running ($(Format-Processes $running)); stopping them"
    Stop-ProcessesUnder $InstallDir
  }
  return $installed
}

# The install is per user (docs/desktop.md 14.1): the folder is the one asked for, under the work folder, the
# uninstall key is in HKCU and not in HKLM. Elevation is reported; it only fails with -RequireNonElevated.
function Test-PerUser([string]$InstallDir, [string]$Work) {
  $elevated = Test-Elevated
  if ($RequireNonElevated) {
    [void](Test-Check (-not $elevated) 'the script runs without administrator rights, so the install needed none')
  } elseif ($elevated) {
    Write-Host 'note the script runs elevated: the per-user install is checked by its registry key and folder, but that no administrator rights are needed is NOT proved by this run'
  } else {
    Write-Ok 'the script runs without administrator rights, so the install needed none'
  }
  [void](Test-Check ($InstallDir.StartsWith($Work.TrimEnd('\') + '\', [System.StringComparison]::OrdinalIgnoreCase)) 'the install folder is under the work folder')
  [void](Test-Check (@(Find-UninstallKeys 'HKCU').Count -ge 1) 'the installer registered a ShipCheck uninstall key under HKCU (per user)')
  [void](Test-Check (@(Find-UninstallKeys 'HKLM').Count -eq 0) 'no ShipCheck uninstall key under HKLM (not per machine)')
}

# Every file and folder under $Root, relative to $Root, sorted; empty when $Root does not exist.
function Get-RelativeItems([string]$Root) {
  if (-not (Test-Path -LiteralPath $Root)) { return @() }
  $prefix = $Root.TrimEnd('\') + '\'
  return @(Get-ChildItem -LiteralPath $Root -Recurse -Force -ErrorAction SilentlyContinue | ForEach-Object { $_.FullName.Substring($prefix.Length) } | Sort-Object)
}

function Format-Limited($Items, [int]$Limit = 20) {
  $all = @($Items)
  $text = (@($all | Select-Object -First $Limit)) -join ', '
  if ($all.Count -gt $Limit) { $text += ", ... ($($all.Count - $Limit) more)" }
  return $text
}

# The backend and the app run with the working directory resources\backend (docs/desktop.md 2.6), as the Electron
# main does. They must not write anything into the install folder (it is read-only for a user in Program Files).
function Test-InstallUnchanged([string]$InstallDir, $Before, [string]$Label) {
  $added = @(Get-RelativeItems $InstallDir | Where-Object { @($Before) -notcontains $_ })
  [void](Test-Check ($added.Count -eq 0) "$Label wrote nothing into the install folder ($(Format-Limited $added))")
}

function Test-Layout([string]$InstallDir, [string]$Version) {
  $resources = Join-Path $InstallDir 'resources'
  $files = @(
    'ShipCheck.exe',
    'LICENSES.chromium.html',
    'resources\app.asar',
    'resources\backend\jre\bin\java.exe',
    'resources\backend\postgres\bin\postgres.exe',
    'resources\backend\postgres\bin\initdb.exe',
    'resources\backend\postgres\bin\pg_ctl.exe',
    'resources\backend\quarkus-app\quarkus-run.jar',
    'resources\legal\LICENSE.txt',
    'resources\legal\THIRD_PARTY_NOTICES.md',
    'resources\legal\README.txt',
    'resources\legal\POSTGRESQL-LICENSE.txt',
    'resources\backend\jre\legal\java.base\LICENSE',
    'resources\backend\jre\legal\java.base\ASSEMBLY_EXCEPTION'
  )
  foreach ($relative in $files) {
    [void](Test-Check (Test-Path -LiteralPath (Join-Path $InstallDir $relative) -PathType Leaf) "installed: $relative")
  }
  [void](Test-Check (-not (Test-Path -LiteralPath (Join-Path $resources 'app-update.yml'))) 'no app-update.yml (no update channel)')
  $exe = Join-Path $InstallDir 'ShipCheck.exe'
  if (Test-Path -LiteralPath $exe) {
    $fileVersion = (Get-Item -LiteralPath $exe).VersionInfo.FileVersion
    [void](Test-Check ($fileVersion -eq $Version) "ShipCheck.exe carries the file version $Version (found $fileVersion)")
  }
}

# The same environment as buildBackendEnvironment('packaged', 'win32') in src/main/backend/env.ts: an allowlist of
# the user's environment, then the variables of docs/desktop.md 2.5. SHIPCHECK_ALLOWED_HOSTS is absent.
function New-BackendStartInfo([string]$BackendDir, [int]$Port, [string]$DataDir) {
  $info = New-Object System.Diagnostics.ProcessStartInfo
  $info.FileName = Join-Path $BackendDir 'jre\bin\java.exe'
  $info.Arguments = '-jar "' + (Join-Path $BackendDir 'quarkus-app\quarkus-run.jar') + '"'
  $info.WorkingDirectory = $BackendDir
  $info.UseShellExecute = $false
  $info.CreateNoWindow = $true
  $info.RedirectStandardInput = $true
  $info.RedirectStandardOutput = $true
  $info.RedirectStandardError = $true
  $info.EnvironmentVariables.Clear()
  $inherited = @('PATH', 'HOME', 'USERPROFILE', 'APPDATA', 'LOCALAPPDATA', 'SystemRoot', 'TEMP', 'TMP', 'TMPDIR', 'LANG')
  foreach ($item in @(Get-ChildItem Env:)) {
    if (($inherited -contains $item.Name) -or $item.Name.StartsWith('LC_', [System.StringComparison]::OrdinalIgnoreCase)) {
      $info.EnvironmentVariables[$item.Name] = $item.Value
    }
  }
  $info.EnvironmentVariables['SHIPCHECK_PORT'] = [string]$Port
  $info.EnvironmentVariables['SHIPCHECK_SESSION_TOKEN'] = $script:Token
  $info.EnvironmentVariables['SHIPCHECK_ALLOWED_ORIGINS'] = $Origin
  $info.EnvironmentVariables['SHIPCHECK_DATA_DIR'] = $DataDir
  $info.EnvironmentVariables['QUARKUS_PROFILE'] = 'desktop'
  return $info
}

function Test-BackendRun([string]$InstallDir, [string]$Work) {
  $backendDir = Join-Path $InstallDir 'resources\backend'
  $dataDir = Join-Path $Work 'backend-data'
  New-Item -ItemType Directory -Path $dataDir -Force | Out-Null

  # The token: 32 random bytes, base64url without padding (43 characters, docs/desktop.md 2.3).
  $bytes = New-Object byte[] 32
  $generator = [System.Security.Cryptography.RandomNumberGenerator]::Create()
  $generator.GetBytes($bytes)
  $generator.Dispose()
  $script:Token = [Convert]::ToBase64String($bytes).TrimEnd('=').Replace('+', '-').Replace('/', '_')

  # A free loopback port (docs/desktop.md 2.4).
  $listener = New-Object System.Net.Sockets.TcpListener([System.Net.IPAddress]::Loopback, 0)
  $listener.Start()
  $port = ([System.Net.IPEndPoint]$listener.LocalEndpoint).Port
  $listener.Stop()
  $script:Base = "http://127.0.0.1:$port/api/v1"

  $backend = New-Object System.Diagnostics.Process
  $backend.StartInfo = New-BackendStartInfo $backendDir $port $dataDir
  $stdout = $null
  $stderr = $null
  try {
    [void]$backend.Start()
    # Read both pipes continuously (a full pipe would block the backend); the text is read at the end.
    $stdout = $backend.StandardOutput.ReadToEndAsync()
    $stderr = $backend.StandardError.ReadToEndAsync()
    Write-Ok "backend started from the install folder (java.exe pid $($backend.Id), port $port)"

    # Health, two-phase in the app; here: the first 200 answer within the timeout.
    $started = Get-Date
    $healthy = $false
    while (((Get-Date) - $started).TotalSeconds -lt $ReadyTimeoutSec) {
      if ($backend.HasExited) { break }
      $health = Invoke-Api 'GET' '/health' $null 5
      if ($health.Status -eq 200) { $healthy = $true; break }
      Start-Sleep -Milliseconds 500
    }
    if ($backend.HasExited) {
      Write-Fail "the backend exited with $($backend.ExitCode) before it was healthy (78 = configuration, 69 = database)"
    } elseif (-not $healthy) {
      Write-Fail "the backend was not healthy after $ReadyTimeoutSec s"
    } else {
      Write-Ok ("GET /api/v1/health answered 200 after {0:N1} s" -f ((Get-Date) - $started).TotalSeconds)
    }

    if ($healthy) {
      $java = @(Get-ProcessesUnder $backendDir @('java.exe'))
      [void](Test-Check ($java.Count -eq 1) "exactly one java.exe runs from resources\backend\jre (found $($java.Count))")
      $postgres = @(Get-ProcessesUnder $backendDir @('postgres.exe'))
      [void](Test-Check ($postgres.Count -ge 1) "postgres.exe runs from resources\backend\postgres ($($postgres.Count) processes)")
      $normalized = (Join-Path $dataDir 'postgres\data').Replace('/', '\').ToLowerInvariant()
      $onData = @($postgres | Where-Object { ([string]$_.CommandLine).Replace('/', '\').ToLowerInvariant().Contains($normalized) })
      [void](Test-Check ($onData.Count -ge 1) 'postgres.exe runs on <data>\postgres\data')
      Test-LoopbackOnly $backendDir 'backend run'

      $inputs = Join-Path $Work 'inputs'
      New-Fixtures $inputs
      $project = Invoke-Api 'POST' '/projects' @{ name = 'smoke' }
      if (Test-Check ($project.Status -eq 201) "POST /projects answered 201 (got $($project.Status))") {
        $projectId = Get-Prop $project.Json 'id'
        $projectOk = Test-Check ($null -ne $projectId) 'the project answer carries an id'
        $runs = @(
          @{ Label = 'a folder'; Kind = 'folder'; Item = 'folder' },
          @{ Label = 'a plain zip'; Kind = 'zip'; Item = 'plain.zip' },
          @{ Label = 'a zip with a Latin-1 entry name'; Kind = 'zip'; Item = 'latin1.zip' }
        )
        foreach ($run in $runs) {
          if (-not $projectOk) { break }
          $created = Invoke-Api 'POST' "/projects/$projectId/runs" @{ input = @{ kind = $run.Kind; path = (Join-Path $inputs $run.Item) } }
          if (-not (Test-Check ($created.Status -eq 202) "POST runs over $($run.Label) answered 202 (got $($created.Status))")) { continue }
          $runId = Get-Prop $created.Json 'id'
          if (-not (Test-Check ($null -ne $runId) "the run over $($run.Label) carries an id")) { continue }
          $state = [string](Get-Prop $created.Json 'status')
          for ($i = 0; $i -lt 120 -and $state -ne 'completed' -and $state -ne 'failed'; $i++) {
            Start-Sleep -Milliseconds 500
            $polled = Invoke-Api 'GET' "/runs/$runId"
            $polledState = Get-Prop $polled.Json 'status'
            if ($null -ne $polledState) { $state = [string]$polledState }
          }
          [void](Test-Check ($state -eq 'completed') "the run over $($run.Label) ended completed (was $state)")
        }
      }
    }

    # The stop request of the desktop profile: end of file on stdin (docs/desktop.md 2.6, 6.1).
    if (-not $backend.HasExited) {
      $stopWatch = [System.Diagnostics.Stopwatch]::StartNew()
      $backend.StandardInput.Close()
      $exited = $backend.WaitForExit($StopGraceSec * 1000)
      $seconds = $stopWatch.Elapsed.TotalSeconds
      if ($exited) {
        [void](Test-Check ($backend.ExitCode -eq 0) ("stdin EOF stopped the backend with exit code {0} after {1:N1} s (limit {2} s)" -f $backend.ExitCode, $seconds, $StopGraceSec))
      } else {
        Write-Fail "the backend did not exit within $StopGraceSec s of stdin EOF"
      }
    }
  } finally {
    if (-not $backend.HasExited) { Stop-ProcessTree $backend.Id }
  }
  Start-Sleep -Seconds 1
  $left = @(Get-ProcessesUnder $backendDir @('java.exe', 'postgres.exe'))
  [void](Test-Check ($left.Count -eq 0) "no java.exe and no postgres.exe of the install folder left after the stop ($(Format-Processes $left))")
  if ($left.Count -gt 0) { Stop-ProcessesUnder $backendDir }

  $out = ''
  $err = ''
  try { if ($null -ne $stdout) { $out = $stdout.Result } } catch { $out = '' }
  try { if ($null -ne $stderr) { $err = $stderr.Result } } catch { $err = '' }
  $log = Hide-Secret ($out + "`n" + $err)
  Set-Content -LiteralPath (Join-Path $Work 'backend-direct.log') -Value $log -Encoding UTF8
  [void](Test-Check ($log -match 'embedded PostgreSQL 19') 'the backend log says the embedded PostgreSQL 19 started')
  [void](Test-Check ($log -match 'Successfully applied \d+ migrations') 'the backend log shows the Flyway migrations')
  if ($script:Failures -gt 0) { Show-Tail 'backend output' $log 40 }
}

function Test-AppRun([string]$InstallDir, [string]$Work) {
  $exe = Join-Path $InstallDir 'ShipCheck.exe'
  $backendDir = Join-Path $InstallDir 'resources\backend'
  $userData = Join-Path $Work 'app-userdata'
  New-Item -ItemType Directory -Path $userData -Force | Out-Null
  $logs = Join-Path $userData 'logs'
  # A fresh user-data folder, so the single-instance lock and the data folder are the script's own;
  # --disable-gpu because a CI runner has no GPU. --no-sandbox is NOT passed; whether Chromium's sandbox is active
  # is not checked by this script.
  $app = Start-Process -FilePath $exe -ArgumentList "--user-data-dir=`"$userData`" --disable-gpu" -PassThru
  $null = $app.Handle
  Write-Ok "ShipCheck.exe started (pid $($app.Id))"
  try {
    $started = Get-Date
    $ready = $false
    $failedLine = $null
    while (((Get-Date) - $started).TotalSeconds -lt $ReadyTimeoutSec) {
      $desktopLog = Get-FileText (Join-Path $logs 'desktop.log')
      if ($desktopLog -match ' supervisor status state=ready') { $ready = $true; break }
      $failedLine = ($desktopLog -split "\r?\n") | Where-Object { $_ -match ' supervisor status state=failed' } | Select-Object -First 1
      if ($failedLine) { break }
      if ($app.HasExited) { break }
      Start-Sleep -Milliseconds 500
    }
    if ($ready) {
      Write-Ok ("the shell reached ready after {0:N1} s" -f ((Get-Date) - $started).TotalSeconds)
    } elseif ($failedLine) {
      Write-Fail "the backend failed under the shell: $(Hide-Secret ([string]$failedLine))"
    } elseif ($app.HasExited) {
      Write-Fail "ShipCheck.exe exited with $($app.ExitCode) before ready"
    } else {
      Write-Fail "the shell was not ready after $ReadyTimeoutSec s"
    }

    if ($ready) {
      $java = @(Get-ProcessesUnder $backendDir @('java.exe'))
      [void](Test-Check ($java.Count -eq 1) "the app runs exactly one java.exe from resources\backend\jre (found $($java.Count))")
      $postgres = @(Get-ProcessesUnder $backendDir @('postgres.exe'))
      $normalized = (Join-Path $userData 'data\postgres\data').Replace('/', '\').ToLowerInvariant()
      $onData = @($postgres | Where-Object { ([string]$_.CommandLine).Replace('/', '\').ToLowerInvariant().Contains($normalized) })
      [void](Test-Check ($onData.Count -ge 1) 'the app runs postgres.exe on <userData>\data\postgres\data')
      Test-LoopbackOnly $backendDir 'app run'
      $backendLog = Get-FileText (Join-Path $logs 'backend.log')
      [void](Test-Check ($backendLog -match 'embedded PostgreSQL 19') 'backend.log says the embedded PostgreSQL 19 started')
      [void](Test-Check ($backendLog -match 'Successfully applied \d+ migrations') 'backend.log shows the Flyway migrations')
    }

    # Close the window the way a user does; the last window closed runs the stop ladder (docs/desktop.md 6.2).
    $app.Refresh()
    if (-not $app.HasExited) {
      $closed = $app.CloseMainWindow()
      if (-not $closed) {
        Write-Host 'note the app has no main window to close; asking the process to close with taskkill (no /F)'
        Invoke-Native "$env:SystemRoot\System32\taskkill.exe" @('/PID', [string]$app.Id)
      }
      $stopWatch = [System.Diagnostics.Stopwatch]::StartNew()
      if ($app.WaitForExit($AppStopTimeoutSec * 1000)) {
        [void](Test-Check ($app.ExitCode -eq 0) ("closing the window ended ShipCheck.exe with exit code {0} after {1:N1} s" -f $app.ExitCode, $stopWatch.Elapsed.TotalSeconds))
      } else {
        Write-Fail "ShipCheck.exe did not exit within $AppStopTimeoutSec s of closing its window"
      }
    }
  } finally {
    if (-not $app.HasExited) { Stop-ProcessTree $app.Id }
  }
  Start-Sleep -Seconds 1
  $left = @(Get-ProcessesUnder $InstallDir $null)
  [void](Test-Check ($left.Count -eq 0) "nothing of the install folder is left running after the app closed ($(Format-Processes $left))")
  if ($left.Count -gt 0) { Stop-ProcessesUnder $InstallDir }
  $desktopLog = Get-FileText (Join-Path $logs 'desktop.log')
  [void](Test-Check ($desktopLog -match 'shutting down reason=(quit|window-all-closed)') 'desktop.log shows the graceful shutdown')
  [void](Test-Check ($desktopLog -match 'the backend stopped by itself .*exitCode=0') 'desktop.log shows the backend stopping with its stop request, exit 0')
  if ($script:Failures -gt 0) { Show-Tail 'desktop.log' $desktopLog 30 }
}

function Uninstall-ShipCheck([string]$InstallDir, $ShortcutsBefore) {
  $uninstaller = @(Get-ChildItem -LiteralPath $InstallDir -Filter 'Uninstall*.exe' -File -ErrorAction SilentlyContinue | Select-Object -First 1)
  if (-not (Test-Check ($uninstaller.Count -eq 1) 'the installer left an uninstaller in the install folder')) { return }
  # _?= keeps the uninstaller from copying itself away, so that -Wait waits for the real work.
  $process = Start-Process -FilePath $uninstaller[0].FullName -ArgumentList "/S _?=$InstallDir" -Wait -PassThru
  [void](Test-Check ($process.ExitCode -eq 0) "the uninstaller exited 0 (exit code $($process.ExitCode))")
  # The uninstaller returns before the last files are released (antivirus, a process that just exited): wait up to
  # 30 s for the program and resources\backend to disappear before judging.
  $deadline = (Get-Date).AddSeconds(30)
  while ((Get-Date) -lt $deadline -and ((Test-Path -LiteralPath (Join-Path $InstallDir 'ShipCheck.exe')) -or (Test-Path -LiteralPath (Join-Path $InstallDir 'resources\backend')))) { Start-Sleep -Milliseconds 500 }
  [void](Test-Check (-not (Test-Path -LiteralPath (Join-Path $InstallDir 'ShipCheck.exe'))) 'ShipCheck.exe is gone after the uninstall')
  $remaining = @(Get-RelativeItems (Join-Path $InstallDir 'resources\backend'))
  [void](Test-Check (-not (Test-Path -LiteralPath (Join-Path $InstallDir 'resources\backend'))) "resources\backend is gone after the uninstall (waited up to 30 s; left: $(Format-Limited $remaining))")
  $leftInInstall = @(Get-RelativeItems $InstallDir | Where-Object { $_ -notlike 'Uninstall*' })
  Write-Host "note after the uninstall the install folder holds: $(if ($leftInInstall.Count -eq 0) { 'nothing but the uninstaller' } else { Format-Limited $leftInInstall })"
  $keys = @(Find-UninstallKeys '')
  [void](Test-Check ($keys.Count -eq 0) "no ShipCheck uninstall key is left in HKCU or HKLM after the uninstall ($(($keys | ForEach-Object { $_.Key }) -join '; '))")
  $newShortcuts = @(Find-Shortcuts | Where-Object { @($ShortcutsBefore) -notcontains $_ })
  [void](Test-Check ($newShortcuts.Count -eq 0) "no ShipCheck Start Menu or Desktop shortcut is left after the uninstall ($($newShortcuts -join '; '))")
  $left = @(Get-ProcessesUnder $InstallDir $null)
  [void](Test-Check ($left.Count -eq 0) "nothing of the install folder runs after the uninstall ($(Format-Processes $left))")
}

# ---- main --------------------------------------------------------------------------------------------------------

# The one folder this script may delete: shipcheck-smoke-<32 hex> that it created itself, directly under -WorkDir.
$WorkChildPattern = '^shipcheck-smoke-[0-9a-f]{32}$'

$exitCode = 0
$work = $null
try {
  $installerPath = Find-Installer
  $match = [regex]::Match([System.IO.Path]::GetFileName($installerPath), '^ShipCheck-(\d+\.\d+\.\d+\.\d+)-win-x64-setup\.exe$')
  if (-not $match.Success) { throw "the installer name $([System.IO.Path]::GetFileName($installerPath)) is not ShipCheck-<a.b.c.d>-win-x64-setup.exe" }
  $version = $match.Groups[1].Value
  Write-Host "smoke-windows: ShipCheck $version, installer $installerPath"

  # Nothing is created or installed before this: an existing ShipCheck is never replaced or removed.
  Assert-NoExistingShipCheck

  if ([string]::IsNullOrEmpty($WorkDir)) {
    $WorkDir = $env:RUNNER_TEMP
    if ([string]::IsNullOrEmpty($WorkDir)) { $WorkDir = [System.IO.Path]::GetTempPath() }
  }
  New-Item -ItemType Directory -Path $WorkDir -Force | Out-Null
  $parent = Get-LongPath (Resolve-Path -LiteralPath $WorkDir).Path
  # Always a fresh, unique child: the cleanup below removes this folder and never $WorkDir itself.
  $child = Join-Path $parent ('shipcheck-smoke-' + [guid]::NewGuid().ToString('N'))
  # Before the child is created and before the installer runs: a path too long for the uninstaller is exit 2.
  Assert-InstallPathFits (Join-Path $child 'install')
  New-Item -ItemType Directory -Path $child | Out-Null
  $work = Get-LongPath $child
  $script:InstallDir = Join-Path $work 'install'
  Write-Host "smoke-windows: work folder $work"

  $shortcutsBefore = @(Find-Shortcuts)
  if (-not (Install-ShipCheck $installerPath $script:InstallDir)) {
    throw 'the installer did not install ShipCheck.exe; nothing else can run'
  }
  Test-PerUser $script:InstallDir $work
  Test-Layout $script:InstallDir $version
  $itemsBefore = @(Get-RelativeItems $script:InstallDir)

  if (Test-Path -LiteralPath (Join-Path $script:InstallDir 'resources\backend\jre\bin\java.exe')) {
    try { Test-BackendRun $script:InstallDir $work } catch { Write-Fail "backend run: $($_.Exception.Message)" }
    Test-InstallUnchanged $script:InstallDir $itemsBefore 'the backend run'
  } else {
    Write-Fail 'backend run skipped: no java.exe'
  }

  if ($SkipApp) {
    Write-Host 'note ShipCheck.exe itself was not started (-SkipApp)'
  } else {
    try { Test-AppRun $script:InstallDir $work } catch { Write-Fail "app run: $($_.Exception.Message)" }
    Test-InstallUnchanged $script:InstallDir $itemsBefore 'the app run'
  }

  try { Uninstall-ShipCheck $script:InstallDir $shortcutsBefore } catch { Write-Fail "uninstall: $($_.Exception.Message)" }
} catch {
  Write-Fail $_.Exception.Message
  $exitCode = 2
} finally {
  # Cleanup never throws: the exit code below must always be reached.
  try {
    if ($script:InstallDir.Length -gt 0 -and (Test-Path -LiteralPath $script:InstallDir)) { Stop-ProcessesUnder $script:InstallDir }
  } catch { Write-Host "note cleanup could not stop the processes of the install folder: $($_.Exception.Message)" }
  try {
    if ($null -ne $work -and -not $KeepWorkDir) {
      Start-Sleep -Seconds 1
      if ((Split-Path -Leaf $work) -match $WorkChildPattern) {
        Remove-Item -LiteralPath $work -Recurse -Force -ErrorAction Stop
      } else {
        Write-Host "note cleanup refused to delete ${work}: it is not a shipcheck-smoke-<guid> folder"
      }
    }
  } catch { Write-Host "note cleanup could not remove the work folder: $($_.Exception.Message)" }
}

if ($script:Failures -gt 0) {
  Write-Host "FAIL smoke-windows: $($script:Failures) check(s) failed"
  if ($exitCode -eq 0) { $exitCode = 1 }
} else {
  Write-Host 'PASS smoke-windows'
}
exit $exitCode
