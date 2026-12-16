import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  ElementRef,
  computed,
  inject,
  input,
  signal,
  viewChild,
} from '@angular/core';
import { RouterLink } from '@angular/router';
import { ApiClient } from '../api/api-client';
import { type ApiFailure, violationsOf } from '../api/api-result';
import type { InputKind, Module, Project, Run, RunList } from '../api/models';
import { Announcer } from '../core/announcer';
import { PageFocus } from '../core/page-focus';
import { Poller } from '../core/poller';
import { POLL_INTERVAL_MS } from '../core/tokens';
import { whenBackendReady } from '../desktop/backend-ready';
import { DesktopBridge } from '../desktop/desktop-bridge';
import { isolate, neutralize } from '../i18n/bidi';
import { CodeMessages } from '../i18n/code-messages';
import { EnumLabels } from '../i18n/enum-labels';
import { I18nService } from '../i18n/i18n.service';
import { TranslatePipe } from '../i18n/translate.pipe';
import { ConfirmDialog } from '../shared/confirm-dialog';
import { FailureAlert } from '../shared/failure-alert';
import type { Loadable } from '../shared/loadable';
import { Pager } from '../shared/pager';
import { RunStatusBadge } from '../shared/run-status-badge';

/** A run that the backend is still working on or has not started: the page asks again about it every second. */
export const isActive = (run: Run): boolean => run.status === 'queued' || run.status === 'running';

/** `/moduleIds` or `/moduleIds/<i>`: a violation of the module choice. */
const isModuleField = (field: string): boolean =>
  field === '/moduleIds' || field.startsWith('/moduleIds/');

/** The violations of the path and of the module choice are shown next to their fields, not in the alert of the form. */
const isPlaced = (field: string): boolean => field === '/input/path' || isModuleField(field);

/**
 * What a user pastes into the path field is often the path copied "as a path" from a file manager, with one
 * pair of quotes around it. One pair is removed (and the white space around it); the rest is the backend's to judge.
 */
export function cleanPath(raw: string): string {
  const text = raw.trim();
  if (text.length >= 2) {
    const first = text[0];
    if ((first === '"' || first === "'") && text.endsWith(first)) return text.slice(1, -1).trim();
  }
  return text;
}

/**
 * One project (docs/api.md, "Runs"): its runs with their progress, the form that starts a run on an absolute
 * path of the machine of the backend (typed or pasted; the desktop shell also offers its native choosers, which
 * only fill the field: a browser cannot pick a folder, and the backend never reads outside the path), and the
 * removal of a run.
 */
@Component({
  selector: 'app-project-page',
  imports: [ConfirmDialog, FailureAlert, Pager, RouterLink, RunStatusBadge, TranslatePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './project-page.html',
})
export class ProjectPage {
  private readonly api = inject(ApiClient);
  private readonly codes = inject(CodeMessages);
  private readonly i18n = inject(I18nService);
  private readonly announcer = inject(Announcer);
  private readonly owner = inject(DestroyRef);
  private readonly focus = inject(PageFocus);
  private readonly desktop = inject(DesktopBridge);
  private readonly pathInput = viewChild<ElementRef<HTMLInputElement>>('pathInput');

  /** The `:projectId` of the route. */
  readonly projectId = input.required<string>();

  protected readonly labels = inject(EnumLabels);
  protected readonly pageSize = 20;
  protected readonly isolate = isolate;
  protected readonly neutral = neutralize;
  protected readonly isActive = isActive;

  protected readonly project = signal<Loadable<Project>>({ kind: 'loading' });
  protected readonly runs = signal<Loadable<RunList>>({ kind: 'loading' });
  protected readonly offset = signal(0);

  protected readonly kind = signal<InputKind>('folder');
  protected readonly path = signal('');
  protected readonly pathProblem = signal<{
    readonly code: string;
    readonly params: Readonly<Record<string, unknown>>;
  } | null>(null);
  protected readonly pathProblemText = computed(() => {
    const problem = this.pathProblem();
    return problem === null ? null : this.codes.violationText(problem.code, problem.params);
  });
  /** The shell has the system choosers (`docs/desktop.md` 0.2.0); false in a plain browser. */
  protected readonly canPick = this.desktop.canPick;
  protected readonly picking = signal(false);
  protected readonly pickProblem = signal<string | null>(null);
  protected readonly starting = signal(false);
  protected readonly startFailure = signal<ApiFailure | null>(null);

  /** The modules of the backend (`GET /modules`), for the choice of what a run does (docs/api.md 0.4.0, `moduleIds`). */
  protected readonly modules = signal<Loadable<readonly Module[]>>({ kind: 'loading' });
  /** The modules that can be chosen: `core` always runs and is never named. */
  protected readonly choices = computed((): readonly Module[] => {
    const state = this.modules();
    return state.kind === 'ready' ? state.data.filter((module) => module.id !== 'core') : [];
  });
  /** The modules the user ticked; none ticked means every module (the request has no `moduleIds`). */
  protected readonly chosen = signal<ReadonlySet<string>>(new Set());
  /** Every violation of `moduleIds` of the last start, shown next to the choice. */
  protected readonly moduleProblems = signal<
    readonly { readonly code: string; readonly params: Readonly<Record<string, unknown>> }[]
  >([]);
  protected readonly moduleProblemTexts = computed((): readonly string[] =>
    this.moduleProblems().map((problem) => this.codes.violationText(problem.code, problem.params)),
  );
  /** The fields of the failed start that show their own violation, so the alert does not list them again. */
  protected readonly placedFields = computed((): readonly string[] => {
    const failure = this.startFailure();
    return failure === null
      ? []
      : violationsOf(failure)
          .map((violation) => violation.field)
          .filter(isPlaced);
  });
  private latestModules = 0;

  protected readonly busyRuns = signal<ReadonlySet<string>>(new Set());
  protected readonly runFailure = signal<ApiFailure | null>(null);
  protected readonly deleting = signal<Run | null>(null);
  protected readonly deleteBusy = signal(false);
  protected readonly deleteMessage = computed(() => {
    const run = this.deleting();
    return run === null
      ? ''
      : this.i18n.t('runs.delete.message', { path: isolate(run.input.path) });
  });

  private readonly poller = new Poller(inject(POLL_INTERVAL_MS), async () => {
    await this.loadRuns();
    return this.hasActiveRun();
  });
  private latestProject = 0;
  private latestRuns = 0;
  private destroyed = false;
  /** Status of each run the last time it was seen, to tell the user when one finishes. */
  private seen = new Map<string, string>();

  constructor() {
    // After the page is gone nothing is asked and no answer is used: the counters make every call that is still
    // on its way stale, and the poller can no longer be started by one of them.
    inject(DestroyRef).onDestroy(() => {
      this.destroyed = true;
      this.latestProject += 1;
      this.latestRuns += 1;
      this.poller.dispose();
    });
    whenBackendReady(() => void this.loadProject(), {
      track: () => this.projectId(),
      forget: () => {
        this.latestProject += 1;
        this.project.set({ kind: 'loading' });
      },
    });
    inject(DestroyRef).onDestroy(() => (this.latestModules += 1));
    whenBackendReady(() => void this.loadModules(), {
      forget: () => {
        this.latestModules += 1;
        this.modules.set({ kind: 'loading' });
      },
    });
    whenBackendReady(() => void this.loadRuns(), {
      track: () => [this.projectId(), this.offset()],
      forget: () => {
        this.latestRuns += 1;
        this.poller.stop();
        this.runs.set({ kind: 'loading' });
      },
    });
  }

  protected reloadProject(): void {
    this.project.set({ kind: 'loading' });
    void this.loadProject();
  }

  protected reloadRuns(): void {
    this.runs.set({ kind: 'loading' });
    void this.loadRuns();
  }

  protected reloadModules(): void {
    this.modules.set({ kind: 'loading' });
    void this.loadModules();
  }

  protected toggleModule(id: string, event: Event): void {
    const on = (event.target as HTMLInputElement).checked;
    this.moduleProblems.set([]);
    this.chosen.update((ids) => {
      const next = new Set(ids);
      if (on) next.add(id);
      else next.delete(id);
      return next;
    });
  }

  /**
   * The modules a run would be limited to, in the order of the catalogue; none: every module. A module that is not
   * `ready` (after a reload of the catalogue, say) is never named: the backend would refuse it.
   */
  private chosenIds(): readonly string[] {
    return this.choices()
      .filter((module) => module.state === 'ready' && this.chosen().has(module.id))
      .map((module) => module.id);
  }

  private async loadModules(): Promise<void> {
    const call = (this.latestModules += 1);
    const result = await this.api.listModules();
    if (call !== this.latestModules) return;
    if (!result.ok) {
      this.modules.set({ kind: 'failed', failure: result.failure });
      return;
    }
    this.modules.set({ kind: 'ready', data: result.data.items });
    // A module that is no longer offered, or no longer ready, cannot stay chosen.
    const offered = new Set(
      result.data.items.filter((module) => module.state === 'ready').map((module) => module.id),
    );
    this.chosen.update((ids) => new Set([...ids].filter((id) => offered.has(id))));
  }

  protected onKind(event: Event): void {
    this.kind.set((event.target as HTMLSelectElement).value as InputKind);
  }

  protected onPath(event: Event): void {
    this.path.set((event.target as HTMLInputElement).value);
    // The problem was about the earlier choice: once the user edits the field it no longer applies.
    this.pickProblem.set(null);
  }

  /** What describes the path field: its hint, the one of the choosers, and the problems that are shown. */
  protected readonly pathDescribedBy = computed(() =>
    [
      'run-path-hint',
      ...(this.canPick ? ['run-pick-hint'] : []),
      ...(this.pickProblem() === null ? [] : ['run-pick-error']),
      ...(this.pathProblem() === null ? [] : ['run-path-error']),
    ].join(' '),
  );

  /**
   * Opens the system chooser of the desktop (only from a click) and puts the chosen path in the field, which stays
   * editable and is not treated as checked: the backend judges it when the run starts (docs/desktop.md 8.5).
   */
  protected async choose(what: 'folder' | 'zip'): Promise<void> {
    if (this.picking()) return;
    this.picking.set(true);
    this.pickProblem.set(null);
    const result = await (what === 'folder' ? this.desktop.pickFolder() : this.desktop.pickFile());
    if (this.destroyed) return;
    this.picking.set(false);
    if (result.kind === 'chosen') {
      this.kind.set(what);
      this.path.set(result.path);
      this.pathProblem.set(null);
      this.pathInput()?.nativeElement.focus();
    } else if (result.kind === 'failed') {
      this.pickProblem.set(this.codes.desktopPickText(result.code));
    }
  }

  protected async start(event: Event): Promise<void> {
    event.preventDefault();
    if (this.starting()) return;
    this.startFailure.set(null);
    const path = cleanPath(this.path());
    this.path.set(path);
    if (path === '') {
      this.pathProblem.set({ code: 'validation.empty', params: {} });
      this.pathInput()?.nativeElement.focus();
      return;
    }
    this.pathProblem.set(null);
    this.moduleProblems.set([]);
    this.starting.set(true);
    const sent = this.chosenIds();
    const result = await this.api.startRun(this.projectId(), { kind: this.kind(), path }, sent);
    if (this.destroyed) return;
    this.starting.set(false);
    if (result.ok) {
      this.path.set('');
      this.announcer.announce(this.i18n.t('runs.start.done'), this.owner);
      if (this.offset() === 0) await this.loadRuns();
      else this.offset.set(0);
      void this.refreshProject();
      return;
    }
    // A violation of the path goes next to its field; every other failure is the alert of the form.
    const violations = violationsOf(result.failure);
    const onPath = violations.find((violation) => violation.field === '/input/path');
    if (onPath) this.pathProblem.set({ code: onPath.code, params: onPath.params });
    // Every violation of the module choice goes next to it (`/moduleIds` or `/moduleIds/<i>`).
    const onModules = violations.filter((violation) => isModuleField(violation.field));
    if (onModules.length > 0) {
      this.moduleProblems.set(
        onModules.map((violation) => ({ code: violation.code, params: violation.params })),
      );
    }
    // The keyboard focus goes to the first field of the page that has a problem: the module choice comes before the path.
    if (onModules.length > 0) this.focusModuleProblem(onModules[0]?.field ?? '', sent);
    else if (onPath) this.pathInput()?.nativeElement.focus();
    if ((!onPath && onModules.length === 0) || violations.some((v) => !isPlaced(v.field))) {
      this.startFailure.set(result.failure);
    }
  }

  /**
   * `/moduleIds/<i>`: the checkbox of the i-th module of the request; `/moduleIds` (the list as a whole): the first
   * module that can be chosen. A fieldset cannot take the focus, so a checkbox stands for it.
   */
  private focusModuleProblem(field: string, sent: readonly string[]): void {
    const item = field.startsWith('/moduleIds/')
      ? sent[Number(field.slice('/moduleIds/'.length))]
      : null;
    const target = item ?? this.choices().find((module) => module.state === 'ready')?.id ?? null;
    if (target !== null) this.focus.byId('run-module-' + target);
  }

  /** A queued run is cancelled by deleting it: it never starts (docs/api.md). */
  protected async cancel(run: Run): Promise<void> {
    await this.remove(run, 'cancel');
    // The button that was pressed went away with the run: keep the keyboard focus on the list it was in.
    if (!this.destroyed) this.focus.byId('runs-title');
  }

  protected askDelete(run: Run): void {
    this.runFailure.set(null);
    this.deleting.set(run);
  }

  protected cancelDelete(): void {
    this.deleting.set(null);
  }

  protected async confirmDelete(): Promise<void> {
    const run = this.deleting();
    if (run === null || this.deleteBusy()) return;
    this.deleteBusy.set(true);
    await this.remove(run, 'delete');
    if (this.destroyed) return;
    this.deleteBusy.set(false);
    this.deleting.set(null);
    // The dialog is still open until the page renders again, and it keeps the rest of the page inert.
    this.focus.mainAfterRender();
  }

  private async remove(run: Run, how: 'cancel' | 'delete'): Promise<void> {
    if (this.busyRuns().has(run.id)) return;
    this.runFailure.set(null);
    this.busyRuns.update((ids) => new Set(ids).add(run.id));
    const result = await this.api.deleteRun(run.id);
    if (this.destroyed) return;
    this.busyRuns.update((ids) => {
      const next = new Set(ids);
      next.delete(run.id);
      return next;
    });
    // A run that is already gone is what the user wanted; one that started in the meantime (409) is shown as it is.
    const gone =
      result.ok || (result.failure.source === 'api' && result.failure.code === 'run.not_found');
    if (gone) {
      this.announcer.announce(
        how === 'cancel' ? this.i18n.t('runs.cancel.done') : this.i18n.t('runs.delete.done'),
        this.owner,
      );
    } else {
      this.runFailure.set(result.failure);
    }
    await this.loadRuns();
    void this.refreshProject();
  }

  private hasActiveRun(): boolean {
    const state = this.runs();
    return state.kind === 'ready' && state.data.items.some(isActive);
  }

  private async loadProject(): Promise<void> {
    if (this.destroyed) return;
    const call = (this.latestProject += 1);
    const result = await this.api.getProject(this.projectId());
    if (call !== this.latestProject) return;
    this.project.set(
      result.ok
        ? { kind: 'ready', data: result.data }
        : { kind: 'failed', failure: result.failure },
    );
  }

  private async loadRuns(): Promise<void> {
    if (this.destroyed) return;
    const call = (this.latestRuns += 1);
    const result = await this.api.listRuns(this.projectId(), {
      limit: this.pageSize,
      offset: this.offset(),
    });
    if (call !== this.latestRuns) return;
    if (!result.ok) {
      this.poller.stop();
      this.runs.set({ kind: 'failed', failure: result.failure });
      return;
    }
    const { items, total } = result.data;
    if (items.length === 0 && total > 0 && this.offset() > 0) {
      // The last run of this page is gone: show the last page that still has runs.
      this.offset.set(Math.floor((total - 1) / this.pageSize) * this.pageSize);
      return;
    }
    this.runs.set({ kind: 'ready', data: result.data });
    if (this.tell(items)) void this.refreshProject();
    if (items.some(isActive)) this.poller.start();
    else this.poller.stop();
  }

  /** Reads the project again without showing the loading state: its counters changed. */
  private async refreshProject(): Promise<void> {
    if (this.destroyed) return;
    const call = (this.latestProject += 1);
    const result = await this.api.getProject(this.projectId());
    if (call === this.latestProject && result.ok)
      this.project.set({ kind: 'ready', data: result.data });
  }

  /** Announces the runs that finished since the last time the list was read; `true` when there was one. */
  private tell(items: readonly Run[]): boolean {
    const now = new Map<string, string>();
    let finished = false;
    for (const run of items) {
      const before = this.seen.get(run.id);
      if (before !== undefined && (before === 'queued' || before === 'running') && !isActive(run)) {
        finished = true;
        this.announcer.announce(
          this.i18n.t('runs.announce.finished', {
            path: isolate(run.input.path),
            status: this.labels.runStatus(run.status),
          }),
          this.owner,
        );
      }
      now.set(run.id, run.status);
    }
    this.seen = now;
    return finished;
  }
}
