// The dependency inventory of infra/README.md ("Lane contract: licenses"): what ships in the app, from
// package-lock.json. Runtime dependencies with their transitive dependencies, plus the build tool whose output is
// copied into the bundle (Tailwind CSS: its base layer ends up in styles.css). Dev-only tools are out of scope.

/** Dev dependencies whose code or CSS is copied into the shipped bundle. */
const BUNDLED_DEV_PACKAGES: readonly string[] = ['tailwindcss'];

interface LockPackage {
  readonly version?: string;
  readonly license?: unknown;
  readonly dev?: boolean;
  readonly link?: boolean;
}

export interface Lock {
  readonly packages?: Readonly<Record<string, LockPackage>>;
}

export interface Inventory {
  readonly lines: string[];
  readonly errors: string[];
}

const ID = /^[A-Za-z0-9][A-Za-z0-9.-]*\+?$/;

/** A small SPDX expression check: ids, `WITH` exceptions, `AND`/`OR`, parentheses. */
export function isSpdx(expression: string): boolean {
  if (expression.length === 0 || expression.length > 512) return false;
  const tokens = expression.match(/\(|\)|[^\s()]+/g) ?? [];
  let index = 0;
  let depth = 0;
  const term = (): boolean => {
    const token = tokens[index];
    if (token === '(') {
      index++;
      if (++depth > 16 || !expr() || tokens[index] !== ')') return false;
      index++;
      depth--;
      return true;
    }
    if (token === undefined || !ID.test(token) || ['AND', 'OR', 'WITH'].includes(token))
      return false;
    index++;
    if (tokens[index] === 'WITH') {
      index++;
      const exception = tokens[index];
      if (exception === undefined || !ID.test(exception)) return false;
      index++;
    }
    return true;
  };
  const expr = (): boolean => {
    if (!term()) return false;
    while (tokens[index] === 'AND' || tokens[index] === 'OR') {
      index++;
      if (!term()) return false;
    }
    return true;
  };
  return expr() && index === tokens.length;
}

/** The SPDX expression of an npm `license` value, or `undefined` when it is not one. */
export function toSpdx(value: unknown): string | undefined {
  const text = typeof value === 'string' ? value.trim() : '';
  return isSpdx(text) ? text : undefined;
}

const FORBIDDEN_IN_CELL = /[\p{Cc}\p{Cf}\p{Zl}\p{Zp}`|<>[\]~]/u;

function nameOf(path: string): string {
  return path.slice(path.lastIndexOf('node_modules/') + 'node_modules/'.length);
}

/** Inventory lines (without the header) and the packages that could not be listed. */
export function buildInventory(
  lock: Lock,
  bundledDev: readonly string[] = BUNDLED_DEV_PACKAGES,
): Inventory {
  const rows = new Map<string, string>();
  const errors: string[] = [];
  for (const [path, entry] of Object.entries(lock.packages ?? {})) {
    if (path === '' || !path.includes('node_modules/') || entry.link === true) continue;
    const name = nameOf(path);
    if (entry.dev === true && !bundledDev.includes(name)) continue;
    const version = entry.version ?? '';
    const license = toSpdx(entry.license);
    if (version === '' || license === undefined) {
      errors.push(
        `${name}@${version || '?'}: license ${JSON.stringify(entry.license)} is not an SPDX expression; map it in tools/licenses/inventory.ts`,
      );
      continue;
    }
    const url = `https://www.npmjs.com/package/${name}/v/${version}`;
    const cells = [name, version, license, url];
    if (cells.some((cell) => FORBIDDEN_IN_CELL.test(cell))) {
      errors.push(`${name}@${version}: a cell has a character that infra/README.md does not allow`);
      continue;
    }
    rows.set(`${name}\u0000${version}`, cells.join('\t'));
  }
  return { lines: [...rows.keys()].sort().map((key) => rows.get(key) as string), errors };
}

export const INVENTORY_HEADER = '# shipcheck-inventory v1';

/** The text printed on stdout: the header and one line per component. */
export function renderInventory(inventory: Inventory): string {
  return `${[INVENTORY_HEADER, ...inventory.lines].join('\n')}\n`;
}
