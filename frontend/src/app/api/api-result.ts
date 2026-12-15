/** Failures raised by the client itself: `client_errors.<code>` (docs/i18n.md). Never API codes. */
export type ClientErrorCode = 'no_response' | 'timeout' | 'unreadable_response';

/** A failed call: an error answered by the backend (code and params, never text), or a client failure. */
export type ApiFailure =
  | {
      readonly source: 'api';
      readonly status: number;
      /** Kept as a string: the backend may add codes in a minor version. */
      readonly code: string;
      readonly params: Readonly<Record<string, unknown>>;
    }
  | { readonly source: 'client'; readonly code: ClientErrorCode };

export type ApiResult<T> =
  | { readonly ok: true; readonly status: number; readonly data: T }
  | { readonly ok: false; readonly failure: ApiFailure };

/** One entry of `params.violations` of `validation.failed`. */
export interface Violation {
  /** JSON Pointer into the request body; never shown to the user. */
  readonly field: string;
  readonly code: string;
  readonly params: Readonly<Record<string, unknown>>;
}

const isRecord = (value: unknown): value is Record<string, unknown> =>
  typeof value === 'object' && value !== null && !Array.isArray(value);

/** Parses an error body (`{ code, params }`); unknown members are ignored. `undefined` when it is not one. */
export function parseErrorBody(status: number, body: unknown): ApiFailure | undefined {
  if (!isRecord(body) || typeof body['code'] !== 'string') return undefined;
  return {
    source: 'api',
    status,
    code: body['code'],
    params: isRecord(body['params']) ? body['params'] : {},
  };
}

/** The violations of a `validation.failed` failure (empty for any other failure). */
export function violationsOf(failure: ApiFailure): readonly Violation[] {
  if (failure.source !== 'api') return [];
  const list = failure.params['violations'];
  if (!Array.isArray(list)) return [];
  return list.flatMap((item: unknown): Violation[] =>
    isRecord(item) && typeof item['code'] === 'string' && typeof item['field'] === 'string'
      ? [
          {
            field: item['field'],
            code: item['code'],
            params: isRecord(item['params']) ? item['params'] : {},
          },
        ]
      : [],
  );
}
