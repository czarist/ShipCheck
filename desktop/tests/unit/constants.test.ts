import { describe, expect, it } from 'vitest';
import * as constants from '../../src/main/constants';
import { plain, readDoc, section, tableRows } from '../support/docs';

// Constants that belong to the code but are not rows of the contract's table.
const NOT_IN_TABLE = new Set([
  'APP_NAME',
  'APP_SCHEME',
  'APP_HOST',
  'APP_ENTRY_URL',
  'BRAND_BACKGROUND',
  'SCHEME_PRIVILEGES',
]);

function parseValue(cell: string): unknown {
  const text = plain(cell);
  const size = /^(\d+) x (\d+)$/.exec(text);
  if (size) return { width: Number(size[1]), height: Number(size[2]) };
  if (/^\d+(, \d+)+$/.test(text)) return text.split(', ').map(Number);
  if (/^\d+$/.test(text)) return Number(text);
  return text;
}

describe('constants match the table of docs/desktop.md', () => {
  const rows = tableRows(section(readDoc('desktop.md'), '## Constants'));
  const documented = new Map<string, unknown>();
  for (const [nameCell, valueCell] of rows) {
    const names = [...(nameCell ?? '').matchAll(/`([A-Z_]+)`/g)].map((match) => match[1] as string);
    const value = parseValue(valueCell ?? '');
    if (names.length === 1) documented.set(names[0] as string, value);
    else names.forEach((name, index) => documented.set(name, (value as number[])[index]));
  }
  const exported = constants as unknown as Record<string, unknown>;

  it('reads the whole table', () => {
    expect(documented.size).toBeGreaterThanOrEqual(28);
  });

  it.each([...documented.entries()])('%s has the documented value', (name, value) => {
    expect(name in exported, `${name} is missing in constants.ts`).toBe(true);
    expect(exported[name]).toEqual(value);
  });

  it('exports no constant that the table does not list', () => {
    const extra = Object.keys(exported).filter((name) => !documented.has(name) && !NOT_IN_TABLE.has(name));
    expect(extra).toEqual([]);
  });

  it('keeps ORIGIN, the entry URL and the scheme in step', () => {
    expect(constants.ORIGIN).toBe(`${constants.APP_SCHEME}://${constants.APP_HOST}`);
    expect(constants.APP_ENTRY_URL).toBe(`${constants.ORIGIN}/index.html`);
  });

  it('registers exactly the privileges of section 5.1', () => {
    expect(constants.SCHEME_PRIVILEGES).toEqual({
      standard: true,
      secure: true,
      supportFetchAPI: true,
      corsEnabled: true,
    });
  });
});
