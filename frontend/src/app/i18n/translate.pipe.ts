import { Pipe, type PipeTransform, inject } from '@angular/core';
import { I18nService } from './i18n.service';
import type { MessageArgs } from './message';

/**
 * `{{ 'app.name' | t }}` and `{{ 'app.language.changed' | t: { name: x } }}`: the text of a literal key in the
 * active language. The key must be a string literal (rule I18N-07); the code mapping service builds the
 * keys of API codes. Impure on purpose: the result depends on the active-language signal, which the
 * template tracks when the pipe reads it.
 */
@Pipe({ name: 't', pure: false })
export class TranslatePipe implements PipeTransform {
  private readonly i18n = inject(I18nService);

  transform(key: string, args?: MessageArgs): string {
    return this.i18n.t(key, args);
  }
}
