// A strict JSON reader that also reports duplicate keys (JSON.parse silently keeps the last one), and the
// canonical writer of docs/i18n.md "File format": two-space indent, keys sorted in code unit order,
// one final newline.

export interface ParsedJson {
  readonly value: unknown;
  /** Dotted paths of keys that appear twice in the same object. */
  readonly duplicates: readonly string[];
}

class Reader {
  private index = 0;
  readonly duplicates: string[] = [];

  private readonly text: string;

  constructor(text: string) {
    this.text = text;
  }

  parseDocument(): unknown {
    const value = this.parseValue('');
    this.skipSpace();
    if (this.index < this.text.length) this.fail('unexpected content after the value');
    return value;
  }

  private fail(message: string): never {
    throw new SyntaxError(`${message} at offset ${this.index}`);
  }

  private skipSpace(): void {
    while (/[\t\n\r ]/.test(this.text[this.index] ?? '')) this.index++;
  }

  private parseValue(path: string): unknown {
    this.skipSpace();
    const char = this.text[this.index];
    if (char === '{') return this.parseObject(path);
    if (char === '[') return this.parseArray(path);
    if (char === '"') return this.parseString();
    const literal = /^(?:true|false|null|-?(?:0|[1-9]\d*)(?:\.\d+)?(?:[eE][+-]?\d+)?)/.exec(
      this.text.slice(this.index),
    );
    if (!literal) return this.fail('unexpected character');
    this.index += literal[0].length;
    return JSON.parse(literal[0]) as unknown;
  }

  private parseString(): string {
    const start = this.index;
    this.index++; // opening quote
    while (this.index < this.text.length && this.text[this.index] !== '"') {
      this.index += this.text[this.index] === '\\' ? 2 : 1;
    }
    if (this.text[this.index] !== '"') this.fail('unterminated string');
    this.index++;
    return JSON.parse(this.text.slice(start, this.index)) as string; // validates escapes and control characters
  }

  private parseArray(path: string): unknown[] {
    const items: unknown[] = [];
    this.index++;
    this.skipSpace();
    if (this.text[this.index] === ']') {
      this.index++;
      return items;
    }
    for (;;) {
      items.push(this.parseValue(`${path}[${items.length}]`));
      this.skipSpace();
      const char = this.text[this.index++];
      if (char === ']') return items;
      if (char !== ',') this.fail('expected "," or "]"');
    }
  }

  private parseObject(path: string): Record<string, unknown> {
    const result: Record<string, unknown> = {};
    this.index++;
    this.skipSpace();
    if (this.text[this.index] === '}') {
      this.index++;
      return result;
    }
    for (;;) {
      this.skipSpace();
      if (this.text[this.index] !== '"') this.fail('expected a string key');
      const key = this.parseString();
      const here = path === '' ? key : `${path}.${key}`;
      if (Object.hasOwn(result, key)) this.duplicates.push(here);
      this.skipSpace();
      if (this.text[this.index++] !== ':') this.fail('expected ":"');
      result[key] = this.parseValue(here);
      this.skipSpace();
      const char = this.text[this.index++];
      if (char === '}') return result;
      if (char !== ',') this.fail('expected "," or "}"');
    }
  }
}

/** Parses JSON text; throws `SyntaxError` when it is not valid JSON. */
export function parseJson(text: string): ParsedJson {
  const reader = new Reader(text);
  const value = reader.parseDocument();
  return { value, duplicates: reader.duplicates };
}

/** Returns a copy with the keys of every object sorted in code unit order. */
export function sortKeys(value: unknown): unknown {
  if (Array.isArray(value)) return value.map(sortKeys);
  if (typeof value !== 'object' || value === null) return value;
  const sorted: Record<string, unknown> = {};
  for (const key of Object.keys(value).sort())
    sorted[key] = sortKeys((value as Record<string, unknown>)[key]);
  return sorted;
}

/** The canonical text of a locale file. */
export function canonicalJson(value: unknown): string {
  return `${JSON.stringify(sortKeys(value), null, 2)}\n`;
}

/** Flattens nested objects into `a.b.c` -> leaf (any type), in document order. */
export function flatten(
  value: unknown,
  prefix = '',
  out = new Map<string, unknown>(),
): Map<string, unknown> {
  const entries =
    typeof value === 'object' && value !== null && !Array.isArray(value)
      ? Object.entries(value)
      : undefined;
  if (entries !== undefined && (entries.length > 0 || prefix === '')) {
    for (const [key, child] of entries)
      flatten(child, prefix === '' ? key : `${prefix}.${key}`, out);
  } else {
    out.set(prefix, value);
  }
  return out;
}
