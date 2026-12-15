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
}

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
    findingParams: paramsOf(doc, (name) => /^Finding(?!Code$)/.test(name)),
  };
}
