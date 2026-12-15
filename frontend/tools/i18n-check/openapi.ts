// What the i18n check reads from docs/api.openapi.yaml: the code catalogues and the params of errors,
// violations and findings (docs/i18n.md, "The i18n check").
import { parse } from 'yaml';

type Node = Record<string, unknown>;

export interface ParamInfo {
  readonly name: string;
  readonly type: string | undefined;
  /** Item type when `type` is `array`. */
  readonly itemType: string | undefined;
  /** Closed set of values (the schema's or its items' `enum`); `undefined` when the param is not enum-typed. */
  readonly enumValues: readonly string[] | undefined;
}

export interface OpenApiInfo {
  readonly errorCodes: readonly string[];
  readonly violationCodes: readonly string[];
  /** `undefined` until the backend publishes `FindingCode` (B3). */
  readonly findingCodes: readonly string[] | undefined;
  readonly errorParams: ReadonlyMap<string, ParamInfo>;
  readonly violationParams: ReadonlyMap<string, ParamInfo>;
  readonly findingParams: ReadonlyMap<string, ParamInfo>;
  /** Every top-level schema that is a closed set of strings, `schema name -> values` (rule I18N-11). */
  readonly enums: ReadonlyMap<string, readonly string[]>;
  /**
   * The enum schemas that a `params` property of `Error`, `Violation` or a `Finding*` schema references: their
   * labels are the `values.*` keys of rule I18N-06, not resource labels (rule I18N-11 skips them).
   */
  readonly paramEnumSchemas: ReadonlySet<string>;
}

/** The schemas whose `params` are finding params: `Finding`, `FindingParams...`, not the `FindingCode` enum. */
const isFindingSchema = (name: string): boolean => /^Finding(?!Code$)/.test(name);

const isNode = (value: unknown): value is Node =>
  typeof value === 'object' && value !== null && !Array.isArray(value);

function deref(doc: Node, value: unknown): Node | undefined {
  let current = value;
  for (let depth = 0; depth < 10 && isNode(current); depth++) {
    const ref = current['$ref'];
    if (typeof ref !== 'string') return current;
    let target: unknown = doc;
    for (const part of ref.replace(/^#\//, '').split('/'))
      target = isNode(target) ? target[part] : undefined;
    current = target;
  }
  return isNode(current) ? current : undefined;
}

const typeOf = (schema: Node | undefined): string | undefined => {
  const type = schema?.['type'];
  return typeof type === 'string'
    ? type
    : Array.isArray(type)
      ? String(type.find((t) => t !== 'null'))
      : undefined;
};

const enumOf = (schema: Node | undefined): string[] | undefined =>
  Array.isArray(schema?.['enum']) ? (schema['enum'] as unknown[]).map(String) : undefined;

function paramsOf(doc: Node, schemaNames: (name: string) => boolean): Map<string, ParamInfo> {
  const result = new Map<string, ParamInfo>();
  const schemas = deref(doc, { $ref: '#/components/schemas' }) ?? {};
  for (const [schemaName, schema] of Object.entries(schemas)) {
    if (!schemaNames(schemaName) || !isNode(schema) || !isNode(schema['properties'])) continue;
    const params = deref(doc, schema['properties']['params']);
    if (!params || !isNode(params['properties'])) continue;
    for (const [name, raw] of Object.entries(params['properties'])) {
      const resolved = deref(doc, raw);
      const items = deref(doc, resolved?.['items']);
      const type = typeOf(resolved);
      result.set(name, {
        name,
        type,
        itemType: typeOf(items),
        enumValues: enumOf(resolved) ?? enumOf(items),
      });
    }
  }
  return result;
}

const REF_PREFIX = '#/components/schemas/';

const schemaNameOf = (value: unknown): string | undefined => {
  const ref = isNode(value) ? value['$ref'] : undefined;
  return typeof ref === 'string' && ref.startsWith(REF_PREFIX)
    ? ref.slice(REF_PREFIX.length)
    : undefined;
};

/**
 * Names of the top-level enum schemas that a `params` property of the given schemas references, directly or as
 * the items of an array: the values the params rule I18N-06 already requires labels for (`values.*`).
 */
function paramEnumSchemasOf(doc: Node, schemaNames: (name: string) => boolean): Set<string> {
  const result = new Set<string>();
  const schemas = deref(doc, { $ref: '#/components/schemas' }) ?? {};
  for (const [schemaName, schema] of Object.entries(schemas)) {
    if (!schemaNames(schemaName) || !isNode(schema) || !isNode(schema['properties'])) continue;
    const params = deref(doc, schema['properties']['params']);
    if (!params || !isNode(params['properties'])) continue;
    for (const raw of Object.values(params['properties'])) {
      const direct = schemaNameOf(raw);
      const items = isNode(raw) ? schemaNameOf(raw['items']) : undefined;
      for (const name of [direct, items])
        if (
          name !== undefined &&
          enumOf(deref(doc, { $ref: `${REF_PREFIX}${name}` })) !== undefined
        )
          result.add(name);
    }
  }
  return result;
}

function enumsOf(doc: Node): Map<string, string[]> {
  const result = new Map<string, string[]>();
  const schemas = deref(doc, { $ref: '#/components/schemas' }) ?? {};
  for (const [name, schema] of Object.entries(schemas)) {
    const values = isNode(schema) ? enumOf(schema) : undefined;
    if (values !== undefined) result.set(name, values);
  }
  return result;
}

export function readOpenApi(yamlText: string): OpenApiInfo {
  const doc = parse(yamlText) as Node;
  const catalogue = (name: string): string[] | undefined =>
    enumOf(deref(doc, { $ref: `#/components/schemas/${name}` }));
  return {
    errorCodes: catalogue('ErrorCode') ?? [],
    violationCodes: catalogue('ViolationCode') ?? [],
    findingCodes: catalogue('FindingCode'),
    errorParams: paramsOf(doc, (name) => name === 'Error'),
    violationParams: paramsOf(doc, (name) => name === 'Violation'),
    findingParams: paramsOf(doc, isFindingSchema),
    enums: enumsOf(doc),
    paramEnumSchemas: new Set([
      ...paramEnumSchemasOf(doc, (name) => name === 'Error'),
      ...paramEnumSchemasOf(doc, (name) => name === 'Violation'),
      ...paramEnumSchemasOf(doc, isFindingSchema),
    ]),
  };
}
