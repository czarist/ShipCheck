import {
  type MessageFormatElement,
  isArgumentElement,
  isDateElement,
  isLiteralElement,
  isNumberElement,
  isPluralElement,
  isPoundElement,
  isSelectElement,
  isTimeElement,
  parse,
} from '@formatjs/icu-messageformat-parser';

/** A message argument: text, a number, or a date (docs/i18n.md, "From API params to arguments"). */
export type MessageArg = string | number | Date;
export type MessageArgs = Readonly<Record<string, MessageArg>>;

export type MessageAst = readonly MessageFormatElement[];

/** A message uses an argument that the caller did not supply. */
export class MissingArgumentError extends Error {
  readonly argument: string;
  readonly source: string;

  constructor(argument: string, source: string) {
    super(`Missing message argument "${argument}" for: ${source}`);
    this.name = 'MissingArgumentError';
    this.argument = argument;
    this.source = source;
  }
}

/** Parses a message in the ICU subset of docs/i18n.md. Tags are literal text; `other` is required. */
export function parseMessage(source: string): MessageAst {
  return parse(source, { ignoreTag: true, requiresOtherClause: true, shouldParseSkeletons: false });
}

const DATE_STYLES = new Set(['short', 'medium', 'long']);

// Intl objects are costly to build; one per tag and kind.
const formatterCache = new Map<
  string,
  Intl.NumberFormat | Intl.PluralRules | Intl.DateTimeFormat
>();

function cached<T extends Intl.NumberFormat | Intl.PluralRules | Intl.DateTimeFormat>(
  key: string,
  create: () => T,
): T {
  let value = formatterCache.get(key);
  if (value === undefined) {
    value = create();
    formatterCache.set(key, value);
  }
  return value as T;
}

export const numberFormat = (tag: string): Intl.NumberFormat =>
  cached(`n:${tag}`, () => new Intl.NumberFormat(tag));

const pluralRules = (tag: string): Intl.PluralRules =>
  cached(`p:${tag}`, () => new Intl.PluralRules(tag));

const dateFormat = (tag: string, kind: 'date' | 'time', style: string): Intl.DateTimeFormat =>
  cached(
    `${kind}:${tag}:${style}`,
    () =>
      new Intl.DateTimeFormat(
        tag,
        kind === 'date'
          ? { dateStyle: style as 'short' | 'medium' | 'long' }
          : { timeStyle: style as 'short' | 'medium' | 'long' },
      ),
  );

function plain(value: MessageArg, tag: string): string {
  if (typeof value === 'number') return numberFormat(tag).format(value);
  if (value instanceof Date) return dateFormat(tag, 'date', 'medium').format(value);
  return value;
}

/**
 * Formats a parsed message for a locale tag with `Intl`. Throws `MissingArgumentError` when an
 * argument has no value; the caller decides between failing (development, tests) and a fallback text.
 */
export function formatMessage(
  ast: MessageAst,
  args: MessageArgs,
  tag: string,
  source = '',
  poundValue?: number,
): string {
  const need = (name: string): MessageArg => {
    const value = args[name];
    if (value === undefined) throw new MissingArgumentError(name, source);
    return value;
  };
  let out = '';
  for (const element of ast) {
    if (isLiteralElement(element)) {
      out += element.value;
    } else if (isArgumentElement(element)) {
      out += plain(need(element.value), tag);
    } else if (isNumberElement(element)) {
      out += numberFormat(tag).format(Number(need(element.value)));
    } else if (isDateElement(element) || isTimeElement(element)) {
      const kind = isDateElement(element) ? 'date' : 'time';
      const style =
        typeof element.style === 'string' && DATE_STYLES.has(element.style)
          ? element.style
          : 'medium';
      const raw = need(element.value);
      out += dateFormat(tag, kind, style).format(raw instanceof Date ? raw : new Date(raw));
    } else if (isSelectElement(element)) {
      const key = String(need(element.value));
      const option = element.options[key] ?? element.options['other'];
      out += formatMessage(option?.value ?? [], args, tag, source, poundValue);
    } else if (isPluralElement(element)) {
      const value = Number(need(element.value));
      const count = value - element.offset;
      const option =
        element.options[`=${value}`] ??
        element.options[pluralRules(tag).select(count)] ??
        element.options['other'];
      out += formatMessage(option?.value ?? [], args, tag, source, count);
    } else if (isPoundElement(element)) {
      out += numberFormat(tag).format(poundValue ?? 0);
    }
    // Markup tags never reach here: the parser reads them as literal text (`ignoreTag`).
  }
  return out;
}
