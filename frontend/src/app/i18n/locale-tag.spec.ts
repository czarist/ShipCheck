import { describe, expect, it } from 'vitest';
import { DEFAULT_TAG, resolveTag } from './locale-tag';

describe('resolveTag (docs/i18n.md, "Resolving a tag")', () => {
  const shipped = ['en', 'pt-BR'];

  it('matches case-insensitively and returns the manifest spelling', () => {
    expect(resolveTag('pt-br', shipped)).toBe('pt-BR');
    expect(resolveTag('PT-BR', shipped)).toBe('pt-BR');
    expect(resolveTag('EN', shipped)).toBe('en');
  });

  it('drops subtags from the right until a shipped tag matches', () => {
    expect(resolveTag('en-GB', shipped)).toBe('en');
    expect(resolveTag('en-Latn-US', shipped)).toBe('en');
    expect(resolveTag('pt-BR-x-private', shipped)).toBe('pt-BR');
  });

  it('falls back to the first shipped tag with the same primary language, in manifest order', () => {
    expect(resolveTag('pt', shipped)).toBe('pt-BR');
    expect(resolveTag('pt-PT', shipped)).toBe('pt-BR');
    expect(resolveTag('pt-PT', ['en', 'pt-PT-x', 'pt-BR'])).toBe('pt-PT-x');
  });

  it('falls back to en when nothing matches', () => {
    expect(resolveTag('fr', shipped)).toBe(DEFAULT_TAG);
    expect(resolveTag('', shipped)).toBe(DEFAULT_TAG);
    expect(resolveTag('zh-Hant', ['pt-BR'])).toBe(DEFAULT_TAG);
  });

  describe('script-aware step for Chinese (F9)', () => {
    const manifest = ['en', 'es', 'ja', 'ko', 'pt-BR', 'zh-CN', 'zh-TW'];

    it.each([
      ['zh-Hant', 'zh-TW'],
      ['zh-HK', 'zh-TW'],
      ['zh-MO', 'zh-TW'],
      ['zh-Hant-TW', 'zh-TW'],
      ['zh-Hant-HK', 'zh-TW'],
      ['zh-Hans', 'zh-CN'],
      ['zh-SG', 'zh-CN'],
      ['zh-MY', 'zh-CN'],
      ['zh-Hans-CN', 'zh-CN'],
      ['zh', 'zh-CN'],
      ['ZH-hant', 'zh-TW'],
      ['zh-cn', 'zh-CN'],
      ['zh-tw', 'zh-TW'],
    ])('%s gives %s', (tag, expected) => {
      expect(resolveTag(tag, manifest)).toBe(expected);
    });

    it('falls through to truncation when no entry has the script', () => {
      expect(resolveTag('zh-Hant', ['en', 'zh-CN'])).toBe('zh-CN');
      expect(resolveTag('zh-Hans', ['en', 'zh-TW'])).toBe('zh-TW');
    });

    it('takes the first entry with the script, in manifest order', () => {
      expect(resolveTag('zh-HK', ['en', 'zh-Hant', 'zh-TW'])).toBe('zh-Hant');
    });

    it('leaves other languages unchanged', () => {
      expect(resolveTag('pt-PT', manifest)).toBe('pt-BR');
      expect(resolveTag('ja-JP', manifest)).toBe('ja');
      expect(resolveTag('fr', manifest)).toBe('en');
    });
  });
});
