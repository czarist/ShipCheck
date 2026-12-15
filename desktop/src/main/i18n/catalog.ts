// Locale file catalogs: flat lookup of nested JSON and simple `{name}` messages.
// `menu` and `dialog` values are simple messages (no plural, no select), so no ICU library is needed.

export type Catalog = ReadonlyMap<string, string>;
export type MessageArgs = Record<string, string | number>;

/** Flattens the nested JSON of a locale file to `a.b.c` keys; only string leaves are kept. */
export function flatten(json: unknown, prefix = '', into = new Map<string, string>()): Map<string, string> {
  if (typeof json !== 'object' || json === null) return into;
  for (const [key, value] of Object.entries(json)) {
    const path = prefix === '' ? key : `${prefix}.${key}`;
    if (typeof value === 'string') into.set(path, value);
    else flatten(value, path, into);
  }
  return into;
}

/** Fills `{name}` arguments; a missing argument is an error (tests and development throw). */
export function format(message: string, args: MessageArgs = {}, key = ''): string {
  return message.replace(/\{([a-z][A-Za-z0-9]*)\}/g, (_match, name: string) => {
    const value = args[name];
    if (value === undefined) throw new Error(`missing argument "${name}" for key ${key}`);
    return String(value);
  });
}

/** The keys of `keys` that `catalog` does not contain. */
export function missingKeys(catalog: Catalog, keys: readonly string[]): string[] {
  return keys.filter((key) => !catalog.has(key));
}

/** Lookup order of docs/i18n.md: the active catalog, then `en`; a missing key throws. */
export function translate(
  active: Catalog,
  fallback: Catalog,
  key: string,
  args?: MessageArgs,
): string {
  const message = active.get(key) ?? fallback.get(key);
  if (message === undefined) throw new Error(`missing locale key: ${key}`);
  return format(message, args, key);
}
