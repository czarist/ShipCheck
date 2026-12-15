// axe-core with the rule sets of WCAG 2.1 A and AA, shared by the accessibility tests of the shell and of the screens.
import AxeBuilder from '@axe-core/playwright';
import type { Page } from '@playwright/test';
import { expect } from './shell.ts';

/** Waits until the entrance animation of the page has finished: axe would read colors that are mid-transition. */
export async function entranceDone(page: Page): Promise<void> {
  await expect(page.locator('main [data-aos]').first()).toHaveClass(/aos-animate/);
  await page.waitForTimeout(700);
}

/** Axe on the whole page after the entrance animations have finished; the list is empty when the page is clean. */
export async function violationsOf(page: Page): Promise<string[]> {
  await entranceDone(page);
  return axeViolations(page);
}

/** Axe on the page as it is now (a screen under reduced motion has no animation to wait for). */
export async function axeViolations(page: Page): Promise<string[]> {
  const results = await new AxeBuilder({ page })
    .withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa'])
    .analyze();
  return results.violations.map(
    (v) => `${v.id}: ${v.nodes.map((n) => n.target.join(' ')).join(', ')}`,
  );
}
