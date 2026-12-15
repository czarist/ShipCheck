import { Injectable, inject } from '@angular/core';
import { I18nService } from './i18n.service';

/**
 * The labels of enum-typed fields of a resource (docs/i18n.md decision 12, rule I18N-11): the severity of a
 * finding, the status and phase of a run, the status and state of a module, the kind of an input. Every key
 * is a literal, so that the i18n check can see it (I18N-07 allows dynamic keys only in the code-mapping
 * service). A value this build does not know, which the contract allows in a minor version, is shown as it
 * is. `engine` and the name of a module by id are open sets: a known id has a label, any other is shown as it is.
 */
@Injectable({ providedIn: 'root' })
export class EnumLabels {
  private readonly i18n = inject(I18nService);

  severity(value: string): string {
    switch (value) {
      case 'critical':
        return this.i18n.t('results.severity.critical');
      case 'high':
        return this.i18n.t('results.severity.high');
      case 'medium':
        return this.i18n.t('results.severity.medium');
      case 'low':
        return this.i18n.t('results.severity.low');
      case 'info':
        return this.i18n.t('results.severity.info');
      default:
        return value;
    }
  }

  runStatus(value: string): string {
    switch (value) {
      case 'queued':
        return this.i18n.t('runs.status.queued');
      case 'running':
        return this.i18n.t('runs.status.running');
      case 'completed':
        return this.i18n.t('runs.status.completed');
      case 'failed':
        return this.i18n.t('runs.status.failed');
      default:
        return value;
    }
  }

  runPhase(value: string): string {
    switch (value) {
      case 'ingesting':
        return this.i18n.t('runs.phase.ingesting');
      case 'analyzing':
        return this.i18n.t('runs.phase.analyzing');
      default:
        return value;
    }
  }

  moduleStatus(value: string): string {
    switch (value) {
      case 'running':
        return this.i18n.t('modules.status.running');
      case 'completed':
        return this.i18n.t('modules.status.completed');
      case 'skipped':
        return this.i18n.t('modules.status.skipped');
      case 'failed':
        return this.i18n.t('modules.status.failed');
      default:
        return value;
    }
  }

  moduleState(value: string): string {
    switch (value) {
      case 'ready':
        return this.i18n.t('modules.state.ready');
      case 'unavailable':
        return this.i18n.t('modules.state.unavailable');
      default:
        return value;
    }
  }

  inputKind(value: string): string {
    switch (value) {
      case 'folder':
        return this.i18n.t('runs.input_kind.folder');
      case 'zip':
        return this.i18n.t('runs.input_kind.zip');
      default:
        return value;
    }
  }

  /** The engine adapter that read the input (`generic` in 0.2); another id is shown as it is. */
  engine(value: string): string {
    return value === 'generic' ? this.i18n.t('runs.engine.generic') : value;
  }

  /** The name of a module by id (`core` in 0.2); another id is shown as it is. */
  moduleName(id: string): string {
    return id === 'core' ? this.i18n.t('modules.name.core') : id;
  }
}
