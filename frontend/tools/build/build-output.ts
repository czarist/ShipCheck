// Static checks of the production build against docs/desktop.md 5.6 (the browser test then proves the CSP at run
// time): `index.html` at the root with `<base href="/">`, no inline script, no inline event handler, no inline
// style, no remote URL, no `eval` or `new Function`, and the session token of the environment nowhere in the output.
import { existsSync, readFileSync, readdirSync } from 'node:fs';
import { join } from 'node:path';

/**
 * Strings that look like URLs but are never requested: XML namespace names that Angular writes as strings, the
 * dummy base `http://fake` of the Angular router, used only to parse relative URLs, and the one documentation link
 * of the warning that Angular's URL sanitizer logs for an unsafe `href` (it comes with `routerLink`, and is text
 * in a message, never a request). Exact matches only: any other URL, even on the same host, is a problem. The
 * browser tests prove that the page makes no remote request.
 */
const INERT_URLS =
  /^(?:https?:\/\/www\.w3\.org\/|http:\/\/fake$|https:\/\/angular\.dev\/best-practices\/security#preventing-cross-site-scripting-xss$)/;

/**
 * `sessionToken` defaults to the `SHIPCHECK_SESSION_TOKEN` of the environment (the one the dev proxy uses): the
 * production build must not contain it in any file. The problem never prints the token.
 */
export function inspectBuild(
  root: string,
  sessionToken: string | undefined = process.env['SHIPCHECK_SESSION_TOKEN'],
): string[] {
  const problems: string[] = [];
  const indexPath = join(root, 'index.html');
  if (!existsSync(indexPath)) return [`index.html is missing from ${root}`];
  const html = readFileSync(indexPath, 'utf8');

  if (!/<base href="\/"\s*\/?>/.test(html)) problems.push('index.html must have <base href="/">');
  for (const match of html.matchAll(/<script\b([^>]*)>([\s\S]*?)<\/script>/gi)) {
    if (!/\bsrc=/.test(match[1] ?? '') || (match[2] ?? '').trim() !== '')
      problems.push('index.html has an inline <script>');
  }
  if (/\son[a-z]+\s*=/i.test(html))
    problems.push('index.html has an inline event handler attribute (on...=)');
  if (/\sstyle\s*=/i.test(html)) problems.push('index.html has an inline style attribute');
  if (/<style\b/i.test(html)) problems.push('index.html has a <style> element');
  if (/https?:\/\//i.test(html)) problems.push('index.html has a remote URL');
  if (!html.includes('__CSP_NONCE__'))
    problems.push(
      'index.html lacks the __CSP_NONCE__ placeholder of docs/desktop.md 5.3 (ngCspNonce)',
    );

  const files = readdirSync(root, { recursive: true, withFileTypes: true })
    .filter((entry) => entry.isFile())
    .map((entry) => join(entry.parentPath, entry.name))
    .sort();
  for (const path of files) {
    const name = path
      .slice(root.length + 1)
      .split('\\')
      .join('/');
    if (
      sessionToken !== undefined &&
      sessionToken !== '' &&
      readFileSync(path).includes(sessionToken)
    )
      problems.push(`${name} contains the session token of SHIPCHECK_SESSION_TOKEN`);
    if (name.startsWith('locales/') || !/\.(js|css|mjs)$/.test(name)) continue;
    const text = readFileSync(path, 'utf8');
    for (const url of text.match(/https?:\/\/[^\s"'`)\\]+/g) ?? []) {
      if (!INERT_URLS.test(url)) problems.push(`${name} has a remote URL: ${url}`);
    }
    if (/\beval\s*\(/.test(text)) problems.push(`${name} calls eval()`);
    if (/\bnew\s+Function\s*\(/.test(text)) problems.push(`${name} uses new Function()`);
  }
  return problems;
}
