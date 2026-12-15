import { ChangeDetectionStrategy, Component, computed, inject } from '@angular/core';
import { CodeMessages } from './code-messages';
import { I18nService } from './i18n.service';
import { LanguageService } from './language.service';
import { TranslatePipe } from './translate.pipe';

/** Lists the languages of `locales/index.json` by autonym; a pick switches at runtime without a reload. */
@Component({
  selector: 'app-language-picker',
  imports: [TranslatePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './language-picker.html',
})
export class LanguagePicker {
  protected readonly i18n = inject(I18nService);
  private readonly languages = inject(LanguageService);
  private readonly codes = inject(CodeMessages);

  /** The failure of the last change, translated from its code in the language that is active now. */
  protected readonly failureText = computed(() => {
    const failure = this.languages.failure();
    if (failure === null) return null;
    if (failure.kind === 'api') return this.codes.failureText(failure.failure);
    const name =
      this.i18n.locales().find((entry) => entry.tag === failure.tag)?.name ?? failure.tag;
    return this.codes.localeLoadFailedText(name);
  });

  protected async choose(event: Event): Promise<void> {
    const select = event.target as HTMLSelectElement;
    await this.languages.pick(select.value);
    // A pick that failed reverts (or never applied): the bindings did not change, so put the control back
    // on the language that is really active.
    select.value = this.i18n.active();
  }
}
