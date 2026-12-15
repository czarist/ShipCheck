import { DOCUMENT } from '@angular/common';
import { Injectable, Injector, afterNextRender, inject } from '@angular/core';

/** Moves the keyboard focus where a screen reader user expects it after the page changed under them. */
@Injectable({ providedIn: 'root' })
export class PageFocus {
  private readonly document = inject(DOCUMENT);
  private readonly injector = inject(Injector);

  /** The start of the page: the main region (the target of the skip link). */
  main(): void {
    this.byId('main');
  }

  /**
   * The main region once the page has been rendered again. A modal dialog that is still open makes the rest of
   * the page inert, and an inert element refuses the focus: call this when the state that removes the dialog
   * has just been set, and the focus moves after the dialog is gone.
   */
  mainAfterRender(): void {
    afterNextRender(() => this.main(), { injector: this.injector });
  }

  /**
   * An element of the page that stays after the action, for a control that goes away with it (the button that
   * clears the filters, the button of a run that is cancelled). The element needs `tabindex="-1"` unless it is
   * focusable already. A missing id does nothing.
   */
  byId(id: string): void {
    this.document.getElementById(id)?.focus();
  }

  /** The element with this id has the keyboard focus now. */
  isOn(id: string): boolean {
    return this.document.activeElement?.id === id;
  }

  /** `byId` once the page has been rendered again: for an element that the state just set brings into the page. */
  byIdAfterRender(id: string): void {
    afterNextRender(() => this.byId(id), { injector: this.injector });
  }
}
