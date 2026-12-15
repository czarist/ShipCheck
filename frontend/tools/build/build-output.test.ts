import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { afterAll, afterEach, describe, expect, it } from 'vitest';
import { inspectBuild } from './build-output.ts';

const roots: string[] = [];
afterAll(() => {
  for (const root of roots) rmSync(root, { recursive: true, force: true });
});

const GOOD_HTML = `<!doctype html><html lang="en"><head><meta charset="utf-8"><title>ShipCheck</title><base href="/">
<link rel="stylesheet" href="styles-ABC.css" nonce="__CSP_NONCE__"></head>
<body><app-root ngCspNonce="__CSP_NONCE__"></app-root><script src="main-ABC.js" type="module" nonce="__CSP_NONCE__"></script></body></html>`;

function build(files: Record<string, string>): string {
  const root = mkdtempSync(join(tmpdir(), 'shipcheck-out-'));
  roots.push(root);
  const all = {
    'index.html': GOOD_HTML,
    'main-ABC.js': 'const ns = "http://www.w3.org/2000/svg", base = "http://fake";',
    'styles-ABC.css': 'a{color:red}',
    ...files,
  };
  for (const [name, text] of Object.entries(all)) {
    mkdirSync(dirname(join(root, name)), { recursive: true });
    writeFileSync(join(root, name), text);
  }
  return root;
}

describe('inspectBuild (docs/desktop.md 5.6)', () => {
  it('accepts a build that satisfies the strict CSP', () => {
    expect(inspectBuild(build({}))).toEqual([]);
  });

  it('accepts the self-closing <base href="/"/> that the Angular build writes', () => {
    const html = GOOD_HTML.replace('<base href="/">', '<base href="/"/>');
    expect(inspectBuild(build({ 'index.html': html }))).toEqual([]);
  });

  it('allows the router dummy base http://fake but not a host that only starts with it', () => {
    expect(inspectBuild(build({ 'main-ABC.js': 'const b = "http://fake";' }))).toEqual([]);
    expect(inspectBuild(build({ 'main-ABC.js': 'const b = "http://fake.example/x";' }))).toEqual([
      'main-ABC.js has a remote URL: http://fake.example/x',
    ]);
  });

  it('allows the documentation link of the URL sanitizer warning of Angular (routerLink) and no other URL of that host', () => {
    const link = 'https://angular.dev/best-practices/security#preventing-cross-site-scripting-xss';
    expect(
      inspectBuild(build({ 'main-ABC.js': `console.warn("unsafe URL (see ${link})");` })),
    ).toEqual([]);
    expect(
      inspectBuild(build({ 'main-ABC.js': 'const a = "https://angular.dev/other";' })),
    ).toEqual(['main-ABC.js has a remote URL: https://angular.dev/other']);
    expect(inspectBuild(build({ 'main-ABC.js': `const a = "${link}-and-more";` }))).toEqual([
      `main-ABC.js has a remote URL: ${link}-and-more`,
    ]);
  });

  it('reports a missing index.html', () => {
    const root = mkdtempSync(join(tmpdir(), 'shipcheck-out-'));
    roots.push(root);
    expect(inspectBuild(root)).toEqual([`index.html is missing from ${root}`]);
  });

  it.each([
    ['no base href', GOOD_HTML.replace('<base href="/">', ''), 'must have <base href="/">'],
    [
      'a relative base href',
      GOOD_HTML.replace('<base href="/">', '<base href="./">'),
      'must have <base href="/">',
    ],
    [
      'an inline script',
      GOOD_HTML.replace('</body>', '<script>alert(1)</script></body>'),
      'inline <script>',
    ],
    [
      'a script with src and a body',
      GOOD_HTML.replace('</body>', '<script src="x.js">alert(1)</script></body>'),
      'inline <script>',
    ],
    [
      'an inline handler',
      GOOD_HTML.replace('<link ', '<link onload="this.rel=\'stylesheet\'" '),
      'inline event handler',
    ],
    [
      'an inline style attribute',
      GOOD_HTML.replace('<app-root', '<app-root style="color:red"'),
      'inline style attribute',
    ],
    [
      'a style element',
      GOOD_HTML.replace('</head>', '<style>a{}</style></head>'),
      '<style> element',
    ],
    [
      'a remote URL',
      GOOD_HTML.replace('styles-ABC.css', 'https://cdn.example/x.css'),
      'remote URL',
    ],
    [
      'no nonce placeholder',
      GOOD_HTML.replaceAll('__CSP_NONCE__', 'fixed'),
      '__CSP_NONCE__ placeholder',
    ],
  ])('reports %s in index.html', (_name, html, message) => {
    expect(inspectBuild(build({ 'index.html': html })).join('\n')).toContain(message);
  });

  it('reports remote URLs, eval and new Function in scripts and styles, but allows XML namespaces and locale files', () => {
    const problems = inspectBuild(
      build({
        'main-ABC.js': 'fetch("https://api.example/x"); eval("1"); new Function("return 1");',
        'styles-ABC.css': '@import url(http://fonts.example/f.css);',
        'media/ignored.woff2': 'https://not-inspected.example',
        'locales/en.json': '{"a": "see https://example.org"}',
      }),
    );
    expect(problems).toEqual([
      'main-ABC.js has a remote URL: https://api.example/x',
      'main-ABC.js calls eval()',
      'main-ABC.js uses new Function()',
      'styles-ABC.css has a remote URL: http://fonts.example/f.css',
    ]);
  });
  describe('the session token never reaches the build', () => {
    const TOKEN = 'tok-4f9c1e7a2b6d8035-session';
    const saved = process.env['SHIPCHECK_SESSION_TOKEN'];
    afterEach(() => {
      if (saved === undefined) delete process.env['SHIPCHECK_SESSION_TOKEN'];
      else process.env['SHIPCHECK_SESSION_TOKEN'] = saved;
    });

    it('reports every file that contains the token, binary and html included, without printing it', () => {
      const root = build({
        'index.html': GOOD_HTML.replace('</body>', '<!-- ' + TOKEN + ' --></body>'),
        'main-ABC.js': 'const t = "' + TOKEN + '";',
        'media/font.woff2': 'binary ' + TOKEN,
        'locales/en.json': '{"a": "' + TOKEN + '"}',
      });
      const problems = inspectBuild(root, TOKEN);
      expect(problems).toEqual([
        'index.html contains the session token of SHIPCHECK_SESSION_TOKEN',
        'locales/en.json contains the session token of SHIPCHECK_SESSION_TOKEN',
        'main-ABC.js contains the session token of SHIPCHECK_SESSION_TOKEN',
        'media/font.woff2 contains the session token of SHIPCHECK_SESSION_TOKEN',
      ]);
      expect(problems.join('\n')).not.toContain(TOKEN);
    });

    it('accepts a build without the token', () => {
      expect(inspectBuild(build({}), TOKEN)).toEqual([]);
    });

    it('checks nothing for an empty or missing token', () => {
      const root = build({ 'main-ABC.js': 'const t = "anything";' });
      expect(inspectBuild(root, '')).toEqual([]);
      expect(inspectBuild(root, undefined)).toEqual([]);
    });

    it('takes the token from SHIPCHECK_SESSION_TOKEN when none is given', () => {
      const root = build({ 'main-ABC.js': 'const t = "' + TOKEN + '";' });
      process.env['SHIPCHECK_SESSION_TOKEN'] = TOKEN;
      expect(inspectBuild(root)).toEqual([
        'main-ABC.js contains the session token of SHIPCHECK_SESSION_TOKEN',
      ]);
      process.env['SHIPCHECK_SESSION_TOKEN'] = '';
      expect(inspectBuild(root)).toEqual([]);
      delete process.env['SHIPCHECK_SESSION_TOKEN'];
      expect(inspectBuild(root)).toEqual([]);
    });
  });
});
