// A small, valid check input shared by the tests of the rules: a manifest with `en` and `pt-BR`, matching
// locale trees, an API catalogue and a source scan that uses every key that is not exempt. The baseline has no
// problem; each test breaks one thing.
import { canonicalJson } from '../json.ts';
import type { OpenApiInfo, ParamInfo } from '../openapi.ts';
import type { CheckInput, LocaleFile } from '../rules.ts';

export type Tree = { [key: string]: string | Tree };

export const param = (
  name: string,
  type: string,
  enumValues?: string[],
  itemType?: string,
): ParamInfo => ({
  name,
  type,
  itemType,
  enumValues,
});

export const EN_TREE: Tree = {
  app: {
    greeting: 'Hello, {name}',
    items: '{count, plural, one {# item} other {# items}}',
    title: 'ShipCheck',
  },
  backend: { starting: { description: 'Attempt {attempt} of {attempts}', title: 'Starting' } },
  dialog: { about: { title: 'About' } },
  errors: { not_found: 'Not found', too_big: 'At most {max, number}' },
  fallback: {
    backend: { description: 'Code {code}', title: 'Backend problem' },
    error: 'Error {code}',
    finding: { description: 'Code {code}', title: 'Finding' },
    violation: 'Problem {code}',
  },
  findings: { missing_asset: { description: 'Not found in the build', title: 'Missing {path}' } },
  menu: {
    edit: { copy: '&Copy', cut: 'Cu&t', title: '&Edit' },
    file: { quit: '&Quit', title: '&File' },
  },
  values: { kind: { audio: 'Audio' } },
  violations: { too_long: 'At most {max, number}' },
};

export const PT_TREE: Tree = {
  app: {
    greeting: 'Olá, {name}',
    items: '{count, plural, one {# item} many {# de itens} other {# itens}}',
    title: 'ShipCheck',
  },
  backend: { starting: { description: 'Tentativa {attempt} de {attempts}', title: 'Iniciando' } },
  dialog: { about: { title: 'Sobre' } },
  errors: { not_found: 'Não encontrado', too_big: 'No máximo {max, number}' },
  fallback: {
    backend: { description: 'Código {code}', title: 'Problema no backend' },
    error: 'Erro {code}',
    finding: { description: 'Código {code}', title: 'Achado' },
    violation: 'Problema {code}',
  },
  findings: { missing_asset: { description: 'Não encontrado no build', title: 'Faltando {path}' } },
  menu: {
    edit: { copy: '&Copiar', cut: 'Cor&tar', title: '&Editar' },
    file: { quit: '&Sair', title: '&Arquivo' },
  },
  values: { kind: { audio: 'Áudio' } },
  violations: { too_long: 'No máximo {max, number}' },
};

export const OPENAPI: OpenApiInfo = {
  errorCodes: ['not_found', 'too_big'],
  violationCodes: ['too_long'],
  findingCodes: ['missing_asset'],
  errorParams: new Map([['max', param('max', 'integer')]]),
  violationParams: new Map([['max', param('max', 'integer')]]),
  findingParams: new Map([
    ['path', param('path', 'string')],
    ['kind', param('kind', 'string', ['audio'])],
    ['paths', param('paths', 'array', undefined, 'string')],
  ]),
  enums: new Map(),
  paramEnumSchemas: new Set(),
};

export const MANIFEST = {
  version: 1,
  locales: [
    { tag: 'en', name: 'English', dir: 'ltr' },
    { tag: 'pt-BR', name: 'Português (Brasil)', dir: 'ltr' },
  ],
};

export const clone = <T>(value: T): T => structuredClone(value);

/** Sets `a.b.c` in a tree, creating the objects on the way; `undefined` removes the leaf. */
export function setPath(tree: Tree, path: string, value: string | Tree | undefined): void {
  const parts = path.split('.');
  const last = parts.pop() as string;
  let node = tree;
  for (const part of parts) node = (node[part] ??= {}) as Tree;
  if (value === undefined) delete node[last];
  else node[last] = value;
}

export const localeFile = (
  tag: string,
  tree: unknown,
  text: string = canonicalJson(tree),
): LocaleFile => ({
  tag,
  text,
  parsed: tree,
  parseError: undefined,
  duplicates: [],
});

export interface Changes extends Partial<Omit<CheckInput, 'locales'>> {
  /** Replacement trees; the default is the baseline. */
  en?: Tree;
  pt?: Tree;
  /** Extra locale files, or `false` to drop pt-BR. */
  extra?: LocaleFile[];
  dropPt?: boolean;
}

export function makeInput(changes: Changes = {}): CheckInput {
  const { en, pt, extra, dropPt, ...rest } = changes;
  const locales = new Map<string, LocaleFile>([['en', localeFile('en', en ?? EN_TREE)]]);
  if (!dropPt) locales.set('pt-BR', localeFile('pt-BR', pt ?? PT_TREE));
  for (const file of extra ?? []) locales.set(file.tag, file);
  return {
    manifestText: `${JSON.stringify(MANIFEST, null, 2)}\n`,
    manifest: MANIFEST,
    manifestError: undefined,
    filesOnDisk: ['en', 'pt-BR'],
    locales,
    openapi: OPENAPI,
    scan: {
      keys: ['app.greeting', 'app.items', 'app.title'].map((key) => ({
        key,
        where: 'src/app/x.html',
      })),
      dynamic: [],
      dynamicHeads: [{ head: 'errors.', where: 'src/app/i18n/code-messages.ts:10' }],
      issues: [],
      templates: ['src/app/x.html'],
    },
    allowed: [],
    enumLabels: [],
    enumExempt: [],
    ...rest,
  };
}

/** A manifest variant for I18N-01 tests. */
export function manifestInput(
  manifest: unknown,
  text?: string,
  filesOnDisk: string[] = ['en', 'pt-BR'],
): CheckInput {
  return makeInput({
    manifest,
    manifestText: text ?? `${JSON.stringify(manifest, null, 2)}\n`,
    filesOnDisk,
  });
}
