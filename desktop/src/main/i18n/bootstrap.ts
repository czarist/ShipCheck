import * as fs from 'node:fs';
import * as path from 'node:path';
import { flatten } from './catalog';
import { FATAL_KEYS, FATAL_REASON_KEYS, type FatalReason } from './keys';

export interface FatalText {
  title: string;
  message: string;
  close: string;
}

const SAFE_TAG = /^[A-Za-z0-9-]+$/;

function read(appPath: string, tag: string): Map<string, string> | undefined {
  if (!SAFE_TAG.test(tag)) return undefined;
  try {
    return flatten(JSON.parse(fs.readFileSync(path.join(appPath, 'locales', `${tag}.json`), 'utf8')));
  } catch {
    return undefined;
  }
}

/**
 * Text of a fatal dialog from the desktop-owned bootstrap catalogue `<appPath>/locales/<tag>.json`
 * (section 8.1): the file of exactly that tag, else `en`, and no nearest-language search.
 * Returns undefined only if neither file is usable (a damaged package).
 */
export function loadFatalText(
  appPath: string,
  tag: string,
  reason: FatalReason,
): FatalText | undefined {
  const keys = [FATAL_KEYS.title, FATAL_REASON_KEYS[reason], FATAL_KEYS.close];
  for (const candidate of tag === 'en' ? ['en'] : [tag, 'en']) {
    const catalog = read(appPath, candidate);
    if (catalog && keys.every((key) => catalog.has(key))) {
      return {
        title: catalog.get(FATAL_KEYS.title) as string,
        message: catalog.get(FATAL_REASON_KEYS[reason]) as string,
        close: catalog.get(FATAL_KEYS.close) as string,
      };
    }
  }
  return undefined;
}
