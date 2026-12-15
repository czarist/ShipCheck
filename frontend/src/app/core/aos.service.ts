import { DOCUMENT } from '@angular/common';
import { Injectable, inject } from '@angular/core';
import AOS from 'aos';
import { PREFERS_REDUCED_MOTION } from './tokens';

/**
 * Entrance animations with AOS (DECISIONS.md #18): `data-aos` on an element, bundled from npm.
 * Off under `prefers-reduced-motion` (AOS then removes the attributes, so every element is shown as
 * it is), refreshed on route changes, and never delaying content: if AOS cannot start, the attributes
 * are removed and the content shows.
 */
@Injectable({ providedIn: 'root' })
export class AosService {
  private readonly document = inject(DOCUMENT);
  private readonly reducedMotion = inject(PREFERS_REDUCED_MOTION);
  private started = false;
  private broken = false;

  /** Starts AOS once; calling it again does nothing. */
  start(): void {
    if (this.started) return;
    this.started = true;
    try {
      AOS.init({
        duration: 500,
        easing: 'ease-out',
        once: true,
        disable: () => this.reducedMotion(),
      });
    } catch (error) {
      this.giveUp('could not start', error);
    }
  }

  /** Call after a route change has rendered: finds the new `data-aos` elements. */
  refresh(): void {
    if (!this.started) {
      // The first navigation can finish before the first render hook ran: start now, with the new elements.
      this.start();
      return;
    }
    if (this.broken || this.reducedMotion()) {
      // AOS watches the page only when it is enabled, so elements that rendered after the first start
      // (a routed page) keep their attributes: remove them, the content is shown as it is.
      this.showAll();
      return;
    }
    try {
      AOS.refreshHard();
    } catch (error) {
      this.giveUp('could not refresh', error);
    }
  }

  private giveUp(what: string, error: unknown): void {
    this.broken = true;
    console.warn(`aos: ${what}; showing the content without animation`, error);
    this.showAll();
  }

  private showAll(): void {
    for (const element of Array.from(this.document.querySelectorAll('[data-aos]'))) {
      element.removeAttribute('data-aos');
    }
  }
}
