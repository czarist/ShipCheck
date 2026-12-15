// F2 acceptance, source side (docs/testing.md layer 6; SECURITY.md "the text of an analyzed build is data"): the
// text of an analyzed build (names, paths, excerpts, string params) and the output of the AI are shown as plain
// text, so no template or component of the app may write HTML into the page or tell Angular to trust a value.
// The rest of F2 is in src/app/f2.acceptance.spec.ts and tests/browser/f2.acceptance.pw.ts.
import { readFileSync, readdirSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { describe, expect, it } from 'vitest';

const APP = resolve(import.meta.dirname, '../../src/app');

/** Every way to put a string into the page as markup, or to switch Angular's sanitizer off. */
export const UNSAFE_HTML_SINKS =
  /\[(?:inner|outer)HTML\]|\b(?:inner|outer)HTML\b|bypassSecurityTrust\w*|insertAdjacentHTML|document\.write|createContextualFragment|\bDOMParser\b|srcdoc/;

/** The sources of the app that ship: templates and components, not specs and not the generated API types. */
function shippedSources(dir: string): string[] {
  return readdirSync(dir, { recursive: true, withFileTypes: true })
    .filter((entry) => entry.isFile())
    .map((entry) => join(entry.parentPath, entry.name))
    .filter((path) => /\.(ts|html)$/.test(path) && !/\.spec\.ts$/.test(path))
    .filter((path) => !/[\\/]generated[\\/]/.test(path))
    .sort();
}

describe('f2.acceptance: no unsafe HTML sink in the app', () => {
  it('has no innerHTML, outerHTML, bypassSecurityTrust, insertAdjacentHTML, document.write or srcdoc in a template or a component', () => {
    const files = shippedSources(APP);
    expect(files.length).toBeGreaterThan(20);
    const found = files.flatMap((path) =>
      readFileSync(path, 'utf8')
        .split('\n')
        .flatMap((line, index) =>
          UNSAFE_HTML_SINKS.test(line)
            ? [`${path.slice(APP.length + 1)}:${index + 1}: ${line.trim()}`]
            : [],
        ),
    );
    expect(found).toEqual([]);
  });

  it('recognizes each sink it looks for', () => {
    for (const sample of [
      '<div [innerHTML]="text"></div>',
      'el.innerHTML = text;',
      'el.outerHTML = text;',
      'this.sanitizer.bypassSecurityTrustHtml(text)',
      'this.sanitizer.bypassSecurityTrustResourceUrl(text)',
      'el.insertAdjacentHTML("beforeend", text)',
      'document.write(text)',
      'range.createContextualFragment(text)',
      'new DOMParser().parseFromString(text, "text/html")',
      '<iframe [srcdoc]="text"></iframe>',
    ]) {
      expect(UNSAFE_HTML_SINKS.test(sample), sample).toBe(true);
    }
    expect(UNSAFE_HTML_SINKS.test('<p>{{ finding.title }}</p>')).toBe(false);
    expect(UNSAFE_HTML_SINKS.test('el.textContent = text;')).toBe(false);
  });
});
