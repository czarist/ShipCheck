import { codeBlock, readDoc, section } from './docs';

/**
 * The CSP of docs/desktop.md 5.3, read from the contract itself (not from the code under test),
 * with the backend origin filled in. The nonce stays as the literal `<nonce>`; use
 * `normalizeNonce` on a header to compare.
 */
export function contractCsp(backendOrigin: string | undefined): string {
  const block = codeBlock(section(readDoc('desktop.md'), '### 5.3 Content Security Policy'))
    .split('\n')
    .map((line) => line.trim())
    .join(' ');
  return backendOrigin === undefined
    ? block.replace(' <backend origin>', '')
    : block.replace('<backend origin>', backendOrigin);
}

/** Replaces the nonce of a served CSP header with `<nonce>`; returns the nonce too. */
export function normalizeNonce(header: string): { csp: string; nonce: string | undefined } {
  const match = /'nonce-([A-Za-z0-9_-]+)'/.exec(header);
  return {
    csp: header.replace(/'nonce-[A-Za-z0-9_-]+'/, "'nonce-<nonce>'"),
    nonce: match?.[1],
  };
}
