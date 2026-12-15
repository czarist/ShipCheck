import { DOCUMENT } from '@angular/common';
import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core';
import { ApiClient } from '../api/api-client';
import { type ApiFailure, violationsOf } from '../api/api-result';
import type { Module, Settings, SettingsUpdate } from '../api/models';
import { Announcer } from '../core/announcer';
import { whenBackendReady } from '../desktop/backend-ready';
import { neutralize } from '../i18n/bidi';
import { CodeMessages } from '../i18n/code-messages';
import { EnumLabels } from '../i18n/enum-labels';
import { I18nService } from '../i18n/i18n.service';
import { LanguagePicker } from '../i18n/language-picker';
import { TranslatePipe } from '../i18n/translate.pipe';
import { FailureAlert } from '../shared/failure-alert';
import type { Loadable } from '../shared/loadable';

/** The fields of the form, by the JSON Pointer of the violation that belongs to each (docs/api.md, "Settings"). */
const FIELD_IDS: Readonly<Record<string, string>> = {
  '/ai/enabled': 'ai-enabled',
  '/ai/baseUrl': 'ai-base-url',
  '/ai/model': 'ai-model',
  '/ai/apiKey': 'ai-api-key',
};

/** What the form holds, as text; `''` is "not set" (it is sent as `null`, never as an empty string). */
interface Form {
  readonly enabled: boolean;
  readonly baseUrl: string;
  readonly model: string;
}

const formOf = (settings: Settings): Form => ({
  enabled: settings.ai.enabled,
  baseUrl: settings.ai.baseUrl ?? '',
  model: settings.ai.model ?? '',
});

/**
 * The settings of docs/api.md: the optional AI (address, model, write-only key), the language and, read only,
 * the analyzer modules. The key is never shown: the form knows only whether one is stored (`apiKeyConfigured`),
 * and sends one only when the user types it or asks for it to be removed. A changed address removes the stored
 * key (the backend does it; the form says so before the save). Only what changed is sent.
 */
@Component({
  selector: 'app-settings-page',
  imports: [FailureAlert, LanguagePicker, TranslatePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './settings-page.html',
})
export class SettingsPage {
  private readonly api = inject(ApiClient);
  private readonly codes = inject(CodeMessages);
  private readonly i18n = inject(I18nService);
  private readonly announcer = inject(Announcer);
  private readonly document = inject(DOCUMENT);

  protected readonly labels = inject(EnumLabels);
  protected readonly neutral = neutralize;

  protected readonly settings = signal<Loadable<Settings>>({ kind: 'loading' });
  protected readonly modules = signal<Loadable<readonly Module[]>>({ kind: 'loading' });

  protected readonly enabled = signal(false);
  protected readonly baseUrl = signal('');
  protected readonly model = signal('');
  protected readonly apiKey = signal('');
  protected readonly removeKey = signal(false);

  protected readonly saving = signal(false);
  protected readonly saved = signal(false);
  protected readonly failure = signal<ApiFailure | null>(null);
  protected readonly problems = computed(() => {
    const failure = this.failure();
    const texts = new Map<string, string>();
    if (failure === null) return texts;
    for (const violation of violationsOf(failure)) {
      if (!texts.has(violation.field))
        texts.set(violation.field, this.codes.violationText(violation.code, violation.params));
    }
    return texts;
  });
  /** The fields that show their own violation: the alert lists only the violations of no field of the form. */
  protected readonly placedFields = Object.keys(FIELD_IDS);

  /** The settings the form started from, or `null` while they are not loaded. */
  private readonly loaded = computed(() => {
    const state = this.settings();
    return state.kind === 'ready' ? state.data : null;
  });

  /** What would be sent: only the members that differ from the stored settings; `null` when nothing does. */
  private readonly patch = computed((): SettingsUpdate | null => {
    const loaded = this.loaded();
    if (loaded === null) return null;
    const ai: NonNullable<SettingsUpdate['ai']> = {};
    if (this.enabled() !== loaded.ai.enabled) ai.enabled = this.enabled();
    const baseUrl = this.baseUrl().trim();
    if (baseUrl !== (loaded.ai.baseUrl ?? '')) ai.baseUrl = baseUrl === '' ? null : baseUrl;
    const model = this.model().trim();
    if (model !== (loaded.ai.model ?? '')) ai.model = model === '' ? null : model;
    const key = this.apiKey().trim();
    if (key !== '') ai.apiKey = key;
    else if (this.removeKey() && loaded.ai.apiKeyConfigured) ai.apiKey = null;
    return Object.keys(ai).length === 0 ? null : { ai };
  });
  protected readonly dirty = computed(() => this.patch() !== null);

  /** The address changed while a key is stored and none is typed: the backend removes the stored key. */
  protected readonly keyWillBeRemoved = computed(() => {
    const loaded = this.loaded();
    if (loaded === null || !loaded.ai.apiKeyConfigured || this.apiKey().trim() !== '') return false;
    return this.baseUrl().trim() !== (loaded.ai.baseUrl ?? '');
  });

  private latestSettings = 0;

  constructor() {
    whenBackendReady(() => void this.loadSettings(), {
      forget: () => {
        this.latestSettings += 1;
        this.settings.set({ kind: 'loading' });
      },
    });
    whenBackendReady(() => void this.loadModules());
  }

  protected reloadSettings(): void {
    this.settings.set({ kind: 'loading' });
    void this.loadSettings();
  }

  protected reloadModules(): void {
    this.modules.set({ kind: 'loading' });
    void this.loadModules();
  }

  protected onEnabled(event: Event): void {
    this.touch();
    this.enabled.set((event.target as HTMLInputElement).checked);
  }

  protected onBaseUrl(event: Event): void {
    this.touch();
    this.baseUrl.set((event.target as HTMLInputElement).value);
  }

  protected onModel(event: Event): void {
    this.touch();
    this.model.set((event.target as HTMLInputElement).value);
  }

  protected onApiKey(event: Event): void {
    this.touch();
    this.apiKey.set((event.target as HTMLInputElement).value);
  }

  protected onRemoveKey(event: Event): void {
    this.touch();
    this.removeKey.set((event.target as HTMLInputElement).checked);
  }

  protected async save(event: Event): Promise<void> {
    event.preventDefault();
    const patch = this.patch();
    if (patch === null || this.saving()) return;
    this.saving.set(true);
    this.saved.set(false);
    this.failure.set(null);
    const result = await this.api.updateSettings(patch);
    this.saving.set(false);
    if (result.ok) {
      this.settings.set({ kind: 'ready', data: result.data });
      this.fill(result.data);
      this.saved.set(true);
      this.announcer.announce(this.i18n.t('settings.saved'));
      return;
    }
    this.failure.set(result.failure);
    this.focusFirstProblem(result.failure);
  }

  /** Any edit hides the "saved" note. */
  private touch(): void {
    this.saved.set(false);
  }

  private fill(settings: Settings): void {
    const form = formOf(settings);
    this.enabled.set(form.enabled);
    this.baseUrl.set(form.baseUrl);
    this.model.set(form.model);
    this.apiKey.set('');
    this.removeKey.set(false);
  }

  private focusFirstProblem(failure: ApiFailure): void {
    const first = violationsOf(failure).find((violation) => violation.field in FIELD_IDS);
    if (first === undefined) return;
    this.document.getElementById(FIELD_IDS[first.field] ?? '')?.focus();
  }

  private async loadSettings(): Promise<void> {
    const call = (this.latestSettings += 1);
    const result = await this.api.getSettings();
    if (call !== this.latestSettings) return;
    if (!result.ok) {
      this.settings.set({ kind: 'failed', failure: result.failure });
      return;
    }
    this.settings.set({ kind: 'ready', data: result.data });
    this.fill(result.data);
  }

  private async loadModules(): Promise<void> {
    const result = await this.api.listModules();
    this.modules.set(
      result.ok
        ? { kind: 'ready', data: result.data.items }
        : { kind: 'failed', failure: result.failure },
    );
  }
}
