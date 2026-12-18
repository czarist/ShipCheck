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
import type {
  ArtifactList,
  ArtifactSort,
  Finding,
  FindingList,
  FindingSort,
  FindingsQuery,
  Module,
  Run,
  Severity,
} from '../api/models';
import { PageFocus } from '../core/page-focus';
import { Poller } from '../core/poller';
import { POLL_INTERVAL_MS } from '../core/tokens';
import { whenBackendReady } from '../desktop/backend-ready';
import { isolate, neutralize } from '../i18n/bidi';
import { CodeMessages, type FindingText } from '../i18n/code-messages';
import { EnumLabels } from '../i18n/enum-labels';
import { TranslatePipe } from '../i18n/translate.pipe';
import { AudioCuesPanel } from '../audio-cues/audio-cues-panel';
import { UiContrastPanel } from '../ui-contrast/ui-contrast-panel';
import { LayoutStressPanel } from '../layout-stress/layout-stress-panel';
import { SessionStabilityPanel } from '../session-stability/session-stability-panel';
import { AiReportPanel } from '../ai-report/ai-report-panel';
import { BuildIntegrityPanel } from '../integrity/build-integrity-panel';
import { InputSequencePanel } from '../input-sequence/input-sequence-panel';
import { PerformanceBudgetPanel } from '../performance-budget/performance-budget-panel';
import { FailureAlert } from '../shared/failure-alert';
import { BytesPipe } from '../shared/bytes.pipe';
import type { Loadable } from '../shared/loadable';
import { Pager } from '../shared/pager';
import { RunStatusBadge } from '../shared/run-status-badge';
import { SeverityBadge } from '../shared/severity-badge';

/** The severities of docs/api.md, most severe first. */
export const SEVERITIES = ['critical', 'high', 'medium', 'low', 'info'] as const;

/** The finding codes of the core that say the input was not read completely (`core.*_limit_exceeded`). */
export const INCOMPLETE_INPUT_CODES = [
  'core.files_limit_exceeded',
  'core.bytes_limit_exceeded',
] as const;

/** A finding with the text written from its code and params in the active language. */
export interface FindingRow {
  readonly finding: Finding;
  readonly text: FindingText;
}

const isActive = (run: Run): boolean => run.status === 'queued' || run.status === 'running';

/**
 * One run (docs/api.md, "Runs", "Findings", "Artifacts"): what it read, which modules ran, its findings
 * with filters, sorting and paging, and the inventory of files. The page asks about the run every second
 * while it is `queued` or `running`. Every text that comes from the analyzed input (paths, excerpts, string
 * params, ids) is plain text in a bidi isolate; the finding texts come from the code and its params.
 */
@Component({
  selector: 'app-run-page',
  imports: [
    AiReportPanel,
    AudioCuesPanel,
    BuildIntegrityPanel,
    BytesPipe,
    InputSequencePanel,
    UiContrastPanel,
    LayoutStressPanel,
    SessionStabilityPanel,
    PerformanceBudgetPanel,
    FailureAlert,
    Pager,
    RouterLink,
    RunStatusBadge,
    SeverityBadge,
    TranslatePipe,
  ],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './run-page.html',
})
export class RunPage {
  private readonly api = inject(ApiClient);
  private readonly codes = inject(CodeMessages);
  private readonly focus = inject(PageFocus);

  /** The `:runId` of the route. */
  readonly runId = input.required<string>();

  protected readonly labels = inject(EnumLabels);
  protected readonly isolate = isolate;
  protected readonly neutral = neutralize;
  /** A line number is a label, not a quantity: written without a thousands separator (line 1234, not 1,234). */
  protected readonly digits = (value: number): string => String(value);
  protected readonly severities = SEVERITIES;
  protected readonly findingsPageSize = 25;
  protected readonly artifactsPageSize = 50;

  protected readonly run = signal<Loadable<Run>>({ kind: 'loading' });
  protected readonly catalogue = signal<readonly Module[]>([]);
  /** The run is known to have `core.*_limit_exceeded` findings: it did not read all of its input. */
  protected readonly incomplete = signal(false);
  /**
   * The run has a `core.findings_truncated` finding: some findings were not kept, the list is not complete.
   * `'unknown'`: the check itself failed, which the Build Integrity panel says instead of showing nothing.
   */
  protected readonly truncated = signal<boolean | 'unknown'>(false);
  /** The row of the module `build_integrity` when it has a result to show. */
  protected readonly integrityRow = computed(() => {
    const state = this.run();
    if (state.kind !== 'ready') return null;
    return (
      state.data.modules.find(
        (row) => row.moduleId === 'build_integrity' && row.status === 'completed' && row.hasResult,
      ) ?? null
    );
  });
  /** The row of the module `input_sequence` when it has a result to show. */
  protected readonly sequenceRow = computed(() => {
    const state = this.run();
    if (state.kind !== 'ready') return null;
    return (
      state.data.modules.find(
        (row) => row.moduleId === 'input_sequence' && row.status === 'completed' && row.hasResult,
      ) ?? null
    );
  });
  /** The row of the module `performance_budget` when it has a result to show. */
  protected readonly performanceRow = computed(() => {
    const state = this.run();
    if (state.kind !== 'ready') return null;
    return (
      state.data.modules.find(
        (row) =>
          row.moduleId === 'performance_budget' && row.status === 'completed' && row.hasResult,
      ) ?? null
    );
  });
  /** The row of the module `audio_cues` when it has a result to show. */
  protected readonly audioRow = computed(() => {
    const state = this.run();
    if (state.kind !== 'ready') return null;
    return (
      state.data.modules.find(
        (row) => row.moduleId === 'audio_cues' && row.status === 'completed' && row.hasResult,
      ) ?? null
    );
  });
  /** The row of the module `ui_contrast` when it has a result to show. */
  protected readonly uiContrastRow = computed(() => {
    const state = this.run();
    if (state.kind !== 'ready') return null;
    return (
      state.data.modules.find(
        (row) => row.moduleId === 'ui_contrast' && row.status === 'completed' && row.hasResult,
      ) ?? null
    );
  });

  /** The row of the module `layout_stress` when it has a result to show. */
  protected readonly layoutStressRow = computed(() => {
    const state = this.run();
    if (state.kind !== 'ready') return null;
    return (
      state.data.modules.find(
        (row) => row.moduleId === 'layout_stress' && row.status === 'completed' && row.hasResult,
      ) ?? null
    );
  });
  /** The row of the module `session_stability` when it has a result to show. */
  protected readonly sessionStabilityRow = computed(() => {
    const state = this.run();
    if (state.kind !== 'ready') return null;
    return (
      state.data.modules.find(
        (row) =>
          row.moduleId === 'session_stability' && row.status === 'completed' && row.hasResult,
      ) ?? null
    );
  });
  /** The modules of this run that can write an AI report (the catalogue says so) and ended well. */
  protected readonly aiModules = computed(() => {
    const state = this.run();
    if (state.kind !== 'ready') return [];
    const capable = new Set(
      this.catalogue()
        .filter((module) => module.aiReport)
        .map((module) => module.id),
    );
    return state.data.modules
      .filter((row) => row.status === 'completed' && capable.has(row.moduleId))
      .map((row) => row.moduleId);
  });

  protected readonly findings = signal<Loadable<FindingList>>({ kind: 'loading' });
  protected readonly findingsBusy = signal(false);
  protected readonly severityFilter = signal<readonly Severity[]>([]);
  protected readonly codeFilter = signal('');
  protected readonly moduleFilter = signal('');
  protected readonly pathPrefix = signal('');
  protected readonly sort = signal<FindingSort>('-severity');
  protected readonly offset = signal(0);

  protected readonly artifactsOpen = signal(false);
  protected readonly artifacts = signal<Loadable<ArtifactList>>({ kind: 'loading' });
  protected readonly artifactSort = signal<ArtifactSort>('path');
  protected readonly artifactOffset = signal(0);

  protected readonly filtered = computed(
    () =>
      this.severityFilter().length > 0 ||
      this.codeFilter() !== '' ||
      this.moduleFilter() !== '' ||
      this.pathPrefix() !== '',
  );
  /** The codes a finding can have, from the module catalogue: what the filter offers. */
  protected readonly codeOptions = computed(() => {
    const options = new Set<string>(this.catalogue().flatMap((module) => module.findingCodes));
    const chosen = this.codeFilter();
    if (chosen !== '') options.add(chosen);
    return [...options].sort();
  });
  protected readonly moduleOptions = computed(() => {
    const state = this.run();
    const ids = new Set(state.kind === 'ready' ? state.data.modules.map((m) => m.moduleId) : []);
    const chosen = this.moduleFilter();
    if (chosen !== '') ids.add(chosen);
    return [...ids];
  });
  protected readonly rows = computed((): readonly FindingRow[] => {
    const state = this.findings();
    if (state.kind !== 'ready') return [];
    return state.data.items.map((finding) => ({
      finding,
      text: this.codes.findingText(finding.code, finding.params),
    }));
  });

  private readonly poller = new Poller(inject(POLL_INTERVAL_MS), async () => {
    await this.refreshRun();
    return this.isRunActive();
  });
  private latestRun = 0;
  private latestFindings = 0;
  private latestArtifacts = 0;
  private destroyed = false;
  private incompleteChecked: string | null = null;
  private lastFindingCount: number | null = null;

  constructor() {
    // After the page is gone nothing is asked and no answer is used: the counters make every call that is still
    // on its way stale, and the poller can no longer be started by one of them.
    inject(DestroyRef).onDestroy(() => {
      this.destroyed = true;
      this.latestRun += 1;
      this.latestFindings += 1;
      this.latestArtifacts += 1;
      this.poller.dispose();
    });
    whenBackendReady(() => void this.loadRun(), {
      track: () => this.runId(),
      forget: () => {
        this.latestRun += 1;
        this.poller.stop();
        this.run.set({ kind: 'loading' });
      },
    });
    whenBackendReady(() => void this.loadCatalogue());
    whenBackendReady(() => void this.loadFindings(), {
      track: () => [
        this.runId(),
        this.severityFilter(),
        this.codeFilter(),
        this.moduleFilter(),
        this.pathPrefix(),
        this.sort(),
        this.offset(),
      ],
      forget: () => {
        this.latestFindings += 1;
        this.findings.set({ kind: 'loading' });
      },
    });
    whenBackendReady(() => void this.loadArtifacts(), {
      track: () => [this.runId(), this.artifactsOpen(), this.artifactSort(), this.artifactOffset()],
      forget: () => {
        this.latestArtifacts += 1;
        this.artifacts.set({ kind: 'loading' });
      },
    });
  }

  protected reloadRun(): void {
    this.run.set({ kind: 'loading' });
    void this.loadRun();
  }

  protected reloadFindings(): void {
    this.findings.set({ kind: 'loading' });
    void this.loadFindings();
  }

  protected reloadArtifacts(): void {
    this.artifacts.set({ kind: 'loading' });
    void this.loadArtifacts();
  }

  protected toggleSeverity(severity: Severity, event: Event): void {
    const on = (event.target as HTMLInputElement).checked;
    this.offset.set(0);
    this.severityFilter.update((chosen) => {
      const others = chosen.filter((item) => item !== severity);
      return on ? [...others, severity] : others;
    });
  }

  protected onCode(event: Event): void {
    this.offset.set(0);
    this.codeFilter.set((event.target as HTMLSelectElement).value);
  }

  protected onModule(event: Event): void {
    this.offset.set(0);
    this.moduleFilter.set((event.target as HTMLSelectElement).value);
  }

  /** Applied when the field is committed (Enter or leaving it), not at each key: one request per phrase. */
  protected onPathPrefix(event: Event): void {
    this.offset.set(0);
    this.pathPrefix.set((event.target as HTMLInputElement).value);
  }

  protected onSort(event: Event): void {
    this.offset.set(0);
    this.sort.set((event.target as HTMLSelectElement).value as FindingSort);
  }

  /** "Show these findings" of a module panel: the list below is filtered to the module and gets the focus. */
  protected showModuleFindings(moduleId: string): void {
    this.offset.set(0);
    this.moduleFilter.set(moduleId);
    this.focus.byId('findings-filters');
  }

  protected clearFilters(): void {
    this.offset.set(0);
    this.severityFilter.set([]);
    this.codeFilter.set('');
    this.moduleFilter.set('');
    this.pathPrefix.set('');
    // The button that was pressed goes away with the filters: keep the keyboard focus on the group it was in.
    this.focus.byId('findings-filters');
  }

  protected toggleArtifacts(): void {
    this.artifactsOpen.update((open) => !open);
  }

  protected onArtifactSort(event: Event): void {
    this.artifactOffset.set(0);
    this.artifactSort.set((event.target as HTMLSelectElement).value as ArtifactSort);
  }

  private isRunActive(): boolean {
    const state = this.run();
    return state.kind === 'ready' && isActive(state.data);
  }

  private async loadRun(): Promise<void> {
    if (this.destroyed) return;
    const call = (this.latestRun += 1);
    this.incompleteChecked = null;
    this.lastFindingCount = null;
    this.incomplete.set(false);
    this.truncated.set(false);
    const result = await this.api.getRun(this.runId());
    if (call !== this.latestRun) return;
    if (!result.ok) {
      this.poller.stop();
      this.run.set({ kind: 'failed', failure: result.failure });
      return;
    }
    this.apply(result.data);
  }

  /** Reads the run again for the poller: no loading state, and a failure keeps what is shown. */
  private async refreshRun(): Promise<void> {
    if (this.destroyed) return;
    const call = (this.latestRun += 1);
    const result = await this.api.getRun(this.runId());
    if (call !== this.latestRun) return;
    if (!result.ok) {
      this.poller.stop();
      this.run.set({ kind: 'failed', failure: result.failure });
      return;
    }
    this.apply(result.data);
  }

  private apply(run: Run): void {
    this.run.set({ kind: 'ready', data: run });
    // Findings arrive while the run is processed: read the list again when their number changed.
    if (this.lastFindingCount !== null && this.lastFindingCount !== run.summary.findings) {
      void this.loadFindings();
    }
    this.lastFindingCount = run.summary.findings;
    if (isActive(run)) {
      this.poller.start();
      return;
    }
    this.poller.stop();
    if (this.incompleteChecked !== run.id) {
      this.incompleteChecked = run.id;
      void this.checkIncomplete(run);
    }
  }

  private async checkIncomplete(run: Run): Promise<void> {
    const runId = run.id;
    if (this.destroyed) return;
    const result = await this.api.listFindings(runId, {
      code: [...INCOMPLETE_INPUT_CODES],
      limit: 1,
    });
    if (runId === this.runId() && result.ok) this.incomplete.set(result.data.total > 0);
    // Only the Build Integrity panel shows the mark, so a run without that module does not ask.
    if (!run.modules.some((row) => row.moduleId === 'build_integrity')) return;
    const cut = await this.api.listFindings(runId, { code: ['core.findings_truncated'], limit: 1 });
    if (this.destroyed || runId !== this.runId()) return;
    this.truncated.set(cut.ok ? cut.data.total > 0 : 'unknown');
  }

  private async loadCatalogue(): Promise<void> {
    const result = await this.api.listModules();
    if (result.ok) this.catalogue.set(result.data.items);
  }

  private async loadFindings(): Promise<void> {
    if (this.destroyed) return;
    const call = (this.latestFindings += 1);
    this.findingsBusy.set(true);
    // A filter that is not set is not sent: an empty value is `validation.empty` (docs/api.md).
    const query: FindingsQuery = {
      limit: this.findingsPageSize,
      offset: this.offset(),
      sort: this.sort(),
    };
    if (this.severityFilter().length > 0) query.severity = [...this.severityFilter()];
    if (this.codeFilter() !== '') query.code = [this.codeFilter()];
    if (this.moduleFilter() !== '') query.moduleId = [this.moduleFilter()];
    if (this.pathPrefix() !== '') query.pathPrefix = this.pathPrefix();
    const result = await this.api.listFindings(this.runId(), query);
    if (call !== this.latestFindings) return;
    this.findingsBusy.set(false);
    if (!result.ok) {
      this.findings.set({ kind: 'failed', failure: result.failure });
      return;
    }
    const { items, total } = result.data;
    if (items.length === 0 && total > 0 && this.offset() > 0) {
      this.offset.set(Math.floor((total - 1) / this.findingsPageSize) * this.findingsPageSize);
      return;
    }
    this.findings.set({ kind: 'ready', data: result.data });
  }

  private async loadArtifacts(): Promise<void> {
    if (this.destroyed || !this.artifactsOpen()) return;
    const call = (this.latestArtifacts += 1);
    const result = await this.api.listArtifacts(this.runId(), {
      limit: this.artifactsPageSize,
      offset: this.artifactOffset(),
      sort: this.artifactSort(),
    });
    if (call !== this.latestArtifacts) return;
    if (!result.ok) {
      this.artifacts.set({ kind: 'failed', failure: result.failure });
      return;
    }
    const { items, total } = result.data;
    if (items.length === 0 && total > 0 && this.artifactOffset() > 0) {
      this.artifactOffset.set(
        Math.floor((total - 1) / this.artifactsPageSize) * this.artifactsPageSize,
      );
      return;
    }
    this.artifacts.set({ kind: 'ready', data: result.data });
  }
}
