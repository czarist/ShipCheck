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
});
