import { Pipe, type PipeTransform, inject } from '@angular/core';
import { I18nService } from '../i18n/i18n.service';

const UNITS = ['byte', 'kilobyte', 'megabyte', 'gigabyte', 'terabyte'] as const;

/** A size in bytes as "18 MB" with the separators and unit names of `tag` (docs/i18n.md, "Formatting"). */
export function formatBytes(bytes: number, tag: string): string {
  let value = bytes;
  let unit = 0;
  while (value >= 1024 && unit < UNITS.length - 1) {
    value /= 1024;
    unit += 1;
  }
  return new Intl.NumberFormat(tag, {
    style: 'unit',
    unit: UNITS[unit],
    // CLDR short form of "byte" has no plural ("119 byte"); the long form does ("119 bytes").
    unitDisplay: unit === 0 ? 'long' : 'short',
    maximumFractionDigits: unit === 0 ? 0 : 1,
  }).format(value);
}

/**
 * `{{ file.sizeBytes | bytes }}`. Impure on purpose, like the `t` pipe: the result depends on the
 * active-language signal, which the template tracks when the pipe reads it.
 */
@Pipe({ name: 'bytes', pure: false })
export class BytesPipe implements PipeTransform {
  private readonly i18n = inject(I18nService);

  transform(bytes: number): string {
    return formatBytes(bytes, this.i18n.active());
  }
}
