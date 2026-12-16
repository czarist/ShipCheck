// Prints the desktop lane's shipped dependency inventory on stdout and nothing else
// (infra/README.md, "Lane contract: licenses"; DECISIONS.md #24):
//
//   # shipcheck-inventory v1
//   <name><TAB><version><TAB><SPDX expression>[<TAB><https URL>]
//
// Scope: what ships. That is the Electron runtime (a devDependency by electron-builder
// convention, but the product contains it) and the runtime `dependencies` of the app with their
// transitive dependencies, read from package-lock.json. The app bundles its own code with
// esbuild, so build and test tools (vitest, playwright, typescript, esbuild, electron-builder) are out
// of scope. The components of the installers that are not npm packages (the Java runtime, the
// PostgreSQL programs and their libraries, Chromium) come from packaging/components.json (task D3).
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { pathToFileURL } from 'node:url';

export const HEADER = '# shipcheck-inventory v1';

/** The package a dependency name refers to, seen from the package at `fromPath` (Node resolution). */
function resolveDependency(packages, fromPath, name) {
  let base = fromPath;
  for (;;) {
    const candidate = `${base === '' ? '' : `${base}/`}node_modules/${name}`;
    if (packages[candidate]) return candidate;
    if (base === '') return undefined;
    const cut = base.lastIndexOf('/node_modules/');
    base = cut === -1 ? '' : base.slice(0, cut);
  }
}

function licenseOf(entry) {
  if (typeof entry.license === 'string' && entry.license.trim() !== '') return entry.license.trim();
  return 'UNKNOWN';
}

export function buildInventory(packageJson, lock, components = []) {
  const packages = lock.packages ?? {};
  const rows = new Map();
  const add = (path) => {
    const entry = packages[path];
    const name = path.slice(path.lastIndexOf('node_modules/') + 'node_modules/'.length);
    rows.set(`${name}@${entry.version}`, {
      name,
      version: entry.version,
      license: licenseOf(entry),
      url: `https://www.npmjs.com/package/${name}`,
    });
  };

  const electron = packages['node_modules/electron'];
  if (!electron) throw new Error('package-lock.json has no electron entry');
  add('node_modules/electron');

  const seen = new Set();
  const queue = Object.keys(packageJson.dependencies ?? {}).map((name) =>
    resolveDependency(packages, '', name),
  );
  while (queue.length > 0) {
    const path = queue.pop();
    if (path === undefined || seen.has(path)) continue;
    seen.add(path);
    add(path);
    const entry = packages[path];
    for (const name of Object.keys({ ...entry.dependencies, ...entry.optionalDependencies })) {
      queue.push(resolveDependency(packages, path, name));
    }
  }

  const lines = [
    HEADER,
    '# Electron bundles Chromium and Node.js; their third-party notices (LICENSES.chromium.html) ship with the app (D3).',
    '# The rows after the npm packages are the components of the installers that are not npm packages (packaging/components.json).',
  ];
  for (const row of [...rows.values()].sort((a, b) => a.name.localeCompare(b.name) || a.version.localeCompare(b.version))) {
    lines.push([row.name, row.version, row.license, row.url].join('\t'));
  }
  for (const component of components) {
    for (const field of ['name', 'version', 'license', 'url']) {
      if (typeof component[field] !== 'string' || component[field].trim() === '' || /[\t\r\n]/.test(component[field])) {
        throw new Error(`packaging/components.json: ${JSON.stringify(component.name)} has no usable ${field}`);
      }
    }
    lines.push([component.name, component.version, component.license, component.url].join('\t'));
  }
  return `${lines.join('\n')}\n`;
}

function main(argv) {
  const root = argv[2] ?? '.';
  const packageJson = JSON.parse(readFileSync(join(root, 'package.json'), 'utf8'));
  const lock = JSON.parse(readFileSync(join(root, 'package-lock.json'), 'utf8'));
  const components = JSON.parse(readFileSync(join(root, 'packaging', 'components.json'), 'utf8')).components;
  process.stdout.write(buildInventory(packageJson, lock, components));
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  try {
    main(process.argv);
  } catch (error) {
    console.error(String(error instanceof Error ? error.message : error));
    process.exit(1);
  }
}
