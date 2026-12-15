import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  computed,
  inject,
  input,
  output,
  signal,
} from '@angular/core';
import { ApiClient } from '../api/api-client';
import type { BuildIntegrityStatuses, BuildIntegritySummary } from '../api/models';
import { whenBackendReady } from '../desktop/backend-ready';
import { neutralize } from '../i18n/bidi';
import { EnumLabels } from '../i18n/enum-labels';
import { TranslatePipe } from '../i18n/translate.pipe';
import { BytesPipe } from '../shared/bytes.pipe';
import { FailureAlert } from '../shared/failure-alert';
import type { Loadable } from '../shared/loadable';

/** The `schema` of the result document this panel understands (docs/api.md 0.3.0, `getModuleResult`). */
export const BUILD_INTEGRITY_SCHEMA = 'build_integrity.summary/1';

/** The eight statuses of an expected file, in the order of `docs/manifest.md` 4.2 (worst cases first after `ok`). */
export const FILE_STATUSES = [
  'ok',
  'missing',
  'optional_missing',
  'size_mismatch',
  'hash_mismatch',
  'case_mismatch',
  'skipped',
  'unverified',
] as const satisfies readonly (keyof BuildIntegrityStatuses)[];

/** `null`: the result has a `schema` that this build does not know, so nothing of it is shown. */
type Summary = BuildIntegritySummary | null;

/**
 * The expected-versus-actual view of the module `build_integrity` (docs/manifest.md 5.2, BI-9): what the manifest
 * says about the build, the totals that are not capped, the number of expected files per status (overall and
 * per group) and a way to the findings, which carry both sides of each difference. It does not list every
 * expected file with its status, and it says so. Text that comes from the build (a manifest path, a name, a
 * group) is plain text in a bidi isolate; the counts and the words around them come from the keys.
 */
@Component({
  selector: 'app-build-integrity-panel',
  imports: [BytesPipe, FailureAlert, TranslatePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './build-integrity-panel.html',
})
export class BuildIntegrityPanel {
  private readonly api = inject(ApiClient);

  readonly runId = input.required<string>();
  /** The module's row in the run: the result is read when `hasResult`. */
  readonly row = input.required<{ readonly moduleId: string; readonly hasResult: boolean }>();
  /**
   * The run has a `core.findings_truncated` finding: the list of findings is not complete, the totals are.
   * `'unknown'`: asking failed, so it is not known whether the list is complete.
   */
  readonly findingsTruncated = input<boolean | 'unknown'>(false);
  /** The user asked to see the findings of this module. */
  readonly showFindings = output<void>();

  protected readonly labels = inject(EnumLabels);
  protected readonly neutral = neutralize;
  protected readonly statuses = FILE_STATUSES;

  protected readonly result = signal<Loadable<Summary>>({ kind: 'loading' });
  /** A result of a `schema` that is not known leaves the section empty. */
  protected readonly visible = computed(() => {
    const state = this.result();
    return state.kind !== 'ready' || state.data !== null;
  });

  private latest = 0;

  constructor() {
    inject(DestroyRef).onDestroy(() => (this.latest += 1));
    whenBackendReady(() => void this.load(), {
      track: () => [this.runId(), this.row().moduleId, this.row().hasResult],
      forget: () => {
        this.latest += 1;
        this.result.set({ kind: 'loading' });
      },
    });
  }

  protected reload(): void {
    this.result.set({ kind: 'loading' });
    void this.load();
  }

  /** The number of files with `status` in a set of counts. */
  protected count(
    statuses: BuildIntegrityStatuses,
    status: (typeof FILE_STATUSES)[number],
  ): number {
    return statuses[status];
  }

  /** The width of a bar, in percent of the files of its set. */
  protected percent(count: number, total: number): number {
    return total > 0 ? Math.min(100, (count * 100) / total) : 0;
  }

  /** The statuses a group has files in. */
  protected present(statuses: BuildIntegrityStatuses): readonly (typeof FILE_STATUSES)[number][] {
    return FILE_STATUSES.filter((status) => statuses[status] > 0);
  }

  private async load(): Promise<void> {
    const call = (this.latest += 1);
    if (!this.row().hasResult) {
      this.result.set({ kind: 'ready', data: null });
      return;
    }
    const result = await this.api.getModuleResult(this.runId(), this.row().moduleId);
    if (call !== this.latest) return;
    if (!result.ok) {
      this.result.set({ kind: 'failed', failure: result.failure });
      return;
    }
    this.result.set({
      kind: 'ready',
      data: result.data.schema === BUILD_INTEGRITY_SCHEMA ? result.data.document : null,
    });
  }
}
