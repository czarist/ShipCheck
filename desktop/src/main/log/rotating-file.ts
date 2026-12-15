import * as fs from 'node:fs';
import * as path from 'node:path';
import { LOG_FILES, LOG_MAX_BYTES } from '../constants';

export interface LogSink {
  append(text: string): void;
}

/**
 * An append-only log file that rotates by size (docs/desktop.md section 9): at `maxBytes` the
 * file becomes `<name>.1`, the old `.1` becomes `.2`, and so on; `files` files are kept.
 * Writes are synchronous, so a crash loses nothing that was logged and there is nothing to flush.
 */
export class RotatingLogFile implements LogSink {
  private size = 0;

  constructor(
    private readonly file: string,
    private readonly maxBytes: number = LOG_MAX_BYTES,
    private readonly files: number = LOG_FILES,
  ) {
    fs.mkdirSync(path.dirname(file), { recursive: true });
    this.size = this.currentSize();
    // Also rotate at application start if the file is already over the limit.
    if (this.size > this.maxBytes) this.rotate();
  }

  append(text: string): void {
    const bytes = Buffer.byteLength(text);
    if (this.size > 0 && this.size + bytes > this.maxBytes) this.rotate();
    fs.appendFileSync(this.file, text);
    this.size += bytes;
  }

  /** The names of the files kept, newest first: `<file>`, `<file>.1`, ... */
  names(): string[] {
    return Array.from({ length: this.files }, (_, i) => (i === 0 ? this.file : `${this.file}.${i}`));
  }

  private currentSize(): number {
    try {
      return fs.statSync(this.file).size;
    } catch {
      return 0;
    }
  }

  private rotate(): void {
    const names = this.names();
    fs.rmSync(names[names.length - 1] as string, { force: true });
    for (let i = names.length - 2; i >= 0; i -= 1) {
      const from = names[i] as string;
      if (fs.existsSync(from)) fs.renameSync(from, names[i + 1] as string);
    }
    this.size = 0;
  }
}
