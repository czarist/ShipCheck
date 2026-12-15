import { createLogger, type LogLevel, type Logger } from '../../src/main/log/logger';

export interface MemoryLogger {
  logger: Logger;
  lines: string[];
  text(): string;
  has(part: string): boolean;
}

/**
 * The real logger (redaction included) writing to memory. With `ignoreSecrets` its `addSecret` does
 * nothing, so the redaction knows no token: whatever the code under test writes is what stays in the
 * lines. That is how a test proves the code never writes the token itself (CP13).
 */
export function memoryLogger(level: LogLevel = 'debug', options: { ignoreSecrets?: boolean } = {}): MemoryLogger {
  const lines: string[] = [];
  const real = createLogger({ sink: { append: (text) => lines.push(text) }, level });
  const logger: Logger = options.ignoreSecrets === true ? { ...real, addSecret: () => undefined } : real;
  return { logger, lines, text: () => lines.join(''), has: (part) => lines.join('').includes(part) };
}
