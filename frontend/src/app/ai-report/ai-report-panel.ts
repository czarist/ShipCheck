import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  computed,
  inject,
  input,
  signal,
} from '@angular/core';
import { RouterLink } from '@angular/router';
import { ApiClient } from '../api/api-client';
import type { ApiFailure } from '../api/api-result';
import type { AiReport, AiReportPreview } from '../api/models';
import { Announcer } from '../core/announcer';
import { BackoffPoller } from '../core/backoff-poller';
import { PageFocus } from '../core/page-focus';
import { POLL_INTERVAL_MS } from '../core/tokens';
import { whenBackendReady } from '../desktop/backend-ready';
import { neutralize } from '../i18n/bidi';
import { EnumLabels } from '../i18n/enum-labels';
import { I18nService } from '../i18n/i18n.service';
import { TranslatePipe } from '../i18n/translate.pipe';
import { FailureAlert } from '../shared/failure-alert';
import type { Loadable } from '../shared/loadable';

type PreviewState =
  | { readonly kind: 'closed' }
  | { readonly kind: 'loading' }
  | { readonly kind: 'ready'; readonly data: AiReportPreview }
  | { readonly kind: 'failed'; readonly failure: ApiFailure };

/** The longest wait between two reads of a report that is still being written, in units of the poll interval. */
const MAX_WAIT_FACTOR = 8;
/** After this many poll intervals without an end the page stops asking and offers to ask again. */
const GIVE_UP_FACTOR = 300;
/** Consecutive failed reads of a report that is still being written that the page forgives (the job goes on). */
const FORGIVEN_READ_FAILURES = 2;

/** What the user would send: the same text, language and facts. */
function samePreview(a: AiReportPreview, b: AiReportPreview): boolean {
  return (
    a.instructionId === b.instructionId &&
    a.instruction === b.instruction &&
    a.systemMessage === b.systemMessage &&
    a.language === b.language &&
    a.truncated === b.truncated &&
    JSON.stringify(a.facts) === JSON.stringify(b.facts)
  );
}

type ReadOutcome = 'pending' | 'ended' | 'retry' | 'stale';

/**
 * The AI report of a module (docs/api.md 0.3.0, docs/manifest.md section 6): the user first previews exactly what
 * would be sent to their AI server (the English instruction and system message and the facts, all shown as
 * data), then confirms; the page asks for the report (202) and reads it again with a growing wait until it is
 * `ready` or `failed` (an `interrupted` report included). The text of a report is the answer of a remote
 * server: plain text only, never HTML, its line breaks kept by CSS. When AI is off or not set up the call is
 * refused (409 `ai.not_available`) and the page says why and links to the settings. When the backend does not
 * have these operations (404, 501) the page shows the failure and keeps working.
 */
@Component({
  selector: 'app-ai-report-panel',
  imports: [FailureAlert, RouterLink, TranslatePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './ai-report-panel.html',
})
export class AiReportPanel {
  private readonly api = inject(ApiClient);
  private readonly announcer = inject(Announcer);
  private readonly owner = inject(DestroyRef);
  private readonly i18n = inject(I18nService);
  private readonly focus = inject(PageFocus);

  readonly runId = input.required<string>();
  readonly moduleId = input.required<string>();

  protected readonly labels = inject(EnumLabels);
  protected readonly neutral = neutralize;

  protected readonly preview = signal<PreviewState>({ kind: 'closed' });
  /** The report of the run and module; `null` when none was requested. */
  protected readonly report = signal<Loadable<AiReport | null>>({ kind: 'loading' });
  protected readonly requesting = signal(false);
  protected readonly requestFailure = signal<ApiFailure | null>(null);
  /** The page stopped asking about a report that never ended. */
  protected readonly stalled = signal(false);
  /** The preview that the user confirmed is not the one that would be sent now (the language changed, say). */
  protected readonly previewChanged = signal(false);

  protected readonly pending = computed(() => {
    const state = this.report();
    return state.kind === 'ready' && state.data?.status === 'pending';
  });
  /** The refusal "AI is not available", with its reason: a link to the settings goes with it. */
  protected readonly unavailable = computed(() => {
    const failure = this.requestFailure();
    return failure?.source === 'api' && failure.code === 'ai.not_available';
  });
  /** The report failed because AI is off or not set up: the settings are the way out. */
  protected readonly failedBySettings = computed(() => {
    const state = this.report();
    const status = state.kind === 'ready' ? state.data?.failure?.status : undefined;
    return status === 'disabled' || status === 'not_configured';
  });

  private readonly poller: BackoffPoller;
  private latestReport = 0;
  private latestPreview = 0;
  private readFailures = 0;
  private destroyed = false;

  constructor() {
    const base = inject(POLL_INTERVAL_MS);
    this.poller = new BackoffPoller(
      base,
      base * MAX_WAIT_FACTOR,
      base * GIVE_UP_FACTOR,
      async () => {
        const outcome = await this.readReport(false);
        return outcome === 'retry' || (outcome !== 'ended' && this.pending());
      },
      () => this.stalled.set(true),
    );
    inject(DestroyRef).onDestroy(() => {
      this.destroyed = true;
      this.latestReport += 1;
      this.latestPreview += 1;
      this.poller.dispose();
    });
    whenBackendReady(
      () => {
        // Another run or module: nothing of the old one stays on the page.
        this.reset();
        void this.readReport(true);
      },
      { track: () => [this.runId(), this.moduleId()], forget: () => this.reset() },
    );
  }

  /** Forgets the report, the preview, a refusal and a wait: what belongs to the run and module that were shown. */
  private reset(): void {
    this.latestReport += 1;
    this.latestPreview += 1;
    this.poller.stop();
    this.report.set({ kind: 'loading' });
    this.preview.set({ kind: 'closed' });
    this.requestFailure.set(null);
    this.requesting.set(false);
    this.stalled.set(false);
    this.previewChanged.set(false);
    this.readFailures = 0;
  }

  /** The id of an element of this panel: one per module, because the page shows a panel for each. */
  protected id(name: string): string {
    return `ai-report-${name}-${this.moduleId()}`;
  }

  protected reloadReport(): void {
    this.report.set({ kind: 'loading' });
    void this.readReport(true);
  }

  /** Asks again about a report that took too long. */
  protected checkAgain(): void {
    this.stalled.set(false);
    void this.readReport(false);
  }

  protected async showPreview(): Promise<void> {
    const call = (this.latestPreview += 1);
    this.requestFailure.set(null);
    this.previewChanged.set(false);
    this.preview.set({ kind: 'loading' });
    this.focus.byIdAfterRender(this.id('preview-title'));
    const result = await this.api.getAiReportPreview(this.runId(), this.moduleId());
    if (call !== this.latestPreview) return;
    this.preview.set(
      result.ok
        ? { kind: 'ready', data: result.data }
        : { kind: 'failed', failure: result.failure },
    );
    if (result.ok) this.announcer.announce(this.i18n.t('ai_report.preview.opened'), this.owner);
  }

  protected hidePreview(): void {
    this.latestPreview += 1;
    this.previewChanged.set(false);
    this.preview.set({ kind: 'closed' });
    this.focus.byIdAfterRender(this.id('preview-button'));
  }

  /**
   * The user confirmed what the preview shows. The request has no body, so what is sent is what the backend
   * builds now: the preview is read again first, and when it is not the one the user saw (the language was
   * changed meanwhile) the new one is shown for a new confirmation and nothing is sent.
   */
  protected async confirm(): Promise<void> {
    if (this.requesting()) return;
    this.requesting.set(true);
    this.requestFailure.set(null);
    this.stalled.set(false);
    const run = this.runId();
    const module = this.moduleId();
    const shown = this.preview();
    const fresh = await this.api.getAiReportPreview(run, module);
    if (this.destroyed || run !== this.runId() || module !== this.moduleId()) return;
    if (!fresh.ok) {
      this.requesting.set(false);
      this.requestFailure.set(fresh.failure);
      return;
    }
    if (shown.kind === 'ready' && !samePreview(shown.data, fresh.data)) {
      this.requesting.set(false);
      this.previewChanged.set(true);
      this.preview.set({ kind: 'ready', data: fresh.data });
      this.announcer.announce(this.i18n.t('ai_report.preview.changed'), this.owner);
      this.focus.byIdAfterRender(this.id('preview-title'));
      return;
    }
    const result = await this.api.requestAiReport(run, module);
    if (this.destroyed || run !== this.runId() || module !== this.moduleId()) return;
    this.requesting.set(false);
    if (!result.ok) {
      const failure = result.failure;
      if (failure.source === 'api' && failure.code === 'ai_report.in_progress') {
        // A report of this module is already being written (another tab, an earlier click): follow that one.
        this.preview.set({ kind: 'closed' });
        this.requestFailure.set(null);
        await this.readReport(true);
        this.focus.byIdAfterRender(this.id('result'));
        return;
      }
      this.requestFailure.set(failure);
      if (failure.source === 'api' && failure.code === 'ai.not_available')
        this.focus.byIdAfterRender(this.id('unavailable'));
      return;
    }
    this.preview.set({ kind: 'closed' });
    this.previewChanged.set(false);
    this.latestReport += 1;
    this.apply(result.data);
    this.focus.byIdAfterRender(this.id(result.data.status === 'pending' ? 'pending' : 'result'));
  }

  private apply(report: AiReport): void {
    const before = this.report();
    const wasPending = before.kind === 'ready' && before.data?.status === 'pending';
    this.report.set({ kind: 'ready', data: report });
    if (report.status === 'pending') {
      this.poller.start();
      return;
    }
    this.poller.stop();
    // The status that the focus was on goes away with the wait: the focus follows to the report.
    if (wasPending && this.focus.isOn(this.id('pending')))
      this.focus.byIdAfterRender(this.id('result'));
    if (wasPending) {
      // The polite live region of the shell tells a screen reader that the wait is over.
      this.announcer.announce(
        this.i18n.t('ai_report.done', { status: this.labels.aiReportStatus(report.status) }),
        this.owner,
      );
    }
  }

  /**
   * Reads the report. With `initial`, a failure replaces what is shown and "no report yet" is not an error.
   * While polling, one or two failed reads in a row are forgiven (the report is still being written on the
   * backend: the next read may work); the third ends the polling and is shown with a retry.
   */
  private async readReport(initial: boolean): Promise<ReadOutcome> {
    if (this.destroyed) return 'stale';
    const call = (this.latestReport += 1);
    const result = await this.api.getAiReport(this.runId(), this.moduleId());
    if (call !== this.latestReport) return 'stale';
    if (!result.ok) {
      if (result.failure.source === 'api' && result.failure.code === 'ai_report.not_found') {
        this.readFailures = 0;
        this.report.set({ kind: 'ready', data: null });
        return 'ended';
      }
      if (!initial && ++this.readFailures <= FORGIVEN_READ_FAILURES) return 'retry';
      this.poller.stop();
      this.report.set({ kind: 'failed', failure: result.failure });
      return 'ended';
    }
    this.readFailures = 0;
    if (initial) this.stalled.set(false);
    this.apply(result.data);
    return result.data.status === 'pending' ? 'pending' : 'ended';
  }
}
