import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  ElementRef,
  computed,
  inject,
  signal,
  viewChild,
} from '@angular/core';
import { Router, RouterLink } from '@angular/router';
import { ApiClient } from '../api/api-client';
import { type ApiFailure, violationsOf } from '../api/api-result';
import type { Project, ProjectList, ProjectSort } from '../api/models';
import { Announcer } from '../core/announcer';
import { PageFocus } from '../core/page-focus';
import { whenBackendReady } from '../desktop/backend-ready';
import { isolate, neutralize } from '../i18n/bidi';
import { CodeMessages } from '../i18n/code-messages';
import { I18nService } from '../i18n/i18n.service';
import { TranslatePipe } from '../i18n/translate.pipe';
import { ConfirmDialog } from '../shared/confirm-dialog';
import { FailureAlert } from '../shared/failure-alert';
import type { Loadable } from '../shared/loadable';
import { Pager } from '../shared/pager';
import { RunStatusBadge } from '../shared/run-status-badge';

/** A problem with a form field, kept as a code and params so that its text follows the active language. */
interface FieldProblem {
  readonly code: string;
  readonly params: Readonly<Record<string, unknown>>;
}

/** The name rules the form can check without the backend; the rest (characters) is the backend's answer. */
const NAME_MAX_CODE_POINTS = 120;

/**
 * Projects (docs/api.md, "Resources"): create one, list them with paging and sorting, delete one after a
 * confirmation. The backend decides what a valid name is; the form only spares the blank and the too-long
 * ones a round trip, with the same texts.
 */
@Component({
  selector: 'app-projects-page',
  imports: [ConfirmDialog, FailureAlert, Pager, RouterLink, RunStatusBadge, TranslatePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './projects-page.html',
})
export class ProjectsPage {
  private readonly api = inject(ApiClient);
  private readonly codes = inject(CodeMessages);
  private readonly i18n = inject(I18nService);
  private readonly announcer = inject(Announcer);
  private readonly owner = inject(DestroyRef);
  private destroyed = false;
  private readonly router = inject(Router);
  private readonly focus = inject(PageFocus);
  private readonly nameInput = viewChild<ElementRef<HTMLInputElement>>('nameInput');

  protected readonly pageSize = 20;
  protected readonly isolate = isolate;
  protected readonly neutral = neutralize;

  protected readonly sort = signal<ProjectSort>('-createdAt');
  protected readonly offset = signal(0);
  protected readonly list = signal<Loadable<ProjectList>>({ kind: 'loading' });

  protected readonly name = signal('');
  protected readonly nameProblem = signal<FieldProblem | null>(null);
  protected readonly nameProblemText = computed(() => {
    const problem = this.nameProblem();
    return problem === null ? null : this.codes.violationText(problem.code, problem.params);
  });
  protected readonly creating = signal(false);
  protected readonly createFailure = signal<ApiFailure | null>(null);

  protected readonly deleting = signal<Project | null>(null);
  protected readonly deleteBusy = signal(false);
  protected readonly deleteFailure = signal<ApiFailure | null>(null);
  protected readonly deleteMessage = computed(() => {
    const project = this.deleting();
    return project === null
      ? ''
      : this.i18n.t('projects.delete.message', { name: isolate(project.name) });
  });

  /** Counts the loads; an answer that is not the latest is dropped. */
  private latest = 0;

  constructor() {
    this.owner.onDestroy(() => (this.destroyed = true));
    whenBackendReady(() => void this.load(), {
      track: () => [this.sort(), this.offset()],
      forget: () => {
        this.latest += 1;
        this.list.set({ kind: 'loading' });
      },
    });
  }

  protected reload(): void {
    this.list.set({ kind: 'loading' });
    void this.load();
  }

  protected onSort(event: Event): void {
    this.offset.set(0);
    this.sort.set((event.target as HTMLSelectElement).value as ProjectSort);
  }

  protected onName(event: Event): void {
    this.name.set((event.target as HTMLInputElement).value);
  }

  protected async create(event: Event): Promise<void> {
    event.preventDefault();
    if (this.creating()) return;
    this.createFailure.set(null);
    const problem = this.checkName(this.name());
    this.nameProblem.set(problem);
    if (problem !== null) {
      this.nameInput()?.nativeElement.focus();
      return;
    }
    this.creating.set(true);
    const result = await this.api.createProject(this.name());
    this.creating.set(false);
    if (result.ok) {
      this.name.set('');
      this.announcer.announce(
        this.i18n.t('projects.create.done', { name: isolate(result.data.name) }),
      );
      await this.router.navigate(['/projects', result.data.id]);
      return;
    }
    // The violation of the name goes next to its field; anything else is shown as the failure of the form.
    const onName = violationsOf(result.failure).find((violation) => violation.field === '/name');
    if (onName) {
      this.nameProblem.set({ code: onName.code, params: onName.params });
      this.nameInput()?.nativeElement.focus();
    }
    const others = violationsOf(result.failure).some((violation) => violation.field !== '/name');
    if (!onName || others) this.createFailure.set(result.failure);
  }

  protected askDelete(project: Project): void {
    this.deleteFailure.set(null);
    this.deleting.set(project);
  }

  protected cancelDelete(): void {
    this.deleting.set(null);
  }

  protected async confirmDelete(): Promise<void> {
    const project = this.deleting();
    if (project === null || this.deleteBusy()) return;
    this.deleteBusy.set(true);
    const result = await this.api.deleteProject(project.id);
    if (this.destroyed) return;
    this.deleteBusy.set(false);
    this.deleting.set(null);
    // A second delete is a 404: the project is gone, which is what the user wanted.
    const gone =
      result.ok || (result.failure.source === 'api' && result.failure.code === 'project.not_found');
    if (!gone) {
      this.deleteFailure.set(result.failure);
      return;
    }
    this.announcer.announce(
      this.i18n.t('projects.delete.done', { name: isolate(project.name) }),
      this.owner,
    );
    await this.load();
    this.focus.mainAfterRender();
  }

  private checkName(value: string): FieldProblem | null {
    const trimmed = value.trim();
    if (trimmed === '') return { code: 'validation.empty', params: {} };
    if ([...trimmed].length > NAME_MAX_CODE_POINTS)
      return { code: 'validation.too_long', params: { max: NAME_MAX_CODE_POINTS } };
    return null;
  }

  private async load(): Promise<void> {
    const call = (this.latest += 1);
    const result = await this.api.listProjects({
      limit: this.pageSize,
      offset: this.offset(),
      sort: this.sort(),
    });
    if (call !== this.latest) return;
    if (!result.ok) {
      this.list.set({ kind: 'failed', failure: result.failure });
      return;
    }
    const { items, total } = result.data;
    if (items.length === 0 && total > 0 && this.offset() > 0) {
      // The last project of this page is gone: show the last page that still has projects.
      this.offset.set(Math.floor((total - 1) / this.pageSize) * this.pageSize);
      return;
    }
    this.list.set({ kind: 'ready', data: result.data });
  }
}
