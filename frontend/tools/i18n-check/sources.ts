// Reads the frontend sources for the i18n check: which translation keys they use (rule I18N-07) and what is
// wrong with their templates (rule I18N-08). Templates are parsed with the Angular compiler; TypeScript
// with the TypeScript compiler API. Forms recognised (see frontend/README.md):
//   template  'key' | t            and  'key' | t: { ... }
//   code      <x>.t('key', ...)    and  i18n.format('key', ...)   (a receiver whose name ends with "i18n")
import { readFileSync, readdirSync } from 'node:fs';
import { dirname, join, relative, sep } from 'node:path';
import {
  type AST,
  ASTWithSource,
  BindingPipe,
  Interpolation,
  LiteralPrimitive,
  TmplAstBoundAttribute,
  TmplAstBoundText,
  TmplAstElement,
  TmplAstRecursiveVisitor,
  TmplAstTemplate,
  TmplAstText,
  TmplAstTextAttribute,
  parseTemplate,
  tmplAstVisitAll,
} from '@angular/compiler';
import ts from 'typescript';

export interface KeyUse {
  readonly key: string;
  readonly where: string;
}

export interface DynamicUse {
  readonly where: string;
  readonly detail: string;
}

export interface TemplateIssue {
  readonly where: string;
  readonly message: string;
}

export interface SourceScan {
  readonly keys: readonly KeyUse[];
  /** A call of the translation API whose key is not a string literal. */
  readonly dynamic: readonly DynamicUse[];
  /** Template literals that start a key (`namespace.`) in the code-mapping service: the namespace of a dynamic key. */
  readonly dynamicHeads: readonly { readonly head: string; readonly where: string }[];
  readonly issues: readonly TemplateIssue[];
  /** Templates analysed, relative to the frontend folder. */
  readonly templates: readonly string[];
}

/** The attributes whose literal text must not contain a letter (I18N-08). */
const TEXT_ATTRIBUTES: ReadonlySet<string> = new Set([
  'aria-label',
  'aria-description',
  'aria-placeholder',
  'aria-roledescription',
  'aria-valuetext',
  'alt',
  'title',
  'placeholder',
  'label',
]);

const HTML_SINK_PROPERTIES: ReadonlySet<string> = new Set(['innerHTML', 'outerHTML']);
const HAS_LETTER = /\p{L}/u;
const SKIPPED_PROPERTIES: ReadonlySet<string> = new Set([
  'sourceSpan',
  'span',
  'nameSpan',
  'keySpan',
  'valueSpan',
  'startSourceSpan',
  'endSourceSpan',
  'i18n',
]);

interface Collected {
  keys: KeyUse[];
  dynamic: DynamicUse[];
  issues: TemplateIssue[];
}

/** The expression of a binding: the compiler wraps it with its source text. */
const astOf = (value: AST): AST => (value instanceof ASTWithSource ? value.ast : value);

class TemplateAnalyzer extends TmplAstRecursiveVisitor {
  private readonly where: string;
  private readonly out: Collected;

  constructor(where: string, out: Collected) {
    super();
    this.where = where;
    this.out = out;
  }

  override visitText(text: TmplAstText): void {
    if (HAS_LETTER.test(text.value))
      this.issue(`text node with a letter: "${text.value.trim().slice(0, 40)}"`);
  }

  override visitBoundText(text: TmplAstBoundText): void {
    const ast = astOf(text.value);
    if (ast instanceof Interpolation && ast.strings.some((part) => HAS_LETTER.test(part))) {
      this.issue(`text next to an interpolation: "${ast.strings.join('{}').trim().slice(0, 40)}"`);
    }
  }

  override visitElement(element: TmplAstElement): void {
    this.attributes(element.attributes, element.inputs);
    super.visitElement(element);
  }

  override visitTemplate(template: TmplAstTemplate): void {
    // A structural directive (`*ngIf`) hoists the attributes of its element onto the template; the element
    // itself is visited below, so only an explicit <ng-template> has attributes of its own.
    if (template.tagName === 'ng-template') this.attributes(template.attributes, template.inputs);
    super.visitTemplate(template);
  }

  private attributes(texts: TmplAstTextAttribute[], bound: TmplAstBoundAttribute[]): void {
    for (const attribute of texts) {
      if (TEXT_ATTRIBUTES.has(attribute.name) && HAS_LETTER.test(attribute.value)) {
        this.issue(`literal ${attribute.name}="${attribute.value}"`);
      }
    }
    for (const input of bound) {
      if (HTML_SINK_PROPERTIES.has(input.name)) this.issue(`[${input.name}] binding`);
      const expression = astOf(input.value);
      if (
        TEXT_ATTRIBUTES.has(input.name) &&
        expression instanceof LiteralPrimitive &&
        typeof expression.value === 'string' &&
        HAS_LETTER.test(expression.value)
      ) {
        this.issue(`literal text bound to ${input.name}: "${expression.value}"`);
      }
    }
  }

  private issue(message: string): void {
    this.out.issues.push({ where: this.where, message });
  }
}

/** Every `| t` pipe in the parsed template, wherever it is (interpolations, bindings, blocks). */
function collectPipes(root: unknown, found: BindingPipe[], seen = new WeakSet<object>()): void {
  if (typeof root !== 'object' || root === null || seen.has(root)) return;
  seen.add(root);
  if (root instanceof BindingPipe) found.push(root);
  for (const [name, child] of Object.entries(root)) {
    if (!SKIPPED_PROPERTIES.has(name)) collectPipes(child, found, seen);
  }
}

function analyzeTemplate(source: string, where: string, out: Collected): void {
  const parsed = parseTemplate(source, where, { preserveWhitespaces: true });
  for (const error of parsed.errors ?? [])
    out.issues.push({ where, message: `template does not parse: ${error.msg}` });
  tmplAstVisitAll(new TemplateAnalyzer(where, out), parsed.nodes);
  const pipes: BindingPipe[] = [];
  collectPipes(parsed.nodes, pipes);
  for (const pipe of pipes) {
    if (pipe.name !== 't') continue;
    if (pipe.exp instanceof LiteralPrimitive && typeof pipe.exp.value === 'string') {
      out.keys.push({ key: pipe.exp.value, where });
    } else {
      out.dynamic.push({
        where,
        detail: 'the "t" pipe is applied to an expression, not to a string literal',
      });
    }
  }
}

function templateOf(decorator: ts.Decorator): { inline?: string; url?: string } {
  const call = decorator.expression;
  if (
    !ts.isCallExpression(call) ||
    !ts.isIdentifier(call.expression) ||
    call.expression.text !== 'Component'
  )
    return {};
  const argument = call.arguments[0];
  if (!argument || !ts.isObjectLiteralExpression(argument)) return {};
  const result: { inline?: string; url?: string } = {};
  for (const property of argument.properties) {
    if (!ts.isPropertyAssignment(property) || !ts.isIdentifier(property.name)) continue;
    const initializer = property.initializer;
    if (!ts.isStringLiteralLike(initializer)) continue;
    if (property.name.text === 'template') result.inline = initializer.text;
    if (property.name.text === 'templateUrl') result.url = initializer.text;
  }
  return result;
}

/** A template literal that starts a translation key: `<namespace>.` followed by the variable part. */
const KEY_HEAD = /^[a-z][a-z0-9_]*\./;
/**
 * The one call outside the code-mapping service that may pass a key it was given: `TranslatePipe.transform`
 * forwards the key its template supplied, and the template is checked for a string literal (I18N-08).
 */
const PASS_THROUGH = {
  file: 'src/app/i18n/translate.pipe.ts',
  className: 'TranslatePipe',
  method: 'transform',
} as const;

function isPassThroughCall(node: ts.Node, file: string): boolean {
  if (file !== PASS_THROUGH.file) return false;
  for (
    let current: ts.Node | undefined = node.parent;
    current !== undefined;
    current = current.parent
  ) {
    if (ts.isMethodDeclaration(current)) {
      return (
        ts.isIdentifier(current.name) &&
        current.name.text === PASS_THROUGH.method &&
        ts.isClassDeclaration(current.parent) &&
        current.parent.name?.text === PASS_THROUGH.className
      );
    }
  }
  return false;
}

function scanTypeScript(
  file: string,
  frontendRoot: string,
  codeMappingFile: string,
  out: Collected & { heads: { head: string; where: string }[]; templates: string[] },
): void {
  const text = readFileSync(file, 'utf8');
  const source = ts.createSourceFile(file, text, ts.ScriptTarget.ES2022, true);
  const name = relative(frontendRoot, file).split(sep).join('/');
  const at = (node: ts.Node): string =>
    `${name}:${source.getLineAndCharacterOfPosition(node.getStart()).line + 1}`;

  const visit = (node: ts.Node): void => {
    if (ts.isCallExpression(node) && ts.isPropertyAccessExpression(node.expression)) {
      const method = node.expression.name.text;
      const receiver = node.expression.expression.getText(source);
      if (method === 't' || (method === 'format' && /(^|\.)i18n$/.test(receiver))) {
        const first = node.arguments[0];
        if (first && ts.isStringLiteralLike(first))
          out.keys.push({ key: first.text, where: at(node) });
        else if (name !== codeMappingFile && !isPassThroughCall(node, name)) {
          out.dynamic.push({
            where: at(node),
            detail: `${receiver}.${method}() is called with a key that is not a string literal`,
          });
        }
      }
    }
    if (
      name === codeMappingFile &&
      ts.isTemplateExpression(node) &&
      KEY_HEAD.test(node.head.text)
    ) {
      out.heads.push({ head: node.head.text, where: at(node) });
    }
    if (ts.isClassDeclaration(node)) {
      for (const decorator of ts.getDecorators(node) ?? []) {
        const { inline, url } = templateOf(decorator);
        if (inline !== undefined) {
          analyzeTemplate(inline, `${at(decorator)} (inline template)`, out);
          out.templates.push(`${name} (inline)`);
        }
        if (url !== undefined) {
          const templateFile = join(dirname(file), url);
          const templateName = relative(frontendRoot, templateFile).split(sep).join('/');
          analyzeTemplate(readFileSync(templateFile, 'utf8'), templateName, out);
          out.templates.push(templateName);
        }
      }
    }
    ts.forEachChild(node, visit);
  };
  visit(source);
}

function listFiles(directory: string): string[] {
  return readdirSync(directory, { recursive: true, withFileTypes: true })
    .filter((entry) => entry.isFile())
    .map((entry) => join(entry.parentPath, entry.name));
}

/** Scans `<frontendRoot>/src`: tests, test helpers and generated code are not part of the product. */
export function scanSources(
  frontendRoot: string,
  codeMappingFile = 'src/app/i18n/code-messages.ts',
): SourceScan {
  const out = {
    keys: [] as KeyUse[],
    dynamic: [] as DynamicUse[],
    issues: [] as TemplateIssue[],
    heads: [] as { head: string; where: string }[],
    templates: [] as string[],
  };
  const isProduct = (file: string): boolean => {
    const path = relative(frontendRoot, file).split(sep).join('/');
    return (
      path.endsWith('.ts') &&
      !path.endsWith('.spec.ts') &&
      !path.endsWith('.d.ts') &&
      !path.startsWith('src/testing/') &&
      !path.includes('/generated/')
    );
  };
  for (const file of listFiles(join(frontendRoot, 'src')).filter(isProduct).sort()) {
    scanTypeScript(file, frontendRoot, codeMappingFile, out);
  }
  return {
    keys: out.keys,
    dynamic: out.dynamic,
    dynamicHeads: out.heads,
    issues: out.issues,
    templates: out.templates,
  };
}
