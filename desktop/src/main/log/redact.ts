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

/** Redact first, then truncate, so a cut can never leave a fragment of a secret. */
export function sanitizeLine(
  line: string,
  secrets: readonly string[] = [],
  max: number = LOG_LINE_MAX,
): string {
  return truncateLine(redact(line, secrets), max);
}
