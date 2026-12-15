import { DATE_TIME_PARAMS } from '../api/generated/api-meta';
import { isolate } from './bidi';
import type { MessageArg, MessageArgs } from './message';
import { numberFormat } from './message';

/**
 * `apiKey` gives `api_key`, `baseUrl` gives `base_url`: an underscore between a lowercase letter or
 * digit and an uppercase letter, then lower case (docs/i18n.md, "From API params to arguments").
 */
export function toSegment(name: string): string {
  return name.replace(/([a-z0-9])([A-Z])/g, '$1_$2').toLowerCase();
}

export interface ArgsContext {
  readonly tag: string;
  /**
   * The label of an enum-typed value (the text of `values.<param>.<value>`, both as segments), or `undefined` when
   * there is none. The code-mapping service owns the keys, so this file never builds one.
   */
  readonly label: (param: string, value: string) => string | undefined;
  /** Param names whose string value is a date-time; defaults to the ones of the YAML. */
  readonly dateParams?: readonly string[];
  /**
   * The strings that are not labels come from an analyzed file (the params of a finding): each is put in a
   * bidirectional isolate, so a control character inside it cannot reorder the sentence around it.
   */
  readonly isolateStrings?: boolean;
}

const LABELLED_VALUE = /^[A-Za-z][A-Za-z0-9_]*$/;

function scalar(name: string, value: unknown, ctx: ArgsContext): MessageArg | undefined {
  if (typeof value === 'number') return value;
  if (typeof value === 'boolean') return String(value);
  if (typeof value !== 'string') return undefined;
  if ((ctx.dateParams ?? DATE_TIME_PARAMS).includes(name)) {
    const date = new Date(value);
    if (!Number.isNaN(date.getTime())) return date;
  }
  if (LABELLED_VALUE.test(value)) {
    const label = ctx.label(toSegment(name), toSegment(value));
    if (label !== undefined) return label;
  }
  return ctx.isolateStrings ? isolate(value) : value;
}

/**
 * Turns the `params` of an error, violation or finding into message arguments:
 * strings (or the label of an enum value), numbers, `"true"`/`"false"`, dates, lists joined with
 * `Intl.ListFormat` plus `<name>Count`. Objects, `null` and arrays of objects are not values;
 * an array of objects only gives `<name>Count`. Values are data: never parsed as message syntax.
 */
export function toMessageArgs(
  params: Readonly<Record<string, unknown>>,
  ctx: ArgsContext,
): MessageArgs {
  const args: Record<string, MessageArg> = {};
  for (const [name, value] of Object.entries(params)) {
    if (Array.isArray(value)) {
      args[`${name}Count`] = value.length;
      const items = value.map((item) => scalar(name, item, ctx));
      if (items.length > 0 && items.every((item) => item !== undefined)) {
        const texts = (items as MessageArg[]).map((item) =>
          typeof item === 'number'
            ? numberFormat(ctx.tag).format(item)
            : item instanceof Date
              ? item.toISOString()
              : item,
        );
        args[name] = new Intl.ListFormat(ctx.tag, { type: 'conjunction', style: 'long' }).format(
          texts,
        );
      }
      continue;
    }
    const converted = scalar(name, value, ctx);
    if (converted !== undefined) args[name] = converted;
  }
  return args;
}
