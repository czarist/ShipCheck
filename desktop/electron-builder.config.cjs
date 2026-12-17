// electron-builder configuration (task D3; docs/desktop.md section 14). Read by
// packaging/build.mjs inside the packaging image (Dockerfile.package); nothing here runs on the host.
//
//   SHIPCHECK_PKG_PLATFORM   linux | windows: which extraResources and fuses apply (set by build.mjs)
//   SHIPCHECK_PKG_OUT        the output folder (default release/)
//
// Unsigned and without auto-update by decision (DECISIONS.md #16 and the D3 row of AGENTS.md): no
// `publish`, no electron-updater, no code signing identity. The npm version is the first three parts
// of VERSION (package.json); the Windows file version and every file name take the full four parts
// (build-info.json), both written by `make version`.
const { readFileSync } = require('node:fs');
const { join } = require('node:path');

const info = JSON.parse(readFileSync(join(__dirname, 'build-info.json'), 'utf8'));
const version = info.version;
if (!/^\d+\.\d+\.\d+\.\d+$/.test(version)) throw new Error(`build-info.json: not a four-part version: ${version}`);

const platform = process.env.SHIPCHECK_PKG_PLATFORM ?? 'linux';
if (platform !== 'linux' && platform !== 'windows') throw new Error(`SHIPCHECK_PKG_PLATFORM: ${platform}`);

const stage = 'build/stage';
// What the backend needs next to the application (docs/desktop.md 2.6): the layout under
// <resources>/backend is the contract with B12.
const backend = (os) => [
  { from: `${stage}/backend-app`, to: 'backend/quarkus-app' },
  { from: `${stage}/jre-${os}`, to: 'backend/jre' },
  { from: `${stage}/postgres-${os}`, to: 'backend/postgres' },
  { from: `${stage}/legal`, to: 'legal' },
];

module.exports = {
  appId: 'io.shipcheck.desktop',
  productName: 'ShipCheck',
  copyright: 'Copyright (c) ShipCheck contributors. MIT license.',
  buildVersion: version,
  // The same four-part name for every installer; \${arch} would give x86_64 for the AppImage and amd64 for
  // the deb, so the architecture is written out (only x64 is built).
  artifactName: `ShipCheck-${version}-\${os}-x64.\${ext}`,
  // The deb control file needs a homepage; electron-builder reads it from the package metadata.
  extraMetadata: { homepage: 'https://github.com/czarist/ShipCheck' },
  directories: {
    output: process.env.SHIPCHECK_PKG_OUT ?? 'release',
    buildResources: 'packaging/resources',
  },

  // Only what the app needs: the two bundles, the bootstrap catalogue, the version and the frontend
  // build, which sits at the root of renderer/ as docs/desktop.md 2.6 says.
  asar: true,
  files: [
    'dist/main.js',
    'dist/preload.js',
    'locales/*.json',
    'build-info.json',
    'package.json',
    { from: `${stage}/renderer`, to: 'renderer' },
  ],
  npmRebuild: false,
  nodeGypRebuild: false,
  buildDependenciesFromSource: false,
  compression: 'normal',

  // No update channel, no update feed: the product never reaches out to look for a new version.
  publish: null,

  // The Linux packages are made from the Electron of node_modules (already verified by its SHA-256
  // sums); the Windows one is downloaded by electron-builder (@electron/get verifies it).
  electronVersion: require('electron/package.json').version,
  ...(platform === 'linux' ? { electronDist: 'node_modules/electron/dist' } : {}),

  // Fuses (docs/desktop.md 14.7): the packaged binary cannot be turned into a Node interpreter or be
  // pointed at another app by an environment variable or a command line option, and loads its code
  // from the asar only.
  electronFuses: {
    runAsNode: false,
    enableNodeOptionsEnvironmentVariable: false,
    enableNodeCliInspectArguments: false,
    // Windows only: electron-builder writes the asar header hash into ShipCheck.exe (resource
    // INTEGRITY/ELECTRONASAR) and Electron compares it at start. Electron has no such support on Linux,
    // where the fuse stays off (docs/desktop.md 14.7).
    enableEmbeddedAsarIntegrityValidation: platform === 'windows',
    onlyLoadAppFromAsar: true,
    grantFileProtocolExtraPrivileges: false,
  },

  linux: {
    target: [
      { target: 'AppImage', arch: ['x64'] },
      { target: 'deb', arch: ['x64'] },
    ],
    icon: `${stage}/icons/icon.png`,
    category: 'Development',
    executableName: 'shipcheck',
    synopsis: 'Build QA for indie games',
    description: 'ShipCheck checks a game build before it ships: missing assets, broken references and input sequences.',
    maintainer: 'ShipCheck contributors <noreply@shipcheck.invalid>',
    extraResources: backend('linux'),
  },
  deb: {
    packageName: 'shipcheck',
    // Chromium needs the same libraries as in any Electron app: the defaults of electron-builder plus
    // ALSA, which the defaults omit (bug: deb declares the ALSA library). Ubuntu 24.04 renamed
    // libasound2 to libasound2t64; Debian 12 still has libasound2. The backend needs none: it brings
    // its own Java runtime and PostgreSQL.
    depends: [
      'libgtk-3-0', 'libnotify4', 'libnss3', 'libxss1', 'libxtst6', 'xdg-utils', 'libatspi2.0-0',
      'libuuid1', 'libsecret-1-0', 'libasound2t64 | libasound2',
    ],
    recommends: ['libappindicator3-1'],
    priority: 'optional',
  },

  win: {
    target: [{ target: 'nsis', arch: ['x64'] }],
    icon: `${stage}/icons/icon.png`,
    // Wine runs rcedit, which writes the icon and the version resource (FileVersion = buildVersion).
    signAndEditExecutable: true,
    requestedExecutionLevel: 'asInvoker',
    extraResources: backend('windows'),
  },
  nsis: {
    artifactName: `ShipCheck-${version}-win-x64-setup.\${ext}`,
    oneClick: false,
    perMachine: false,
    allowToChangeInstallationDirectory: true,
    allowElevation: true,
    createDesktopShortcut: true,
    createStartMenuShortcut: true,
    shortcutName: 'ShipCheck',
    // The data folder and the logs stay on uninstall (docs/desktop.md 9): they hold the user's projects.
    deleteAppDataOnUninstall: false,
    differentialPackage: false,
    license: `${stage}/legal/LICENSE.txt`,
  },
};
