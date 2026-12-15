import type { ApiFailure } from '../api/api-result';

/** What a screen knows about data it asked the backend for. */
export type Loadable<T> =
  | { readonly kind: 'loading' }
  | { readonly kind: 'ready'; readonly data: T }
  | { readonly kind: 'failed'; readonly failure: ApiFailure };
