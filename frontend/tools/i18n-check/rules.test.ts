// The rules of docs/i18n.md "The i18n check", each with a passing and a failing input.
import { describe, expect, it } from 'vitest';
import { toSegment as appToSegment } from '../../src/app/i18n/message-args.ts';
import { canonicalJson } from './json.ts';
import {
  type Changes,
  EN_TREE,
  OPENAPI,
  PT_TREE,
  type Tree,
  clone,
  localeFile,
  makeInput,
  manifestInput,
  param,
  setPath,
} from './fixtures/input.ts';
import {
  type Problem,
  checkArguments,
  checkEnumLabels,
  checkFormat,
  checkKeyUse,
  checkManifest,
  checkMenusAndDialogs,
  checkNamespaces,
  checkParity,
  checkTemplates,
  checkValues,
  expectedValueKeys,
  matchesAllowed,
  stringLeaves,
  toSegment,
} from './rules.ts';

const lines = (problems: readonly Problem[]): string[] =>
  problems.map((p) => `${p.rule} [${p.locale}] ${p.key}: ${p.message}`);

/** Expects one problem line that contains the fragment, and prints the lines found otherwise. */
function expectLine(problems: readonly Problem[], fragment: string): void {
  expect(
    lines(problems).some((line) => line.includes(fragment)),
    `expected a problem containing ${JSON.stringify(fragment)}, got:\n${lines(problems).join('\n') || '(none)'}`,
  ).toBe(true);
}

/** The baseline with one key changed in `en` (and optionally in `pt-BR`). */
type Leaf = string | Tree | undefined;

/** Several keys set (or removed, with `undefined`) in `en` and `pt-BR`: `[path, en, pt]`, `pt` defaulting to `en`. */
function withKeys(...entries: [path: string, en: Leaf, ...pt: [Leaf?]][]): Changes {
  const enTree = clone(EN_TREE);
  const ptTree = clone(PT_TREE);
  for (const [path, en, ...pt] of entries) {
    setPath(enTree, path, en);
    setPath(ptTree, path, pt.length > 0 ? pt[0] : en);
  }
  return { en: enTree, pt: ptTree };
}

const withKey = (path: string, en: Leaf, ...pt: [Leaf?]): Changes => withKeys([path, en, ...pt]);

describe('baseline', () => {
  it('has no problem in any rule', () => {
    const input = makeInput();
    for (const check of [
      checkManifest,
      checkFormat,
      checkParity,
      checkValues,
      checkArguments,
      checkNamespaces,
      checkKeyUse,
      checkTemplates,
      checkMenusAndDialogs,
      checkEnumLabels,
    ]) {
      expect(lines(check(input))).toEqual([]);
    }
  });
});

describe('I18N-01 manifest and files', () => {
  const entry = (tag: string, extra: object = {}) => ({ tag, name: tag, dir: 'ltr', ...extra });

  it('reports a manifest that cannot be read, and nothing else', () => {
    const problems = checkManifest(
      makeInput({ manifestError: 'unexpected character at offset 0', manifest: undefined }),
    );
    expect(lines(problems)).toEqual([
      'I18N-01 [-] locales/index.json: manifest cannot be read: unexpected character at offset 0',
    ]);
  });

  it('requires UTF-8 without BOM, LF and a final newline', () => {
    const manifest = { version: 1, locales: [entry('en'), entry('pt-BR')] };
    const json = JSON.stringify(manifest, null, 2);
    expectLine(checkManifest(manifestInput(manifest, `\uFEFF${json}\n`)), 'without BOM');
    expectLine(
      checkManifest(manifestInput(manifest, `${json.replace(/\n/g, '\r\n')}\r\n`)),
      'without BOM',
    );
    expectLine(checkManifest(manifestInput(manifest, json)), 'final newline');
  });

  it('requires version 1 and a non-empty list of locales', () => {
    expectLine(
      checkManifest(manifestInput({ version: 2, locales: [entry('en')] }, undefined, ['en'])),
      '"version" must be 1',
    );
    expectLine(checkManifest(manifestInput({ version: 1, locales: [] })), 'no "locales"');
    expectLine(checkManifest(manifestInput({ version: 1 })), 'no "locales"');
    expectLine(checkManifest(manifestInput(null)), '"version" must be 1');
  });

  it('requires canonical, supported, unique tags with en first', () => {
    const files = ['en', 'pt-BR', 'pt_BR', 'pt-br', 'iw', 'xx'];
    expectLine(
      checkManifest(
        manifestInput({ version: 1, locales: [entry('en'), entry('pt_BR')] }, undefined, files),
      ),
      '"pt_BR" is not a canonical tag',
    );
    expectLine(
      checkManifest(
        manifestInput({ version: 1, locales: [entry('en'), entry('pt-br')] }, undefined, files),
      ),
      '"pt-br" is not a canonical tag',
    );
    expectLine(
      checkManifest(
        manifestInput({ version: 1, locales: [entry('en'), entry('iw')] }, undefined, files),
      ),
      'not equal to its canonical form',
    );
    expectLine(
      checkManifest(
        manifestInput({ version: 1, locales: [entry('en'), entry('xx')] }, undefined, files),
      ),
      'not supported by Intl',
    );
    expectLine(
      checkManifest(
        manifestInput({ version: 1, locales: [entry('en'), entry('en')] }, undefined, files),
      ),
      'tag listed twice',
    );
    expectLine(
      checkManifest(manifestInput({ version: 1, locales: [entry('pt-BR'), entry('en')] })),
      '"en" must be the first entry',
    );
    expectLine(
      checkManifest(manifestInput({ version: 1, locales: [{ name: 'x', dir: 'ltr' }] })),
      'locales[0]',
    );
  });

  it('requires dir ltr and a non-empty name', () => {
    expectLine(
      checkManifest(
        manifestInput({ version: 1, locales: [entry('en'), entry('pt-BR', { dir: 'rtl' })] }),
      ),
      '"dir" must be "ltr"',
    );
    expectLine(
      checkManifest(
        manifestInput({ version: 1, locales: [entry('en'), entry('pt-BR', { name: ' ' })] }),
      ),
      'autonym',
    );
    expectLine(
      checkManifest(
        manifestInput({ version: 1, locales: [entry('en'), entry('pt-BR', { name: 3 })] }),
      ),
      'autonym',
    );
  });

  it('requires a file for each entry and an entry for each file', () => {
    const manifest = { version: 1, locales: [entry('en'), entry('pt-BR')] };
    expectLine(
      checkManifest(manifestInput(manifest, undefined, ['en'])),
      'locales/pt-BR.json is missing',
    );
    expectLine(
      checkManifest(manifestInput(manifest, undefined, ['en', 'pt-BR', 'es'])),
      'locales/es.json has no entry in the manifest',
    );
  });
});

describe('I18N-02 file format', () => {
  const only = (tree: unknown, text?: string) =>
    checkFormat(makeInput({ extra: [localeFile('pt-BR', tree, text)], dropPt: true }));

  it('rejects a BOM, CR characters and invalid JSON', () => {
    expectLine(only(PT_TREE, `\uFEFF${canonicalJson(PT_TREE)}`), 'starts with a BOM');
    expectLine(only(PT_TREE, canonicalJson(PT_TREE).replace(/\n/g, '\r\n')), 'CR characters');
    const broken = {
      ...localeFile('pt-BR', undefined, '{'),
      parseError: 'unterminated string at offset 1',
    };
    expectLine(
      checkFormat(makeInput({ extra: [broken], dropPt: true })),
      'not valid JSON: unterminated string',
    );
  });

  it('rejects duplicate keys, a root that is not an object and non-string leaves', () => {
    const duplicated = { ...localeFile('pt-BR', PT_TREE), duplicates: ['app.title'] };
    expectLine(
      checkFormat(makeInput({ extra: [duplicated], dropPt: true })),
      'app.title: duplicate key',
    );
    expectLine(only([]), 'the root must be an object');
    expectLine(only({ app: { count: 3 } }), 'leaves must be strings');
    expectLine(only({ app: { list: ['a'] } }), 'leaves must be strings');
    expectLine(only({ app: { empty: {} } }), 'app.empty: leaves must be strings');
  });

  it('checks segments: count, pattern, length, and the length of the key', () => {
    expectLine(only({ title: 'x' }), 'a key has 2 to 5 segments, this one has 1');
    expectLine(only({ a: { b: { c: { d: { e: { f: 'x' } } } } } }), 'this one has 6');
    expectLine(only({ app: { Title: 'x' } }), 'segment "Title" must be lower snake case');
    expectLine(only({ app: { '1st': 'x' } }), 'segment "1st" must be lower snake case');
    const long = 'a'.repeat(41);
    expectLine(only({ app: { [long]: 'x' } }), `segment "${long}" has more than 40 characters`);
    const forty = 'a'.repeat(40);
    expectLine(only({ [forty]: { [forty]: { [forty]: 'x' } } }), 'at most 100 characters');
  });

  it('requires keys sorted in code unit order and the canonical text', () => {
    expectLine(only({ app: { b: 'x', a: 'y' } }), 'app: keys are not sorted');
    expectLine(only({ b: { x: 'x' }, a: { x: 'x' } }), '(root): keys are not sorted');
    expectLine(only(PT_TREE, JSON.stringify(PT_TREE, null, 4) + '\n'), 'not in canonical form');
    expectLine(only(PT_TREE, canonicalJson(PT_TREE).trimEnd()), 'not in canonical form');
  });
});

describe('I18N-03 key parity', () => {
  it('reports a missing key with the en text, and a key that is not in en', () => {
    const missing = checkParity(makeInput(withKey('app.title', 'ShipCheck', undefined)));
    expect(lines(missing)).toEqual(['I18N-03 [pt-BR] app.title: key missing (en: "ShipCheck")']);
    const orphan = checkParity(
      makeInput({
        pt: { ...clone(PT_TREE), app: { ...(PT_TREE['app'] as Tree), old_label: 'x' } },
      }),
    );
    expect(lines(orphan)).toEqual(['I18N-03 [pt-BR] app.old_label: key not in en']);
  });

  it('treats every key of a locale as orphan when there is no en to compare against', () => {
    const input = {
      ...makeInput(),
      locales: new Map([['es', localeFile('es', { app: { x: 'y' } })]]),
    };
    expect(lines(checkParity(input))).toEqual(['I18N-03 [es] app.x: key not in en']);
  });
});

describe('I18N-04 values', () => {
  const problemsFor = (value: string, key = 'app.extra') =>
    checkValues(makeInput(withKey(key, value)));

  it.each([
    ['', 'value is empty'],
    [' padded', 'leading or trailing space'],
    ['two\nlines', 'control character or line break'],
    ['tab\there', 'control character or line break'],
    ['<b>bold</b>', 'HTML tag'],
    ['Fish &amp; chips', 'character reference'],
    ['R&D team', 'valid only in menu values'],
    ["it's", 'ASCII apostrophe'],
    ['{open', 'invalid ICU message'],
    ['{n, selectordinal, one {#st} other {#th}}', 'selectordinal is not allowed'],
    ['{n, plural, offset:1 one {#} other {#}}', 'offset'],
    ['{n, number, percent}', 'number arguments take no style'],
    ['{d, date, yyyy}', 'date and time styles are short, medium or long'],
    ['{d, time, full}', 'date and time styles are short, medium or long'],
    [
      '{a, select, x {{b, select, y {{c, select, z {deep} other {deep}}} other {deep}}} other {deep}}',
      'nesting is deeper than two levels',
    ],
  ])('rejects %j', (value, fragment) => {
    expectLine(problemsFor(value), fragment);
  });

  it.each([
    "Type '{'name'}' here",
    'Fish & chips',
    'R & D',
    'Don’t panic',
    '{n, number} files',
    '{d, date, short} {t, time, medium} {d, date}',
    '{n, plural, one {# file} other {# files}} in {k, select, a {one} other {many}}',
  ])('accepts %j', (value) => {
    expect(lines(problemsFor(value))).toEqual([]);
  });

  it('allows a mnemonic in menu values and only simple messages in menu and dialog', () => {
    expect(lines(checkValues(makeInput(withKey('menu.file.open', '&Open'))))).toEqual([]);
    expectLine(
      checkValues(
        makeInput(withKey('menu.file.open', '{n, plural, one {# file} other {# files}}')),
      ),
      'simple messages',
    );
    expectLine(
      checkValues(makeInput(withKey('dialog.about.text', '{k, select, a {x} other {y}}'))),
      'simple messages',
    );
    expect(lines(checkValues(makeInput(withKey('dialog.about.text', 'About {name}'))))).toEqual([]);
  });
});

describe('I18N-05 arguments', () => {
  it('requires the same argument names in every locale', () => {
    const problems = checkArguments(
      makeInput(withKey('app.greeting', 'Hello, {name}', 'Olá, {nome}')),
    );
    expectLine(problems, 'I18N-05 [pt-BR] app.greeting: arguments differ (en: name; pt-BR: nome)');
    expectLine(
      checkArguments(makeInput(withKey('app.greeting', 'Hello', 'Olá, {nome}'))),
      'en: none; pt-BR: nome',
    );
  });

  it('requires the plural categories of the locale and a valid argument name', () => {
    const pt = clone(PT_TREE);
    setPath(pt, 'app.items', '{count, plural, one {# item} other {# itens}}');
    const categories = new Intl.PluralRules('pt-BR').resolvedOptions().pluralCategories;
    expect(categories).toContain('many');
    expectLine(
      checkArguments(makeInput({ pt })),
      'plural "count" lacks the category "many" of pt-BR',
    );
    expectLine(
      checkArguments(makeInput(withKey('app.extra', 'Hi {Name}'))),
      'argument "Name" must match',
    );
    expectLine(
      checkArguments(makeInput(withKey('app.extra', 'Hi {first_name}'))),
      'argument "first_name" must match',
    );
  });

  it('restricts fallback and backend messages', () => {
    expectLine(
      checkArguments(makeInput(withKey('fallback.error', 'Error {code} {extra}'))),
      'fallback messages take only "code", not "extra"',
    );
    expectLine(
      checkArguments(makeInput(withKey('backend.starting.title', 'Starting {foo}'))),
      '"foo" is not a backend-status param',
    );
    expect(
      lines(
        checkArguments(
          makeInput(
            withKey(
              'backend.starting.title',
              'Try {attempt}/{attempts}, exit {exitCode}, {restarts}, {seconds}s, {status}',
            ),
          ),
        ),
      ),
    ).toEqual([]);
  });

  it('checks errors, violations and findings against the declared params', () => {
    expectLine(
      checkArguments(makeInput(withKey('errors.not_found', 'Not found {nope}'))),
      '"nope" is not a param declared in docs/api.openapi.yaml',
    );
    expectLine(
      checkArguments(makeInput(withKey('violations.too_long', 'At most {nope}'))),
      '"nope" is not a param declared',
    );
    expectLine(
      checkArguments(makeInput(withKey('findings.missing_asset.title', 'Missing {nope}'))),
      '"nope" is not a param declared',
    );
    expectLine(
      checkArguments(makeInput(withKey('errors.too_big', 'At most {max}'))),
      'numeric param "max" must be used with number or plural',
    );
    expect(
      lines(
        checkArguments(
          makeInput(
            withKey(
              'errors.too_big',
              '{max, plural, one {# byte} other {# bytes}}',
              '{max, plural, one {# byte} many {# de bytes} other {# bytes}}',
            ),
          ),
        ),
      ),
    ).toEqual([]);
  });

  it('accepts the derived <name>Count of an array param, as number or plural only', () => {
    const plural = (many: boolean) =>
      `{pathsCount, plural, one {# path} ${many ? 'many {# of paths} ' : ''}other {# paths}}`;
    expect(
      lines(
        checkArguments(
          makeInput(withKey('findings.missing_asset.description', plural(false), plural(true))),
        ),
      ),
    ).toEqual([]);
    expectLine(
      checkArguments(makeInput(withKey('findings.missing_asset.description', 'In {pathsCount}'))),
      'numeric param "pathsCount" must be used',
    );
    expectLine(
      checkArguments(makeInput(withKey('findings.missing_asset.description', 'In {pathCount}'))),
      '"pathCount" is not a param declared',
    );
  });

  it('skips a value that does not parse (I18N-04 reports it)', () => {
    expect(checkArguments(makeInput(withKey('app.extra', '{open')))).toEqual([]);
  });
});

describe('I18N-06 code namespaces', () => {
  it('reports missing and orphan error and violation keys', () => {
    expectLine(
      checkNamespaces(makeInput(withKey('errors.too_big', undefined))),
      'I18N-06 [-] errors.too_big: no key for ErrorCode in docs/api.openapi.yaml',
    );
    expectLine(
      checkNamespaces(makeInput(withKey('errors.bogus', 'x'))),
      'I18N-06 [en] errors.bogus: key has no ErrorCode in docs/api.openapi.yaml',
    );
    expectLine(
      checkNamespaces(makeInput(withKey('violations.too_long', undefined))),
      'violations.too_long: no key for ViolationCode',
    );
    expectLine(
      checkNamespaces(makeInput(withKey('violations.bogus', 'x'))),
      'violations.bogus: key has no ViolationCode',
    );
  });

  it('requires title and description for each finding code, and no orphan finding', () => {
    expectLine(
      checkNamespaces(makeInput(withKey('findings.missing_asset.description', undefined))),
      'findings.missing_asset.description: no key for FindingCode',
    );
    expectLine(
      checkNamespaces(makeInput(withKey('findings.zzz.title', 'x'))),
      'findings.zzz.title: key has no FindingCode',
    );
  });

  it('accepts remediation texts, and skips findings until the backend publishes FindingCode', () => {
    expect(
      lines(checkNamespaces(makeInput(withKey('findings.missing_asset.remediation', 'Add it')))),
    ).toEqual([]);
    const noFindings = makeInput({
      ...withKey('findings.zzz.title', 'x'),
      openapi: { ...OPENAPI, findingCodes: undefined },
    });
    expect(lines(checkNamespaces(noFindings))).toEqual([]);
  });

  it('requires a values key for each enum value of a param, and no orphan', () => {
    expectLine(
      checkNamespaces(makeInput(withKey('values.kind.audio', undefined))),
      'values.kind.audio: no key for an enum-typed param',
    );
    expectLine(
      checkNamespaces(makeInput(withKey('values.kind.video', 'Video'))),
      'values.kind.video: key has no enum value',
    );
  });

  it('derives the values segments from the param name and the value', () => {
    const openapi = {
      ...OPENAPI,
      findingParams: new Map([
        ['assetKind', param('assetKind', 'string', ['audio_clip', 'AudioClip', 'PNG'])],
      ]),
    };
    expect([...expectedValueKeys(openapi)].sort()).toEqual([
      'values.asset_kind.audio_clip',
      'values.asset_kind.png',
    ]);
    for (const name of ['apiKey', 'baseUrl', 'maxRetries', 'x', 'a1B2', 'already_snake'])
      expect(toSegment(name)).toBe(appToSegment(name));
  });

  it('checks backend names, parts and the required fallback keys', () => {
    expectLine(
      checkNamespaces(makeInput(withKey('backend.starting.hint', 'x'))),
      'backend.starting.hint: only title and description are allowed',
    );
    expectLine(
      checkNamespaces(makeInput(withKey('backend.broken.title', 'x'))),
      'backend.broken.description: missing part of a backend status',
    );
    expectLine(
      checkNamespaces(makeInput(withKey('backend.orphan', 'x'))),
      'backend.orphan: backend keys are backend.<name>.title',
    );
    expectLine(
      checkNamespaces(makeInput(withKey('fallback.error', undefined))),
      'fallback.error: required fallback key is missing',
    );
    expectLine(
      checkNamespaces(makeInput(withKey('fallback.backend.title', undefined))),
      'fallback.backend.title: required fallback key',
    );
  });
});

describe('I18N-07 key use', () => {
  const scan = (changes: Partial<ReturnType<typeof makeInput>['scan']>): Changes => ({
    scan: { ...makeInput().scan, ...changes },
  });

  it('reports a used key that is not in en', () => {
    const keys = [...makeInput().scan.keys, { key: 'app.nope', where: 'src/app/x.html' }];
    expectLine(
      checkKeyUse(makeInput(scan({ keys }))),
      'I18N-07 [-] app.nope: key is used in src/app/x.html but is not in en',
    );
  });

  it('reports dynamic keys outside the code-mapping service and outside the allowed namespaces', () => {
    const dynamic = [
      {
        where: 'src/app/y.html',
        detail: 'the "t" pipe is applied to an expression, not to a string literal',
      },
    ];
    expectLine(
      checkKeyUse(makeInput(scan({ dynamic }))),
      'src/app/y.html: the "t" pipe is applied to an expression',
    );
    const dynamicHeads = [{ head: 'app.', where: 'src/app/i18n/code-messages.ts:5' }];
    expectLine(
      checkKeyUse(makeInput(scan({ dynamicHeads }))),
      'dynamic key "app.${...}" is outside errors, violations',
    );
  });

  it('reports a key that nothing references, except exempt namespaces and allow-listed entries', () => {
    const unused = withKey('app.extra', 'Extra');
    expectLine(
      checkKeyUse(makeInput(unused)),
      'I18N-07 [en] app.extra: key is not used by any template or code',
    );
    expect(
      lines(
        checkKeyUse(
          makeInput({ ...unused, allowed: [{ key: 'app.extra', reason: 'kept for F2' }] }),
        ),
      ),
    ).toEqual([]);
    expect(
      lines(
        checkKeyUse(makeInput({ ...unused, allowed: [{ key: 'app.*', reason: 'kept for F2' }] })),
      ),
    ).toEqual([]);
    expect(lines(checkKeyUse(makeInput(withKey('menu.file.open', '&Open'))))).toEqual([]);
  });

  it('validates the allow-list: reason, wildcard position and a match', () => {
    const unused = withKey('app.extra', 'Extra');
    expectLine(
      checkKeyUse(makeInput({ ...unused, allowed: [{ key: 'app.extra', reason: ' ' }] })),
      'app.extra: allow-list entry has no reason',
    );
    expectLine(
      checkKeyUse(makeInput({ ...unused, allowed: [{ key: 'app.*.x', reason: 'r' }] })),
      '"*" is allowed only as the last segment',
    );
    expectLine(
      checkKeyUse(makeInput({ ...unused, allowed: [{ key: 'settings.*', reason: 'r' }] })),
      'settings.*: allow-list entry matches no key',
    );
    expectLine(
      checkKeyUse(makeInput({ ...unused, allowed: [{ key: 'app.gone', reason: 'r' }] })),
      'app.gone: allow-list entry matches no key',
    );
  });

  it('matches allow-list patterns on whole segments', () => {
    expect(matchesAllowed('app.*', 'app.title')).toBe(true);
    expect(matchesAllowed('app.*', 'application.title')).toBe(false);
    expect(matchesAllowed('app.title', 'app.title')).toBe(true);
    expect(matchesAllowed('app.title', 'app.title.x')).toBe(false);
  });
});

describe('I18N-08 templates', () => {
  it('turns every template issue into a problem', () => {
    const issues = [{ where: 'src/app/x.html', message: 'text node with a letter: "Hello"' }];
    expect(lines(checkTemplates(makeInput({ scan: { ...makeInput().scan, issues } })))).toEqual([
      'I18N-08 [-] src/app/x.html: text node with a letter: "Hello"',
    ]);
  });
});

describe('I18N-10 menus and dialogs', () => {
  it('requires three segments, a title per menu and per dialog, and no dialog.fatal', () => {
    expectLine(
      checkMenusAndDialogs(makeInput(withKey('menu.help', 'Help'))),
      'menu.help: menu keys have exactly three segments',
    );
    expectLine(
      checkMenusAndDialogs(makeInput(withKey('dialog.about.more.text', 'x'))),
      'dialog keys have exactly three segments',
    );
    expectLine(
      checkMenusAndDialogs(makeInput(withKey('menu.edit.title', undefined))),
      'menu.edit.title: menu.edit has no title',
    );
    expectLine(
      checkMenusAndDialogs(
        makeInput(withKeys(['dialog.about.text', 'Text'], ['dialog.about.title', undefined])),
      ),
      'dialog.about.title: dialog.about has no title',
    );
    expectLine(
      checkMenusAndDialogs(makeInput(withKey('dialog.fatal.title', 'x'))),
      'dialog.fatal.* belongs to the desktop bootstrap catalogue',
    );
  });

  it('keeps "_" and "&" out of the native button label of a dialog (a "select" value)', () => {
    for (const value of ['Select_file', '&Select', 'Select & go', 'Select&']) {
      expectLine(
        checkMenusAndDialogs(
          makeInput(
            withKeys(['dialog.pick_file.title', 'Pick'], ['dialog.pick_file.select', value]),
          ),
        ),
        'dialog.pick_file.select: a dialog "select" value is a native button label and has no "_" or "&"',
      );
    }
    expect(
      lines(
        checkMenusAndDialogs(
          makeInput(
            withKeys(
              ['dialog.pick_file.title', 'Pick a_file & more'],
              ['dialog.pick_file.select', 'Select file'],
            ),
          ),
        ),
      ),
    ).toEqual([]);
  });

  it('checks mnemonics: "&" followed by a letter or digit, at most one, unique per menu and among menu titles', () => {
    expectLine(
      checkMenusAndDialogs(makeInput(withKey('menu.file.open', 'Open &'))),
      '"&" must be followed by a letter or digit',
    );
    expectLine(
      checkMenusAndDialogs(makeInput(withKey('menu.file.open', '& Open'))),
      '"&" must be followed by a letter or digit',
    );
    expectLine(
      checkMenusAndDialogs(makeInput(withKey('menu.file.open', '&Op&en'))),
      'a value has at most one mnemonic',
    );
    expectLine(
      checkMenusAndDialogs(makeInput(withKey('menu.file.save', '&quit'))),
      'mnemonic "Q" already used by menu.file.quit',
    );
    expectLine(
      checkMenusAndDialogs(makeInput(withKey('menu.file.title', '&Edit'))),
      'already used by menu.edit.title',
    );
  });

  it('accepts a literal ampersand written "&&", an item without a mnemonic, and the same letter in different menus', () => {
    expect(lines(checkMenusAndDialogs(makeInput(withKey('menu.file.qa', 'Q&&A'))))).toEqual([]);
    expect(lines(checkMenusAndDialogs(makeInput(withKey('menu.file.about', 'About'))))).toEqual([]);
    expect(lines(checkMenusAndDialogs(makeInput(withKey('menu.file.copy', '&Copy'))))).toEqual([]);
  });
});

describe('I18N-11 enum labels', () => {
  const enums = new Map([
    ['Level', ['low', 'high']],
    ['ErrorCode', ['x.y']],
    ['ParamKind', ['a']],
    ['FindingParamCause', ['a']],
  ]);
  const labelled = (extra: Changes = {}): Changes => ({
    ...withKeys(['app.level.low', 'Low'], ['app.level.high', 'High']),
    openapi: { ...OPENAPI, enums, paramEnumSchemas: new Set(['ParamKind', 'FindingParamCause']) },
    enumLabels: [{ schema: 'Level', prefix: 'app.level' }],
    scan: {
      ...makeInput().scan,
      keys: ['app.greeting', 'app.items', 'app.title', 'app.level.low', 'app.level.high'].map(
        (key) => ({ key, where: 'src/app/x.html' }),
      ),
    },
    ...extra,
  });

  it('accepts labels for every value, and leaves the code and param enums to the other rules', () => {
    expect(lines(checkEnumLabels(makeInput(labelled())))).toEqual([]);
  });

  it('reports a value without a label and a key under the prefix without a value', () => {
    expectLine(
      checkEnumLabels(makeInput(labelled(withKey('app.level.high', undefined)))),
      'I18N-11 [-] app.level.high: no label for a value of Level',
    );
    expectLine(
      checkEnumLabels(
        makeInput(
          labelled(
            withKeys(
              ['app.level.low', 'Low'],
              ['app.level.high', 'High'],
              ['app.level.extra', 'Extra'],
            ),
          ),
        ),
      ),
      'I18N-11 [en] app.level.extra: key has no value of Level',
    );
  });

  it('turns a value into its snake case segment, like the code mapping does', () => {
    const input = makeInput({
      ...withKeys(['app.state.in_progress', 'In progress']),
      openapi: { ...OPENAPI, enums: new Map([['State', ['inProgress']]]) },
      enumLabels: [{ schema: 'State', prefix: 'app.state' }],
    });
    expect(lines(checkEnumLabels(input))).toEqual([]);
  });

  it.each(['ThingCode', 'ParamThing', 'FindingParamThing', 'ErrorCodes'])(
    'does not skip a future enum named %s that no params property references',
    (name) => {
      const input = makeInput({
        openapi: { ...OPENAPI, enums: new Map([[name, ['a']]]) },
      });
      expectLine(checkEnumLabels(input), `I18N-11 [-] ${name}: enum has no labels`);
    },
  );

  it('skips the three code catalogues and the enums that a params property references', () => {
    const input = makeInput({
      openapi: {
        ...OPENAPI,
        enums: new Map([
          ['ErrorCode', ['a.b']],
          ['ViolationCode', ['c.d']],
          ['FindingCode', ['e.f']],
          ['ParamThing', ['g']],
        ]),
        paramEnumSchemas: new Set(['ParamThing']),
      },
    });
    expect(lines(checkEnumLabels(input))).toEqual([]);
  });

  it('wants a key for each client state in "extra", and nothing else without a value', () => {
    const base = {
      ...withKeys(['app.level.low', 'Low'], ['app.level.high', 'High']),
      openapi: { ...OPENAPI, enums: new Map([['Level', ['low', 'high']]]) },
    };
    const withExtra = {
      enumLabels: [{ schema: 'Level', prefix: 'app.level', extra: ['unknown'] }],
    };
    expectLine(
      checkEnumLabels(makeInput({ ...base, ...withExtra })),
      'I18N-11 [-] app.level.unknown: no label for the client state listed in "extra"',
    );
    const labelled = makeInput({
      ...withKeys(
        ['app.level.low', 'Low'],
        ['app.level.high', 'High'],
        ['app.level.unknown', 'Unknown'],
      ),
      openapi: base.openapi,
      ...withExtra,
    });
    expect(lines(checkEnumLabels(labelled))).toEqual([]);
    expectLine(
      checkEnumLabels(
        makeInput({
          ...base,
          ...withKeys(
            ['app.level.low', 'Low'],
            ['app.level.high', 'High'],
            ['app.level.stray', 'Stray'],
          ),
          enumLabels: [{ schema: 'Level', prefix: 'app.level' }],
        }),
      ),
      'I18N-11 [en] app.level.stray: key has no value of Level',
    );
  });

  it('reports a configured schema that the OpenAPI document does not have', () => {
    expectLine(
      checkEnumLabels(makeInput({ enumLabels: [{ schema: 'Gone', prefix: 'app.gone' }] })),
      'I18N-11 [-] Gone: schema has no closed set of strings',
    );
  });

  it('reports an enum with neither labels nor an exemption, and accepts an exemption with a reason', () => {
    const open = makeInput({ openapi: { ...OPENAPI, enums: new Map([['Mood', ['calm']]]) } });
    expectLine(checkEnumLabels(open), 'I18N-11 [-] Mood: enum has no labels');
    const exempt = makeInput({
      openapi: { ...OPENAPI, enums: new Map([['Mood', ['calm']]]) },
      enumExempt: [{ schema: 'Mood', reason: 'labelled elsewhere' }],
    });
    expect(lines(checkEnumLabels(exempt))).toEqual([]);
  });

  it('reports an exemption without a reason or for a schema that is gone', () => {
    const input = makeInput({
      openapi: { ...OPENAPI, enums: new Map([['Mood', ['calm']]]) },
      enumExempt: [
        { schema: 'Mood', reason: ' ' },
        { schema: 'Gone', reason: 'was removed' },
      ],
    });
    expectLine(checkEnumLabels(input), 'I18N-11 [-] Mood: enum exemption has no reason');
    expectLine(checkEnumLabels(input), 'I18N-11 [-] Gone: exempt schema has no closed set');
  });
});

describe('stringLeaves', () => {
  it('keeps string leaves and ignores a file that did not parse', () => {
    expect([...stringLeaves(localeFile('en', { a: { b: 'x', c: 1 } })).entries()]).toEqual([
      ['a.b', 'x'],
    ]);
    expect(stringLeaves({ ...localeFile('en', undefined, ''), parseError: 'x' }).size).toBe(0);
  });
});
