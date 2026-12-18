import { Injectable, inject } from '@angular/core';
import {
  type ApiFailure,
  type ClientErrorCode,
  type Violation,
  violationsOf,
} from '../api/api-result';
import { STRICT_I18N } from '../core/tokens';
import { I18nService } from './i18n.service';
import { type MessageArgs, MissingArgumentError } from './message';
import { toMessageArgs } from './message-args';

export interface TitledText {
  readonly title: string;
  readonly description: string;
}

export interface FindingText extends TitledText {
  readonly remediation?: string;
}

type Params = Readonly<Record<string, unknown>>;

/** `a.b` or `a.b.c`, lowercase snake case: the only codes that may become a key (docs/i18n.md, "API codes to keys"). */
const CODE_PATTERN = /^[a-z][a-z0-9_]*(\.[a-z][a-z0-9_]*){1,2}$/;
const BACKEND_CODE_PATTERN = /^backend\.([a-z][a-z0-9_]*)$/;

type CodeKind = 'error' | 'violation' | 'finding' | 'backend';

/**
 * Turns codes and params into text (docs/i18n.md, "API codes to keys"). This is the only place that
 * builds keys dynamically (checked by I18N-07): `errors.<code>`, `violations.<code>`,
 * `findings.<code>.<part>`, `<backend code>.<part>`, `values.<param>.<value>`. A code with no key
 * shows the `fallback` text with the raw code and logs one English warning. A message whose argument
 * has no value throws in strict builds (development, tests) and shows the fallback text in production.
 */
@Injectable({ providedIn: 'root' })
export class CodeMessages {
  private readonly i18n = inject(I18nService);
  private readonly strict = inject(STRICT_I18N);
  private readonly warned = new Set<string>();

  errorText(code: string, params: Params = {}): string {
    const key = `errors.${code}`;
    if (!CODE_PATTERN.test(code) || !this.i18n.has(key)) {
      this.warnUnknown('error', code);
      return this.i18n.format('fallback.error', { code });
    }
    return this.attempt(
      () => this.i18n.format(key, this.args(params)),
      () => this.i18n.format('fallback.error', { code }),
    );
  }

  violationText(code: string, params: Params = {}): string {
    const key = `violations.${code}`;
    if (!CODE_PATTERN.test(code) || !this.i18n.has(key)) {
      this.warnUnknown('violation', code);
      return this.i18n.format('fallback.violation', { code });
    }
    return this.attempt(
      () => this.i18n.format(key, this.args(params)),
      () => this.i18n.format('fallback.violation', { code }),
    );
  }

  findingText(code: string, params: Params = {}): FindingText {
    const base = `findings.${code}`;
    const fallback = (): FindingText => ({
      title: this.i18n.format('fallback.finding.title', { code }),
      description: this.i18n.format('fallback.finding.description', { code }),
    });
    if (
      !CODE_PATTERN.test(code) ||
      !this.i18n.has(`${base}.title`) ||
      !this.i18n.has(`${base}.description`)
    ) {
      this.warnUnknown('finding', code);
      return fallback();
    }
    return this.attempt((): FindingText => {
      // The string params of a finding come from the analyzed input: isolated in the sentence (docs/api.md).
      const args = this.args(this.readable(code, params), true);
      const text: FindingText = {
        title: this.i18n.format(`${base}.title`, args),
        description: this.i18n.format(`${base}.description`, args),
      };
      return this.i18n.has(`${base}.remediation`)
        ? { ...text, remediation: this.i18n.format(`${base}.remediation`, args) }
        : text;
    }, fallback);
  }

  /** Backend status of the desktop (docs/desktop.md section 3): `backend.<name>.title` and `.description`. */
  backendText(code: string, params: Params = {}): TitledText {
    const fallback = (): TitledText => ({
      title: this.i18n.format('fallback.backend.title', { code }),
      description: this.i18n.format('fallback.backend.description', { code }),
    });
    const name = BACKEND_CODE_PATTERN.exec(code)?.[1];
    if (
      name === undefined ||
      !this.i18n.has(`backend.${name}.title`) ||
      !this.i18n.has(`backend.${name}.description`)
    ) {
      this.warnUnknown('backend', code);
      return fallback();
    }
    return this.attempt((): TitledText => {
      const args = this.args(params);
      return {
        title: this.i18n.format(`backend.${name}.title`, args),
        description: this.i18n.format(`backend.${name}.description`, args),
      };
    }, fallback);
  }

  /** Text of a failure of the client itself; the keys are literal so that the check can see them. */
  clientErrorText(code: ClientErrorCode): string {
    switch (code) {
      case 'no_response':
        return this.i18n.t('client_errors.no_response');
      case 'timeout':
        return this.i18n.t('client_errors.timeout');
      case 'unreadable_response':
        return this.i18n.t('client_errors.unreadable_response');
    }
  }

  /** The preload API of the desktop has a version this build does not understand (it is refused, never used). */
  desktopIncompatibleText(): TitledText {
    return {
      title: this.i18n.t('client_errors.desktop_incompatible.title'),
      description: this.i18n.t('client_errors.desktop_incompatible.description'),
    };
  }

  /** A rejected system chooser (`docs/desktop.md` 4.1, 8.5): the keys are literal so that the check can see them. */
  desktopPickText(
    code: 'desktop.busy' | 'desktop.not_applicable' | 'desktop.dialog_failed',
  ): string {
    switch (code) {
      case 'desktop.busy':
        return this.i18n.t('client_errors.desktop_busy');
      case 'desktop.not_applicable':
        return this.i18n.t('client_errors.desktop_not_applicable');
      case 'desktop.dialog_failed':
        return this.i18n.t('client_errors.desktop_dialog_failed');
    }
  }

  localeLoadFailedText(name: string): string {
    return this.i18n.t('client_errors.locale_load_failed', { name });
  }

  /** The main text of any failed call. */
  failureText(failure: ApiFailure): string {
    return failure.source === 'client'
      ? this.clientErrorText(failure.code)
      : this.errorText(failure.code, failure.params);
  }

  /** The violations of a `validation.failed` failure with their text; the JSON Pointer is for placing it, never for display. */
  violationTexts(
    failure: ApiFailure,
  ): readonly { readonly field: string; readonly text: string }[] {
    return violationsOf(failure).map((violation: Violation) => ({
      field: violation.field,
      text: this.violationText(violation.code, violation.params),
    }));
  }

  private attempt<T>(build: () => T, fallback: () => T): T {
    try {
      return build();
    } catch (error) {
      if (this.strict || !(error instanceof MissingArgumentError)) throw error;
      console.warn(`i18n: ${error.message}`);
      return fallback();
    }
  }

  /**
   * The params of a finding as the sentence needs them: the one position that is empty by definition (the JSON
   * Pointer `""` is the whole document) gets words, so the sentence never ends in "Position: ".
   */
  private readable(code: string, params: Params): Params {
    if (code === 'build_integrity.manifest_invalid' && params['manifestPointer'] === '')
      return { ...params, manifestPointer: this.i18n.t('integrity.pointer_root') };
    // The API sends "" for the whole recording and for an unreadable one (docs/api.md 0.4.0).
    if (code === 'input_sequence.sequence_invalid' && params['sequencePointer'] === '')
      return { ...params, sequencePointer: this.i18n.t('input_sequence.pointer_root') };
    // The same for a capture of the Performance Budget module (docs/api.md 0.5.0).
    if (code === 'performance_budget.capture_invalid' && params['capturePointer'] === '')
      return { ...params, capturePointer: this.i18n.t('performance_budget.pointer_root') };
    // And for a log of the Audio Cues module (docs/api.md 0.6.0).
    if (code === 'audio_cues.log_invalid' && params['logPointer'] === '')
      return { ...params, logPointer: this.i18n.t('audio_cues.pointer_root') };
    // And for an export of the UI Contrast module (docs/api.md 0.7.0).
    if (code === 'ui_contrast.export_invalid' && params['exportPointer'] === '')
      return { ...params, exportPointer: this.i18n.t('ui_contrast.pointer_root') };
    // A ratio of UI Contrast is an integer in hundredths (docs/api.md 0.7.0): the message shows it divided by 100
    // (447 reads 4.47), under the same argument name, so the text is the one the contract declares.
    if (code.startsWith('ui_contrast.')) {
      const shown: Record<string, unknown> = { ...params };
      for (const [name, value] of Object.entries(params))
        if (name.endsWith('Hundredths') && typeof value === 'number') shown[name] = value / 100;
      return shown as Params;
    }
    // And for an export of the Layout Stress module (docs/api.md 0.8.0).
    if (code === 'layout_stress.export_invalid' && params['layoutPointer'] === '')
      return { ...params, layoutPointer: this.i18n.t('layout_stress.pointer_root') };
    // A time of Session Stability is an integer in milliseconds (docs/api.md 0.9.0), but a session lasts minutes: the
    // message shows minutes, so every param ending in `Ms` is divided by 60000 under the same argument name (3300000
    // reads 55), rounded to two decimals; the text says "minutes".
    if (code.startsWith('session_stability.')) {
      const shown: Record<string, unknown> = { ...params };
      if (code === 'session_stability.log_invalid' && params['sessionPointer'] === '')
        shown['sessionPointer'] = this.i18n.t('session_stability.pointer_root');
      for (const [name, value] of Object.entries(params))
        if (name.endsWith('Ms') && typeof value === 'number')
          shown[name] = Math.round(value / 600) / 100;
      return shown as Params;
    }
    // A part of Layout Stress is an integer in permille (docs/api.md 0.8.0): the message shows a percentage with one
    // decimal, so the value is divided by 10 under the same argument name (125 reads 12.5, then "%" in the text).
    if (code.startsWith('layout_stress.')) {
      const shown: Record<string, unknown> = { ...params };
      for (const [name, value] of Object.entries(params))
        if (name.endsWith('Permille') && typeof value === 'number') shown[name] = value / 10;
      return shown as Params;
    }
    return params;
  }

  private args(params: Params, isolateStrings = false): MessageArgs {
    // A label may use the other params of the same object: the byte limit says its own number
    // (`values.limited_by.bytes`), the time limit has none, and the sentence does not print a number that
    // does not apply.
    const siblings = toMessageArgs(params, {
      tag: this.i18n.active(),
      isolateStrings,
      label: () => undefined,
    });
    return toMessageArgs(params, {
      tag: this.i18n.active(),
      isolateStrings,
      label: (param, value) => {
        const key = `values.${param}.${value}`;
        return this.i18n.has(key) ? this.i18n.format(key, siblings) : undefined;
      },
    });
  }

  private warnUnknown(kind: CodeKind, code: string): void {
    const id = `${kind}:${code}`;
    if (this.warned.has(id)) return;
    this.warned.add(id);
    console.warn(`i18n: unknown ${kind} code "${code.slice(0, 80)}"; showing the fallback text`);
  }
}
