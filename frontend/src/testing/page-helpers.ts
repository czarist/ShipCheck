// Small helpers of the page tests: type into a field, submit, pick, click and wait until the page shows something.
import type { ComponentFixture } from '@angular/core/testing';
import { flush, settle } from './harness';

/** The text of an element with white space collapsed. */
export const text = (el: Element | null | undefined): string =>
  (el?.textContent ?? '').replace(/\s+/g, ' ').trim();

export const all = <T extends Element = HTMLElement>(root: ParentNode, selector: string): T[] =>
  Array.from(root.querySelectorAll<T>(selector));

/** The first element of a selector whose text contains `fragment`. */
export const withText = <T extends Element = HTMLElement>(
  root: ParentNode,
  selector: string,
  fragment: string,
): T | undefined => all<T>(root, selector).find((element) => text(element).includes(fragment));

/** Types into a text field the way a user does: the value changes, then the `input` event fires. */
export function type(field: HTMLInputElement, value: string, event = 'input'): void {
  field.value = value;
  field.dispatchEvent(new Event(event, { bubbles: true }));
}

/** Picks an option of a `<select>`. */
export function pick(select: HTMLSelectElement, value: string): void {
  select.value = value;
  select.dispatchEvent(new Event('change', { bubbles: true }));
}

/** Sets a checkbox and fires its `change` event. */
export function check(box: HTMLInputElement, checked: boolean): void {
  box.checked = checked;
  box.dispatchEvent(new Event('change', { bubbles: true }));
}

/** Submits a form (a click on a submit button would do the same, jsdom does not run it for a disabled one). */
export function submit(form: HTMLFormElement): void {
  form.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
}

/** Renders until `done` is true (a poller or a timer is moving the page), or fails after `tries` rounds. */
export async function until(
  fixture: ComponentFixture<unknown>,
  done: () => boolean,
  tries = 200,
): Promise<void> {
  for (let round = 0; round < tries; round++) {
    await settle(fixture);
    if (done()) return;
    await new Promise<void>((resolve) => setTimeout(resolve, 2));
  }
  throw new Error('The page did not reach the expected state');
}

/** Lets pending requests answer and renders. */
export async function idle(fixture: ComponentFixture<unknown>): Promise<void> {
  await flush(10);
  await settle(fixture);
}

/**
 * WCAG 2.5.3 (Label in Name): the controls whose `aria-label` does not contain their visible text. A speech
 * user says what they see; the name they must say has to contain it. Empty when every control is fine.
 */
export function labelsMissingVisibleText(root: ParentNode): string[] {
  return all(root, 'button[aria-label], a[aria-label]').flatMap((control) => {
    const label = control.getAttribute('aria-label') ?? '';
    const visible = text(control);
    return visible === '' || label.toLowerCase().includes(visible.toLowerCase())
      ? []
      : [`"${label}" does not contain "${visible}"`];
  });
}
