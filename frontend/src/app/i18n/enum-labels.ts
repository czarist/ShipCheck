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

  /** The name of a module by id (`core` and `build_integrity`); another id is shown as it is. */
  moduleName(id: string): string {
    switch (id) {
      case 'core':
        return this.i18n.t('modules.name.core');
      case 'build_integrity':
        return this.i18n.t('modules.name.build_integrity');
      case 'input_sequence':
        return this.i18n.t('modules.name.input_sequence');
      case 'performance_budget':
        return this.i18n.t('modules.name.performance_budget');
      case 'audio_cues':
        return this.i18n.t('modules.name.audio_cues');
      case 'ui_contrast':
        return this.i18n.t('modules.name.ui_contrast');
      case 'layout_stress':
        return this.i18n.t('modules.name.layout_stress');
      case 'session_stability':
        return this.i18n.t('modules.name.session_stability');
      default:
        return id;
    }
  }

  /** One line about what a module checks; `null` for a module this build has no text for (an open set). */
  moduleDescription(id: string): string | null {
    switch (id) {
      case 'build_integrity':
        return this.i18n.t('modules.description.build_integrity');
      case 'input_sequence':
        return this.i18n.t('modules.description.input_sequence');
      case 'performance_budget':
        return this.i18n.t('modules.description.performance_budget');
      case 'audio_cues':
        return this.i18n.t('modules.description.audio_cues');
      case 'ui_contrast':
        return this.i18n.t('modules.description.ui_contrast');
      case 'layout_stress':
        return this.i18n.t('modules.description.layout_stress');
      case 'session_stability':
        return this.i18n.t('modules.description.session_stability');
      default:
        return null;
    }
  }

  /** `state` of a recording in the Input Sequence result. */
  sequenceState(value: string): string {
    switch (value) {
      case 'ok':
        return this.i18n.t('input_sequence.state.ok');
      case 'empty':
        return this.i18n.t('input_sequence.state.empty');
      case 'invalid':
        return this.i18n.t('input_sequence.state.invalid');
      default:
        return this.i18n.t('input_sequence.state.unknown');
    }
  }

  /** `kind` of a device of a recording. */
  deviceKind(value: string): string {
    switch (value) {
      case 'gamepad':
        return this.i18n.t('input_sequence.device_kind.gamepad');
      case 'keyboard':
        return this.i18n.t('input_sequence.device_kind.keyboard');
      case 'mouse':
        return this.i18n.t('input_sequence.device_kind.mouse');
      default:
        return this.i18n.t('input_sequence.device_kind.unknown');
    }
  }

  /** `type` of a control of a recording. */
  controlType(value: string): string {
    switch (value) {
      case 'axis':
        return this.i18n.t('input_sequence.control_type.axis');
      case 'trigger':
        return this.i18n.t('input_sequence.control_type.trigger');
      case 'button':
        return this.i18n.t('input_sequence.control_type.button');
      default:
        return this.i18n.t('input_sequence.control_type.unknown');
    }
  }

  /** `manifestState` of the Build Integrity result; a value that this build does not know is a generic text. */
  manifestState(value: string): string {
    switch (value) {
      case 'ok':
        return this.i18n.t('integrity.manifest_state.ok');
      case 'missing':
        return this.i18n.t('integrity.manifest_state.missing');
      case 'ambiguous':
        return this.i18n.t('integrity.manifest_state.ambiguous');
      case 'invalid':
        return this.i18n.t('integrity.manifest_state.invalid');
      default:
        return this.i18n.t('integrity.manifest_state.unknown');
    }
  }

  /** The eight statuses of an expected file (the members of `BuildIntegrityStatuses`). */
  fileStatus(value: string): string {
    switch (value) {
      case 'ok':
        return this.i18n.t('integrity.status.ok');
      case 'missing':
        return this.i18n.t('integrity.status.missing');
      case 'optional_missing':
        return this.i18n.t('integrity.status.optional_missing');
      case 'size_mismatch':
        return this.i18n.t('integrity.status.size_mismatch');
      case 'hash_mismatch':
        return this.i18n.t('integrity.status.hash_mismatch');
      case 'case_mismatch':
        return this.i18n.t('integrity.status.case_mismatch');
      case 'skipped':
        return this.i18n.t('integrity.status.skipped');
      case 'unverified':
        return this.i18n.t('integrity.status.unverified');
      default:
        return this.i18n.t('integrity.status.unknown');
    }
  }

  aiReportStatus(value: string): string {
    switch (value) {
      case 'pending':
        return this.i18n.t('ai_report.status.pending');
      case 'ready':
        return this.i18n.t('ai_report.status.ready');
      case 'failed':
        return this.i18n.t('ai_report.status.failed');
      default:
        return this.i18n.t('ai_report.status.unknown');
    }
  }

  /** `failure.status` of an AI report. */
  aiFailureStatus(value: string): string {
    switch (value) {
      case 'disabled':
        return this.i18n.t('ai_report.failure_status.disabled');
      case 'not_configured':
        return this.i18n.t('ai_report.failure_status.not_configured');
      case 'unavailable':
        return this.i18n.t('ai_report.failure_status.unavailable');
      case 'refused':
        return this.i18n.t('ai_report.failure_status.refused');
      case 'timeout':
        return this.i18n.t('ai_report.failure_status.timeout');
      case 'interrupted':
        return this.i18n.t('ai_report.failure_status.interrupted');
      default:
        return this.i18n.t('ai_report.failure_status.unknown');
    }
  }

  /** `failure.cause` of an AI report; a cause that this build does not know is a generic failure, never raw text. */
  aiFailureCause(value: string): string {
    switch (value) {
      case 'disabled':
        return this.i18n.t('ai_report.failure_cause.disabled');
      case 'missing_setting':
        return this.i18n.t('ai_report.failure_cause.missing_setting');
      case 'url_invalid':
        return this.i18n.t('ai_report.failure_cause.url_invalid');
      case 'url_insecure':
        return this.i18n.t('ai_report.failure_cause.url_insecure');
      case 'url_unsafe':
        return this.i18n.t('ai_report.failure_cause.url_unsafe');
      case 'request_too_large':
        return this.i18n.t('ai_report.failure_cause.request_too_large');
      case 'redirect':
        return this.i18n.t('ai_report.failure_cause.redirect');
      case 'http_client_error':
        return this.i18n.t('ai_report.failure_cause.http_client_error');
      case 'http_server_error':
        return this.i18n.t('ai_report.failure_cause.http_server_error');
      case 'rate_limited':
        return this.i18n.t('ai_report.failure_cause.rate_limited');
      case 'network':
        return this.i18n.t('ai_report.failure_cause.network');
      case 'dns':
        return this.i18n.t('ai_report.failure_cause.dns');
      case 'bad_content_type':
        return this.i18n.t('ai_report.failure_cause.bad_content_type');
      case 'bad_encoding':
        return this.i18n.t('ai_report.failure_cause.bad_encoding');
      case 'response_too_large':
        return this.i18n.t('ai_report.failure_cause.response_too_large');
      case 'bad_json':
        return this.i18n.t('ai_report.failure_cause.bad_json');
      case 'empty_answer':
        return this.i18n.t('ai_report.failure_cause.empty_answer');
      case 'cancelled':
        return this.i18n.t('ai_report.failure_cause.cancelled');
      case 'busy':
        return this.i18n.t('ai_report.failure_cause.busy');
      case 'connect_timeout':
        return this.i18n.t('ai_report.failure_cause.connect_timeout');
      case 'read_timeout':
        return this.i18n.t('ai_report.failure_cause.read_timeout');
      case 'total_timeout':
        return this.i18n.t('ai_report.failure_cause.total_timeout');
      case 'internal':
        return this.i18n.t('ai_report.failure_cause.internal');
      default:
        return this.i18n.t('ai_report.failure_cause.unknown');
    }
  }

  /** `state` of a capture in the Performance Budget result. */
  captureState(value: string): string {
    switch (value) {
      case 'ok':
        return this.i18n.t('performance_budget.state.ok');
      case 'empty':
        return this.i18n.t('performance_budget.state.empty');
      case 'invalid':
        return this.i18n.t('performance_budget.state.invalid');
      default:
        return this.i18n.t('performance_budget.state.unknown');
    }
  }

  /** A metric a capture declares (`drawCalls`, `memoryBytes`); another is shown as it is. */
  captureMetric(value: string): string {
    switch (value) {
      case 'drawCalls':
        return this.i18n.t('performance_budget.metric.draw_calls');
      case 'memoryBytes':
        return this.i18n.t('performance_budget.metric.memory_bytes');
      default:
        return value;
    }
  }

  /** `state` of a log in the Audio Cues result. */
  logState(value: string): string {
    switch (value) {
      case 'ok':
        return this.i18n.t('audio_cues.state.ok');
      case 'empty':
        return this.i18n.t('audio_cues.state.empty');
      case 'invalid':
        return this.i18n.t('audio_cues.state.invalid');
      default:
        return this.i18n.t('audio_cues.state.unknown');
    }
  }

  /** `state` of an export in the UI Contrast result. */
  exportState(value: string): string {
    switch (value) {
      case 'ok':
        return this.i18n.t('ui_contrast.state.ok');
      case 'empty':
        return this.i18n.t('ui_contrast.state.empty');
      case 'invalid':
        return this.i18n.t('ui_contrast.state.invalid');
      default:
        return this.i18n.t('ui_contrast.state.unknown');
    }
  }

  /** `state` of an export in the Layout Stress result. */
  layoutState(value: string): string {
    switch (value) {
      case 'ok':
        return this.i18n.t('layout_stress.state.ok');
      case 'empty':
        return this.i18n.t('layout_stress.state.empty');
      case 'invalid':
        return this.i18n.t('layout_stress.state.invalid');
      default:
        return this.i18n.t('layout_stress.state.unknown');
    }
  }

  /** The kind of an element of the Layout Stress result; another value is shown as it is. */
  layoutKind(value: string): string {
    switch (value) {
      case 'button':
        return this.i18n.t('layout_stress.kind.button');
      case 'text':
        return this.i18n.t('layout_stress.kind.text');
      case 'image':
        return this.i18n.t('layout_stress.kind.image');
      case 'container':
        return this.i18n.t('layout_stress.kind.container');
      default:
        return value;
    }
  }

  /** A rule of `issueBits` in the Layout Stress result (docs/layout-stress.md 5.2). */
  layoutIssue(rule: string): string {
    switch (rule) {
      case 'offscreen':
        return this.i18n.t('layout_stress.issue.offscreen');
      case 'outside_viewport':
        return this.i18n.t('layout_stress.issue.outside_viewport');
      case 'outside_safe_area':
        return this.i18n.t('layout_stress.issue.outside_safe_area');
      case 'clipped':
        return this.i18n.t('layout_stress.issue.clipped');
      case 'overlap':
        return this.i18n.t('layout_stress.issue.overlap');
      case 'covered':
        return this.i18n.t('layout_stress.issue.covered');
      case 'too_small':
        return this.i18n.t('layout_stress.issue.too_small');
      case 'text_overflow':
        return this.i18n.t('layout_stress.issue.text_overflow');
      default:
        return rule;
    }
  }

  /** `state` of a log in the Session Stability result. */
  sessionState(value: string): string {
    switch (value) {
      case 'ok':
        return this.i18n.t('session_stability.state.ok');
      case 'empty':
        return this.i18n.t('session_stability.state.empty');
      case 'invalid':
        return this.i18n.t('session_stability.state.invalid');
      default:
        return this.i18n.t('session_stability.state.unknown');
    }
  }

  /** The trend of a resource in the Session Stability result (docs/session-stability.md 4.6); another value is shown as it is. */
  sessionTrend(value: string): string {
    switch (value) {
      case 'growing':
        return this.i18n.t('session_stability.trend.growing');
      case 'step':
        return this.i18n.t('session_stability.trend.step');
      case 'recovered':
        return this.i18n.t('session_stability.trend.recovered');
      case 'plateau':
        return this.i18n.t('session_stability.trend.plateau');
      case 'stable':
        return this.i18n.t('session_stability.trend.stable');
      case 'not_judged':
        return this.i18n.t('session_stability.trend.not_judged');
      default:
        return value;
    }
  }

  /** The kind of a resource of the Session Stability result (`values.resource_kind.*`); another value is shown as it is. */
  resourceKind(value: string): string {
    switch (value) {
      case 'memory':
        return this.i18n.t('values.resource_kind.memory');
      case 'gpu_memory':
        return this.i18n.t('values.resource_kind.gpu_memory');
      case 'handles':
        return this.i18n.t('values.resource_kind.handles');
      case 'threads':
        return this.i18n.t('values.resource_kind.threads');
      case 'objects':
        return this.i18n.t('values.resource_kind.objects');
      case 'other':
        return this.i18n.t('values.resource_kind.other');
      default:
        return value;
    }
  }

  /** A colour-vision mode of the UI Contrast result; another value is shown as it is. */
  visionMode(value: string): string {
    switch (value) {
      case 'protanopia':
        return this.i18n.t('values.vision_mode.protanopia');
      case 'deuteranopia':
        return this.i18n.t('values.vision_mode.deuteranopia');
      case 'tritanopia':
        return this.i18n.t('values.vision_mode.tritanopia');
      default:
        return value;
    }
  }

  /** The size class of a text element (`normal`, `large`); another value is shown as it is. */
  sizeClass(value: string): string {
    switch (value) {
      case 'normal':
        return this.i18n.t('values.size_class.normal');
      case 'large':
        return this.i18n.t('values.size_class.large');
      default:
        return value;
    }
  }
}
