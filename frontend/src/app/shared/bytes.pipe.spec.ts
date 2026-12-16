import { TestBed } from '@angular/core/testing';
import { describe, expect, it } from 'vitest';
import { startI18n } from '../../testing/harness';
import { I18nService } from '../i18n/i18n.service';
import { BytesPipe, formatBytes } from './bytes.pipe';

describe('formatBytes', () => {
  it.each([
    [0, 'en', '0 bytes'],
    [1, 'en', '1 byte'],
    [119, 'en', '119 bytes'],
    [1023, 'en', '1,023 bytes'],
    [1024, 'en', '1 kB'],
    [1536, 'en', '1.5 kB'],
    [5 * 1024 * 1024, 'en', '5 MB'],
    [21474836480, 'en', '20 GB'],
    [3 * 1024 ** 4, 'en', '3 TB'],
    [5000 * 1024 ** 4, 'en', '5,000 TB'],
  ])('%d bytes in %s is %s', (bytes, tag, text) => {
    expect(formatBytes(bytes, tag)).toBe(text);
  });

  it.each([
    [0, 'en', '0 bytes'],
    [1, 'en', '1 byte'],
    [119, 'en', '119 bytes'],
    [1023, 'en', '1,023 bytes'],
    [1024, 'en', '1 kB'],
    [0, 'pt-BR', '0 byte'],
    [1, 'pt-BR', '1 byte'],
    [119, 'pt-BR', '119 bytes'],
    [1023, 'pt-BR', '1.023 bytes'],
    [1024, 'pt-BR', '1 kB'],
  ])('regression: sizes below 1 KB read with a plural unit (%d, %s)', (bytes, tag, text) => {
    expect(formatBytes(bytes, tag)).toBe(text);
  });

  it('uses the separators of the language', () => {
    expect(formatBytes(1536, 'pt-BR')).toBe('1,5 kB');
  });
});

describe('BytesPipe', () => {
  it('formats with the active language and follows a language change', async () => {
    await startI18n();
    const pipe = TestBed.runInInjectionContext(() => new BytesPipe());
    expect(pipe.transform(1536)).toBe('1.5 kB');
    await TestBed.inject(I18nService).activate('pt-BR', false);
    expect(pipe.transform(1536)).toBe('1,5 kB');
  });
});
