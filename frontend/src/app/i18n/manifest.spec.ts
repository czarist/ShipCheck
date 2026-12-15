import { describe, expect, it } from 'vitest';
import { ManifestError, parseManifest } from './manifest';

const entry = (tag: string, extra: object = {}) => ({
  tag,
  name: `name ${tag}`,
  dir: 'ltr',
  ...extra,
});

describe('parseManifest', () => {
  it('reads the shipped manifest shape', () => {
    const manifest = parseManifest({ version: 1, locales: [entry('en'), entry('pt-BR')] });
    expect(manifest).toEqual({
      version: 1,
      locales: [
        { tag: 'en', name: 'name en', dir: 'ltr' },
        { tag: 'pt-BR', name: 'name pt-BR', dir: 'ltr' },
      ],
    });
  });

  it('keeps rtl and turns any other direction into ltr', () => {
    const manifest = parseManifest({
      version: 1,
      locales: [entry('en'), entry('ar', { dir: 'rtl' }), entry('xx', { dir: 'sideways' })],
    });
    expect(manifest.locales.map((locale) => locale.dir)).toEqual(['ltr', 'rtl', 'ltr']);
  });

  it.each([
    [null, 'not an object'],
    ['text', 'not an object'],
    [{ version: 2, locales: [entry('en')] }, 'unsupported version 2'],
    [{ locales: [entry('en')] }, 'unsupported version undefined'],
    [{ version: 1 }, 'no locales'],
    [{ version: 1, locales: [] }, 'no locales'],
    [{ version: 1, locales: [{ name: 'English' }] }, 'an entry has no tag or name'],
    [{ version: 1, locales: [{ tag: 'en', name: '' }] }, 'an entry has no tag or name'],
    [{ version: 1, locales: [null] }, 'an entry has no tag or name'],
    [{ version: 1, locales: [entry('pt-BR'), entry('en')] }, '"en" must be the first entry'],
  ])('rejects %j', (json, detail) => {
    expect(() => parseManifest(json)).toThrow(ManifestError);
    expect(() => parseManifest(json)).toThrow(`Invalid locales/index.json: ${detail}`);
  });
});
