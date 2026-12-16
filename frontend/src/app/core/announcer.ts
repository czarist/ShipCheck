import { DestroyRef, Injectable, signal } from '@angular/core';

/** Text of the polite live region of the shell; assistive technology reads it when it changes. */
@Injectable({ providedIn: 'root' })
export class Announcer {
  private readonly text = signal('');
  readonly message = this.text.asReadonly();
  private current = 0;
  private release: (() => void) | null = null;

  /**
   * Sets the message. The region is cleared first so that the same text is announced again.
   * With an `owner` (the `DestroyRef` of the page or component the message is about), the message is cleared
   * when the owner is destroyed, unless a newer message replaced it: a text about something that is no longer
   * on screen ("Preview open") does not survive the navigation. Without an owner the message stays until the
   * next one (it may be about the page that comes next, like a project that was just created).
   */
  announce(message: string, owner?: DestroyRef): void {
    const next = this.current + 1;
    let release: (() => void) | null = null;
    if (owner) {
      try {
        release = owner.onDestroy(() => {
          if (this.release === release) this.release = null;
          if (next !== this.current) return;
          this.current += 1;
          this.text.set('');
        });
      } catch {
        // The owner is already destroyed (NG0911): its page is gone, so there is nothing to announce.
        return;
      }
    }
    this.release?.();
    this.release = release;
    this.current = next;
    this.text.set('');
    queueMicrotask(() => {
      if (next === this.current) this.text.set(message);
    });
  }
}
