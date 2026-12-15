import { StringDecoder } from 'node:string_decoder';
import { LOG_LINE_MAX } from '../constants';
import type { LogSink } from '../log/rotating-file';
import { safeCut, sanitizeLine } from '../log/redact';

// `backend.log` (section 9 of docs/desktop.md): the child's stdout and stderr, interleaved by
// arrival, one line each, prefixed with the arrival timestamp and the stream. Every line is
// redacted in full first and cut at LOG_LINE_MAX afterwards, so a cut can never leave a fragment
// of the token.

export type OutputStream = 'stdout' | 'stderr';

/** What the supervisor feeds with the child's output. */
export interface BackendOutput {
  write(stream: OutputStream, chunk: Buffer | string): void;
  /** Emits the unfinished line of each stream. */
  flush(): void;
  addSecret(secret: string): void;
}

/** A line with no newline is cut loose at this size; the tail stays so a secret is never split. */
export const PENDING_LIMIT = 1_048_576;
export const PENDING_TAIL = 1024;

export interface BackendLogOptions {
  now?: () => Date;
  maxLineChars?: number;
  pendingLimit?: number;
}

interface Pending {
  decoder: StringDecoder;
  text: string;
}

export class BackendLog implements BackendOutput {
  private readonly pending: Record<OutputStream, Pending> = {
    stdout: { decoder: new StringDecoder('utf8'), text: '' },
    stderr: { decoder: new StringDecoder('utf8'), text: '' },
  };
  private readonly secrets: string[] = [];
  private failed = false;

  constructor(
    private readonly sink: LogSink,
    private readonly options: BackendLogOptions = {},
  ) {}

  addSecret(secret: string): void {
    if (secret !== '') this.secrets.push(secret);
  }

  write(stream: OutputStream, chunk: Buffer | string): void {
    const state = this.pending[stream];
    state.text += typeof chunk === 'string' ? chunk : state.decoder.write(chunk);
    let newline = state.text.indexOf('\n');
    while (newline !== -1) {
      this.emit(stream, state.text.slice(0, newline));
      state.text = state.text.slice(newline + 1);
      newline = state.text.indexOf('\n');
    }
    const limit = this.options.pendingLimit ?? PENDING_LIMIT;
    if (state.text.length > limit) {
      // A line that never ends is cut loose, but never in the middle of something to redact.
      const wanted = state.text.length - PENDING_TAIL;
      const cut = safeCut(state.text, wanted, this.secrets);
      const at = cut === 0 ? state.text.length : cut;
      this.emit(stream, state.text.slice(0, at));
      state.text = state.text.slice(at);
    }
  }

  flush(): void {
    for (const stream of ['stdout', 'stderr'] as const) {
      const state = this.pending[stream];
      state.text += state.decoder.end();
      if (state.text !== '') this.emit(stream, state.text);
      state.text = '';
    }
  }

  private emit(stream: OutputStream, raw: string): void {
    const line = raw.endsWith('\r') ? raw.slice(0, -1) : raw;
    if (line === '') return;
    const clean = sanitizeLine(line, this.secrets, this.options.maxLineChars ?? LOG_LINE_MAX);
    const stamp = (this.options.now ?? (() => new Date()))().toISOString();
    try {
      this.sink.append(`${stamp} ${stream} ${clean}\n`);
    } catch (error) {
      // A full disk must not take the app down; say so once.
      if (!this.failed) {
        this.failed = true;
        process.stderr.write(`backend log write failed: ${String(error)}\n`);
      }
    }
  }
}
