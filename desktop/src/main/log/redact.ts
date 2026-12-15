import { LOG_LINE_MAX } from '../constants';

export const REDACTED = '[redacted]';
export const TRUNCATION_MARKER = '...[truncated]';

const TOKEN_ASSIGNMENT = /SHIPCHECK_SESSION_TOKEN=\S*/g;
const BEARER = /\bBearer\s+\S+/gi;

/**
 * Redaction of docs/desktop.md section 9, run on every line before it is written:
 * the exact session token, `Bearer <anything>` and `SHIPCHECK_SESSION_TOKEN=<anything>`.
 */
export function redact(line: string, secrets: readonly string[] = []): string {
  let out = line;
  for (const secret of secrets) {
    if (secret !== '') out = out.split(secret).join(REDACTED);
  }
  out = out.replace(TOKEN_ASSIGNMENT, `SHIPCHECK_SESSION_TOKEN=${REDACTED}`);
  return out.replace(BEARER, `Bearer ${REDACTED}`);
}

/** Cuts a line at `max` characters and appends a marker; never splits a surrogate pair. */
export function truncateLine(line: string, max: number = LOG_LINE_MAX): string {
  if (line.length <= max) return line;
  let end = max;
  const last = line.charCodeAt(end - 1);
  if (last >= 0xd800 && last <= 0xdbff) end -= 1;
  return line.slice(0, end) + TRUNCATION_MARKER;
}

/**
 * Moves a cut point left, out of the middle of anything `redact` would replace (an exact secret,
 * `Bearer ...`, `SHIPCHECK_SESSION_TOKEN=...`), so that cutting a text into two pieces cannot leave
 * a fragment of a secret on either side. Returns `cut` itself when it is already safe.
 */
export function safeCut(text: string, cut: number, secrets: readonly string[] = []): number {
  const ranges: Array<[number, number]> = [];
  for (const secret of secrets) {
    if (secret === '') continue;
    for (let at = text.indexOf(secret); at !== -1; at = text.indexOf(secret, at + 1)) {
      ranges.push([at, at + secret.length]);
    }
  }
  for (const pattern of [TOKEN_ASSIGNMENT, BEARER]) {
    for (const match of text.matchAll(pattern)) {
      ranges.push([match.index, match.index + match[0].length]);
    }
  }
  let result = cut;
  for (let changed = true; changed; ) {
    changed = false;
    for (const [start, end] of ranges) {
      if (start < result && result < end) {
        result = start;
        changed = true;
      }
    }
  }
  return result;
}

/** Redact first, then truncate, so a cut can never leave a fragment of a secret. */
export function sanitizeLine(
  line: string,
  secrets: readonly string[] = [],
  max: number = LOG_LINE_MAX,
): string {
  return truncateLine(redact(line, secrets), max);
}
