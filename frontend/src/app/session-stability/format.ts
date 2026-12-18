import { formatBytes } from '../shared/bytes.pipe';
import { numberFormat } from '../i18n/message';

/** Minutes with one decimal, from a time or length in milliseconds (docs/session-stability.md 5.2 gives milliseconds). */
export const minutesOf = (ms: number): number => Math.round(ms / 6000) / 10;

/** Seconds with one decimal, from milliseconds (a gap between two samples). */
export const secondsOf = (ms: number): number => Math.round(ms / 100) / 10;

/**
 * A level or a rate of a resource in the unit the document defines: `bytes` as "18 MB" (the same formatting as every
 * other size of the app), `count` as a plain number of units. Negative values (a recovered resource has a negative
 * rate) keep their sign.
 */
export function formatLevel(value: number, unit: string, tag: string): string {
  const sign = value < 0 ? '-' : '';
  const size = Math.abs(value);
  return sign + (unit === 'bytes' ? formatBytes(size, tag) : numberFormat(tag).format(size));
}
