// What the source scan recognises (docs/i18n.md: "the check's own tests cover each form") and what it reports
// for I18N-07 and I18N-08, on small projects written to a temporary folder.
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { afterAll, describe, expect, it } from 'vitest';
import { type SourceScan, scanSources } from './sources.ts';

const roots: string[] = [];
afterAll(() => {
  for (const root of roots) rmSync(root, { recursive: true, force: true });
});

function scan(files: Record<string, string>): SourceScan {
  const root = mkdtempSync(join(tmpdir(), 'shipcheck-scan-'));
  roots.push(root);
  for (const [name, text] of Object.entries(files)) {
    const path = join(root, name);
    mkdirSync(dirname(path), { recursive: true });
    writeFileSync(path, text);
  }
  return scanSources(root);
}

const component = (
  body: string,
  decorator = "@Component({ selector: 'x', templateUrl: './x.html' })",
): string =>
  `import { Component } from '@angular/core';\n${decorator}\nexport class X {\n${body}\n}\n`;

const keysOf = (result: SourceScan): string[] => result.keys.map((use) => use.key).sort();
const messagesOf = (result: SourceScan): string[] => result.issues.map((issue) => issue.message);

describe('key uses in templates', () => {
  it('finds a literal key passed to the t pipe in text, bindings, arguments and blocks', () => {
    const result = scan({
      'src/app/x.ts': component(''),
      'src/app/x.html': `<p>{{ 'a.text' | t }}</p>
<button [attr.title]="'a.bound' | t">{{ 'a.args' | t: { n: 1 } }}</button>
@if (ok) { <span>{{ 'a.block' | t }}</span> } @else { <span>{{ 'a.else' | t }}</span> }
@for (item of items; track item) { <li>{{ 'a.loop' | t }}</li> }`,
    });
    expect(keysOf(result)).toEqual(['a.args', 'a.block', 'a.bound', 'a.else', 'a.loop', 'a.text']);
    expect(result.dynamic).toEqual([]);
    expect(result.templates).toEqual(['src/app/x.html']);
  });

  it('reports the t pipe applied to an expression', () => {
    const result = scan({
      'src/app/x.ts': component(''),
      'src/app/x.html': '<p>{{ key | t }}</p>',
    });
    expect(result.keys).toEqual([]);
    expect(result.dynamic).toEqual([
      {
        where: 'src/app/x.html',
        detail: 'the "t" pipe is applied to an expression, not to a string literal',
      },
    ]);
  });

  it('ignores other pipes and reads inline templates', () => {
    const result = scan({
      'src/app/x.ts': component(
        '',
        "@Component({ selector: 'x', template: `<p>{{ 'a.inline' | t }} {{ n | number }}</p>` })",
      ),
    });
    expect(keysOf(result)).toEqual(['a.inline']);
    expect(result.templates).toEqual(['src/app/x.ts (inline)']);
    expect(result.keys[0]?.where).toMatch(/^src\/app\/x\.ts:\d+ \(inline template\)$/);
  });

  it('ignores a decorator that is not Component and a Component without a literal template', () => {
    const result = scan({
      'src/app/x.ts': component('', '@Injectable({ providedIn: "root" })'),
      'src/app/y.ts': component('', '@Component({ selector: "y", template: someTemplate })'),
      'src/app/z.ts': component('', '@Component(options)'),
    });
    expect(result.templates).toEqual([]);
  });
});

describe('key uses in code', () => {
  const code = (body: string, file = 'src/app/s.ts'): Record<string, string> => ({
    [file]: `export class S { run() { ${body} } }\n`,
  });

  it('finds t() and i18n.format() with a literal key, and a template literal without substitutions', () => {
    const result = scan(
      code(
        "this.i18n.t('a.one'); i18n.format('a.two', {}); this.i18n.format('a.three'); translate.t('a.four'); this.i18n.t(`a.five`);",
      ),
    );
    expect(keysOf(result)).toEqual(['a.five', 'a.four', 'a.one', 'a.three', 'a.two']);
    expect(result.keys[0]?.where).toBe('src/app/s.ts:1');
  });

  it('does not take format() of another receiver for a translation call', () => {
    expect(
      scan(code("date.format('YYYY'); this.formatter.format('x'); format('y');")).keys,
    ).toEqual([]);
  });

  it('reports a key that is not a string literal, except in the code-mapping service and the pipe', () => {
    const dynamic = scan(code('this.i18n.t(key); this.i18n.format(`app.${x}`);'));
    expect(dynamic.dynamic.map((use) => use.detail)).toEqual([
      'this.i18n.t() is called with a key that is not a string literal',
      'this.i18n.format() is called with a key that is not a string literal',
    ]);
    expect(scan(code('this.i18n.format(key);', 'src/app/i18n/code-messages.ts')).dynamic).toEqual(
      [],
    );
  });

  describe('the pass-through call of the translate pipe', () => {
    const PIPE = 'src/app/i18n/translate.pipe.ts';
    const pipe = (
      members: string,
      file = PIPE,
      className = 'TranslatePipe',
    ): Record<string, string> => ({
      [file]: `export class ${className} { ${members} }\n`,
    });

    it('is allowed only in TranslatePipe.transform', () => {
      expect(scan(pipe('transform(key, args) { return this.i18n.t(key, args); }')).dynamic).toEqual(
        [],
      );
    });

    it('is reported in another method of the pipe, in another class, and in another file', () => {
      const members = 'other(key) { return this.i18n.t(key); }';
      expect(scan(pipe(members)).dynamic).toHaveLength(1);
      expect(
        scan(pipe('transform(key) { return this.i18n.t(key); }', PIPE, 'OtherPipe')).dynamic,
      ).toHaveLength(1);
      expect(
        scan(pipe('transform(key) { return this.i18n.t(key); }', 'src/app/other.ts')).dynamic,
      ).toHaveLength(1);
    });

    it('is reported outside any method, and in a method with a computed name', () => {
      expect(scan(pipe('field = this.i18n.t(key);')).dynamic).toHaveLength(1);
      expect(scan(pipe('[name](key) { return this.i18n.t(key); }')).dynamic).toHaveLength(1);
    });
  });

  it('records the namespace head of key templates in the code-mapping service only', () => {
    const body =
      'const a = `errors.${code}`; const b = `i18n: ${code}`; const c = `${base}.title`; const d = `backend.${name}.title`;';
    const result = scan(code(body, 'src/app/i18n/code-messages.ts'));
    expect(result.dynamicHeads.map((use) => use.head)).toEqual(['errors.', 'backend.']);
    expect(scan(code(body, 'src/app/other.ts')).dynamicHeads).toEqual([]);
  });

  it('does not scan specs, test helpers, generated code and declaration files', () => {
    const bad = 'this.i18n.t(key);';
    const result = scan({
      ...code(bad, 'src/app/s.spec.ts'),
      ...code(bad, 'src/testing/helper.ts'),
      ...code(bad, 'src/app/api/generated/schema.ts'),
      ...code(bad, 'src/app/types.d.ts'),
      'src/app/notes.txt': bad,
    });
    expect(result.dynamic).toEqual([]);
  });
});

describe('template issues (I18N-08)', () => {
  const issues = (html: string): string[] =>
    messagesOf(scan({ 'src/app/x.ts': component(''), 'src/app/x.html': html }));

  it('accepts templates whose text is all interpolations, symbols and numbers', () => {
    expect(
      issues(`<p>{{ 'a.b' | t }}</p><span aria-hidden="true" class="fas fa-bug"></span>
<input aria-label="{{ 'a.c' | t }}" [title]="'a.d' | t" placeholder="{{ x }}"><p>42 % - {{ 1 + 1 }}</p><p>  </p>
<img [alt]="text" src="x.png"><ng-template #t></ng-template>`),
    ).toEqual([]);
  });

  it('reports a text node with a letter, and text next to an interpolation', () => {
    expect(issues('<p>Hello</p>')).toEqual(['text node with a letter: "Hello"']);
    expect(issues('@if (ok) { <p>Hello</p> }')).toEqual(['text node with a letter: "Hello"']);
    expect(issues('<p>Hello {{ name }}</p>')).toEqual([
      'text next to an interpolation: "Hello {}"',
    ]);
    expect(issues('<p>{{ name }}:</p>')).toEqual([]);
  });

  it.each([
    'aria-label',
    'aria-description',
    'aria-placeholder',
    'aria-roledescription',
    'aria-valuetext',
    'alt',
    'title',
    'placeholder',
    'label',
  ])('reports a literal %s containing a letter', (name) => {
    expect(issues(`<div ${name}="Close"></div>`)).toEqual([`literal ${name}="Close"`]);
    expect(issues(`<div [${name}]="'Close'"></div>`)).toEqual([
      `literal text bound to ${name}: "Close"`,
    ]);
  });

  it('accepts a literal text attribute without a letter, and an attribute that is not a text attribute', () => {
    expect(
      issues(
        '<div title="123" aria-label="-" class="Big" data-x="Hello" aria-hidden="true"></div>',
      ),
    ).toEqual([]);
  });

  it('reports attributes on ng-template and on structural directives', () => {
    expect(issues('<ng-template aria-label="Hi"></ng-template>')).toEqual([
      'literal aria-label="Hi"',
    ]);
    expect(issues('<div *ngIf="ok" title="Hi"></div>')).toEqual(['literal title="Hi"']);
  });

  it('reports innerHTML and outerHTML bindings', () => {
    expect(issues('<div [innerHTML]="x"></div><div [outerHTML]="y"></div>')).toEqual([
      '[innerHTML] binding',
      '[outerHTML] binding',
    ]);
  });

  it('reports a template that does not parse', () => {
    expect(
      issues('<div><span></div>').some((message) => message.startsWith('template does not parse')),
    ).toBe(true);
  });

  it('reports the template where it is: external file, or decorator line of an inline template', () => {
    const external = scan({ 'src/app/x.ts': component(''), 'src/app/x.html': '<p>Hi</p>' });
    expect(external.issues[0]?.where).toBe('src/app/x.html');
    const inline = scan({
      'src/app/x.ts': component('', "@Component({ selector: 'x', template: '<p>Hi</p>' })"),
    });
    expect(inline.issues[0]?.where).toMatch(/^src\/app\/x\.ts:\d+ \(inline template\)$/);
  });
});
