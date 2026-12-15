// The policy the browser tests serve the build under is compared with the block of docs/desktop.md 5.3, read from
// the contract itself (mounted read-only at /docs in the container), so that a change of the contract fails here
// instead of the browser tests silently proving an older policy.
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import { contentSecurityPolicy } from '../../tests/browser/support/desktop-like-server.ts';

const DESKTOP = resolve(import.meta.dirname, '../../../docs/desktop.md');

/** The directives of the ```text block under "### 5.3 Content Security Policy", one per element, `;` removed. */
function directivesOfSection53(markdown: string): string[] {
  const start = markdown.indexOf('### 5.3 Content Security Policy');
  const end = markdown.indexOf('\n### 5.4', start);
  if (start < 0 || end < start) throw new Error('docs/desktop.md has no section 5.3');
  const block = /```text\n([\s\S]*?)\n```/.exec(markdown.slice(start, end));
  if (block === null) throw new Error('docs/desktop.md 5.3 has no policy block');
  return (block[1] ?? '').split('\n').map((line) => line.trim().replace(/;$/, ''));
}

const section = directivesOfSection53(readFileSync(DESKTOP, 'utf8'));

describe('F1 acceptance: the policy of the browser tests is the one of docs/desktop.md 5.3', () => {
  it('reads the ten directives of the contract', () => {
    expect(section.map((directive) => directive.split(' ')[0])).toEqual([
      'default-src',
      'script-src',
      'style-src',
      'img-src',
      'font-src',
      'connect-src',
      'base-uri',
      'form-action',
      'frame-ancestors',
      'object-src',
    ]);
  });

  it('given a backend and a nonce, the served header is the contract block word for word', () => {
    const expected = section
      .join('; ')
      .replace('<nonce>', 'N')
      .replace('<backend origin>', 'http://127.0.0.1:18080');
    expect(contentSecurityPolicy('http://127.0.0.1:18080', 'N')).toBe(expected);
  });

  it('given no backend (mode none) and no nonce, connect-src and style-src are the bare forms of the contract', () => {
    const expected = section
      .join('; ')
      .replace(" 'nonce-<nonce>'", '')
      .replace(' <backend origin>', '');
    expect(contentSecurityPolicy(undefined, undefined)).toBe(expected);
    expect(expected).toContain("connect-src 'self'; ");
    expect(expected).toContain("style-src 'self'; ");
  });

  it('never allows inline code, eval or a remote source', () => {
    const header = contentSecurityPolicy('http://127.0.0.1:18080', 'N');
    expect(header).not.toMatch(/unsafe-inline|unsafe-eval|https?:\/\/(?!127\.0\.0\.1:18080)/);
  });
});
