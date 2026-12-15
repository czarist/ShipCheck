import { LOG_LINE_MAX } from '../constants';
import type { LogSink } from './rotating-file';
import { sanitizeLine } from './redact';

export type LogLevel = 'error' | 'warn' | 'info' | 'debug';
export type LogFields = Record<string, string | number | boolean | null | undefined>;

export interface Logger {
  error(component: string, message: string, fields?: LogFields): void;
  warn(component: string, message: string, fields?: LogFields): void;
  info(component: string, message: string, fields?: LogFields): void;
  debug(component: string, message: string, fields?: LogFields): void;
  /** Registers an exact secret (the session token) to be redacted from every later line. */
  addSecret(secret: string): void;
}

const RANK: Record<LogLevel, number> = { error: 0, warn: 1, info: 2, debug: 3 };

/** SHIPCHECK_DESKTOP_LOG_LEVEL: `error`, `warn`, `info` (default) or `debug`. */
export function parseLogLevel(value: string | undefined): LogLevel {
  return value === 'error' || value === 'warn' || value === 'info' || value === 'debug'
    ? value
    : 'info';
}

export interface LoggerOptions {
  sink: LogSink;
  level?: LogLevel;
  /** Unpackaged runs also print to the console; the packaged app writes files only. */
  mirror?: (line: string) => void;
  now?: () => Date;
  maxLineChars?: number;
}

function oneLine(text: string): string {
  return text.replace(/\r/g, '\\r').replace(/\n/g, '\\n');
}

function formatValue(value: string | number | boolean | null | undefined): string {
  const text = String(value);
  return /^[\w./:@+-]*$/.test(text) && text !== '' ? text : JSON.stringify(text);
}

/** `<ISO-8601 UTC> <LEVEL> <component> <message> key=value ...` (section 9). */
export function createLogger(options: LoggerOptions): Logger {
  const threshold = RANK[options.level ?? 'info'];
  const now = options.now ?? (() => new Date());
  const max = options.maxLineChars ?? LOG_LINE_MAX;
  const secrets: string[] = [];
  let failed = false;

  function write(level: LogLevel, component: string, message: string, fields?: LogFields): void {
    if (RANK[level] > threshold) return;
    let line = `${now().toISOString()} ${level.toUpperCase()} ${component} ${oneLine(message)}`;
    if (fields) {
      for (const [key, value] of Object.entries(fields)) {
        if (value !== undefined) line += ` ${key}=${formatValue(value)}`;
      }
    }
    line = sanitizeLine(line, secrets, max);
    try {
      options.sink.append(`${line}\n`);
    } catch (error) {
      // Logging must never take the app down; say so once.
      if (!failed) {
        failed = true;
        process.stderr.write(`log write failed: ${String(error)}\n`);
      }
    }
    options.mirror?.(line);
  }

  return {
    error: (component, message, fields) => write('error', component, message, fields),
    warn: (component, message, fields) => write('warn', component, message, fields),
    info: (component, message, fields) => write('info', component, message, fields),
    debug: (component, message, fields) => write('debug', component, message, fields),
    addSecret: (secret) => {
      if (secret !== '') secrets.push(secret);
    },
  };
}

/** A URL for the logs: no query string and no fragment (they can carry data). */
export function stripUrl(raw: string): string {
  const cut = raw.search(/[?#]/);
  return cut === -1 ? raw : raw.slice(0, cut);
}

export function describeError(error: unknown): string {
  if (error instanceof Error) return error.stack ?? `${error.name}: ${error.message}`;
  return String(error);
}
