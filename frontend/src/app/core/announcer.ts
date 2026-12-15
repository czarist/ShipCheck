import { Injectable, signal } from '@angular/core';

/** Text of the polite live region of the shell; assistive technology reads it when it changes. */
@Injectable({ providedIn: 'root' })
export class Announcer {
  private readonly text = signal('');
  readonly message = this.text.asReadonly();

  /** Sets the message. The region is cleared first so that the same text is announced again. */
  announce(message: string): void {
    this.text.set('');
    queueMicrotask(() => this.text.set(message));
  }
}
