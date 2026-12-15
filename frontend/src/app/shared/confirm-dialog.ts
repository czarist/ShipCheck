import { DOCUMENT } from '@angular/common';
import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  ElementRef,
  afterNextRender,
  inject,
  input,
  output,
  viewChild,
} from '@angular/core';

let counter = 0;

/**
 * A modal confirmation on the native `<dialog>` element: the browser traps the focus, makes the page behind
 * inert and closes on Escape. Created when the user asks for the action (`@if`), it opens itself, takes the
 * focus on its first button (Cancel, the safe answer) and gives the focus back to the control that opened
 * it when it goes away. The texts come from the caller, already translated.
 */
@Component({
  selector: 'app-confirm-dialog',
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './confirm-dialog.html',
})
export class ConfirmDialog {
  readonly title = input.required<string>();
  readonly message = input.required<string>();
  readonly confirmLabel = input.required<string>();
  readonly cancelLabel = input.required<string>();
  /** The action is running: both buttons are off and Escape is ignored. */
  readonly busy = input(false);
  readonly confirmed = output<void>();
  readonly cancelled = output<void>();

  protected readonly titleId = `confirm-title-${++counter}`;
  protected readonly messageId = `confirm-message-${counter}`;
  private readonly dialog = viewChild.required<ElementRef<HTMLDialogElement>>('dialog');

  constructor() {
    const opener = inject(DOCUMENT).activeElement;
    afterNextRender(() => {
      const element = this.dialog().nativeElement;
      // `showModal` is missing in jsdom, which the unit tests run in.
      if (typeof element.showModal === 'function') element.showModal();
      else element.setAttribute('open', '');
    });
    inject(DestroyRef).onDestroy(() => {
      if (opener instanceof HTMLElement && opener.isConnected) opener.focus();
    });
  }

  /** Escape: the same as Cancel (the browser would close the dialog behind our back, so it is stopped). */
  protected onNativeCancel(event: Event): void {
    event.preventDefault();
    if (!this.busy()) this.cancelled.emit();
  }

  /** A click on the backdrop reaches the dialog element itself, never its content. */
  protected onClick(event: MouseEvent): void {
    if (event.target === this.dialog().nativeElement && !this.busy()) this.cancelled.emit();
  }
}
