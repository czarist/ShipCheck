import { TestBed } from '@angular/core/testing';
import { describe, expect, it } from 'vitest';
import en from '../../locales/en.json';
import ptBR from '../../locales/pt-BR.json';
import { startI18n } from '../../testing/harness';
import { EnumLabels } from './enum-labels';

describe.each([
  ['en', en],
  ['pt-BR', ptBR],
] as const)('EnumLabels in %s', (tag, catalogue) => {
  const labels = async (): Promise<EnumLabels> => {
    await startI18n({ hint: tag });
    return TestBed.inject(EnumLabels);
  };

  it('labels every value of the enums of the contract from the locale file', async () => {
    const l = await labels();
    for (const value of ['critical', 'high', 'medium', 'low', 'info'] as const)
      expect(l.severity(value)).toBe(catalogue.results.severity[value]);
    for (const value of ['queued', 'running', 'completed', 'failed'] as const)
      expect(l.runStatus(value)).toBe(catalogue.runs.status[value]);
    for (const value of ['ingesting', 'analyzing'] as const)
      expect(l.runPhase(value)).toBe(catalogue.runs.phase[value]);
    for (const value of ['running', 'completed', 'skipped', 'failed'] as const)
      expect(l.moduleStatus(value)).toBe(catalogue.modules.status[value]);
    for (const value of ['ready', 'unavailable'] as const)
      expect(l.moduleState(value)).toBe(catalogue.modules.state[value]);
    for (const value of ['folder', 'zip'] as const)
      expect(l.inputKind(value)).toBe(catalogue.runs.input_kind[value]);
    expect(l.engine('generic')).toBe(catalogue.runs.engine.generic);
    expect(l.moduleName('core')).toBe(catalogue.modules.name.core);
  });

  it('shows a value this build does not know as it is, never an error (a later minor version may add values)', async () => {
    const l = await labels();
    expect(l.severity('catastrophic')).toBe('catastrophic');
    expect(l.runStatus('paused')).toBe('paused');
    expect(l.runPhase('verifying')).toBe('verifying');
    expect(l.moduleStatus('timed_out')).toBe('timed_out');
    expect(l.moduleState('disabled')).toBe('disabled');
    expect(l.inputKind('tar')).toBe('tar');
    expect(l.engine('unity')).toBe('unity');
    expect(l.moduleName('future_module')).toBe('future_module');
    expect(l.moduleDescription('future_module')).toBeNull();
  });
});

describe.each([
  ['en', en],
  ['pt-BR', ptBR],
] as const)('EnumLabels of Input Sequence in %s', (tag, catalogue) => {
  const labels = async (): Promise<EnumLabels> => {
    await startI18n({ hint: tag });
    return TestBed.inject(EnumLabels);
  };

  it('labels the module, what it checks, and every value of its enums from the locale file', async () => {
    const l = await labels();
    expect(l.moduleName('input_sequence')).toBe(catalogue.modules.name.input_sequence);
    expect(l.moduleDescription('input_sequence')).toBe(
      catalogue.modules.description.input_sequence,
    );
    expect(l.moduleDescription('build_integrity')).toBe(
      catalogue.modules.description.build_integrity,
    );
    for (const value of ['ok', 'empty', 'invalid'] as const)
      expect(l.sequenceState(value)).toBe(catalogue.input_sequence.state[value]);
    for (const value of ['gamepad', 'keyboard', 'mouse'] as const)
      expect(l.deviceKind(value)).toBe(catalogue.input_sequence.device_kind[value]);
    for (const value of ['axis', 'trigger', 'button'] as const)
      expect(l.controlType(value)).toBe(catalogue.input_sequence.control_type[value]);
  });

  it('writes a value this build does not know as a generic "unknown" text, never as the raw value', async () => {
    const l = await labels();
    expect(l.sequenceState('half')).toBe(catalogue.input_sequence.state.unknown);
    expect(l.deviceKind('joystick')).toBe(catalogue.input_sequence.device_kind.unknown);
    expect(l.controlType('dial')).toBe(catalogue.input_sequence.control_type.unknown);
  });
});

describe.each([
  ['en', en],
  ['pt-BR', ptBR],
] as const)('EnumLabels of Build Integrity and the AI report in %s', (tag, catalogue) => {
  const labels = async (): Promise<EnumLabels> => {
    await startI18n({ hint: tag });
    return TestBed.inject(EnumLabels);
  };

  it('labels every value of the new enums from the locale file', async () => {
    const l = await labels();
    for (const value of ['ok', 'missing', 'ambiguous', 'invalid'] as const)
      expect(l.manifestState(value)).toBe(catalogue.integrity.manifest_state[value]);
    for (const value of [
      'ok',
      'missing',
      'optional_missing',
      'size_mismatch',
      'hash_mismatch',
      'case_mismatch',
      'skipped',
      'unverified',
    ] as const)
      expect(l.fileStatus(value)).toBe(catalogue.integrity.status[value]);
    for (const value of ['pending', 'ready', 'failed'] as const)
      expect(l.aiReportStatus(value)).toBe(catalogue.ai_report.status[value]);
    for (const value of [
      'disabled',
      'not_configured',
      'unavailable',
      'refused',
      'timeout',
      'interrupted',
    ] as const)
      expect(l.aiFailureStatus(value)).toBe(catalogue.ai_report.failure_status[value]);
    for (const value of Object.keys(catalogue.ai_report.failure_cause).filter(
      (key) => key !== 'unknown',
    ) as (keyof typeof catalogue.ai_report.failure_cause)[])
      expect(l.aiFailureCause(value)).toBe(catalogue.ai_report.failure_cause[value]);
    expect(l.moduleName('build_integrity')).toBe(catalogue.modules.name.build_integrity);
  });

  it('writes a value this build does not know as a generic "unknown" text, never as the raw value', async () => {
    const l = await labels();
    expect(l.manifestState('half')).toBe(catalogue.integrity.manifest_state.unknown);
    expect(l.fileStatus('corrupt')).toBe(catalogue.integrity.status.unknown);
    expect(l.aiReportStatus('queued')).toBe(catalogue.ai_report.status.unknown);
    expect(l.aiFailureStatus('exploded')).toBe(catalogue.ai_report.failure_status.unknown);
    expect(l.aiFailureCause('a_new_cause')).toBe(catalogue.ai_report.failure_cause.unknown);
  });
});

describe.each([
  ['en', en],
  ['pt-BR', ptBR],
] as const)('EnumLabels of Performance Budget in %s', (tag, catalogue) => {
  const labels = async (): Promise<EnumLabels> => {
    await startI18n({ hint: tag });
    return TestBed.inject(EnumLabels);
  };

  it('labels the module, what it checks, the state of a capture and each metric from the locale file', async () => {
    const l = await labels();
    expect(l.moduleName('performance_budget')).toBe(catalogue.modules.name.performance_budget);
    expect(l.moduleDescription('performance_budget')).toBe(
      catalogue.modules.description.performance_budget,
    );
    for (const value of ['ok', 'empty', 'invalid'] as const)
      expect(l.captureState(value)).toBe(catalogue.performance_budget.state[value]);
    expect(l.captureMetric('drawCalls')).toBe(catalogue.performance_budget.metric.draw_calls);
    expect(l.captureMetric('memoryBytes')).toBe(catalogue.performance_budget.metric.memory_bytes);
  });

  it('writes a state this build does not know as a generic "unknown" text, and a metric it does not know as it is', async () => {
    const l = await labels();
    expect(l.captureState('half')).toBe(catalogue.performance_budget.state.unknown);
    expect(l.captureMetric('gpuTimeUs')).toBe('gpuTimeUs');
  });
});

describe.each([
  ['en', en],
  ['pt-BR', ptBR],
] as const)('EnumLabels of Audio Cues in %s', (tag, catalogue) => {
  const labels = async (): Promise<EnumLabels> => {
    await startI18n({ hint: tag });
    return TestBed.inject(EnumLabels);
  };

  it('labels the module, what it checks and the state of a log from the locale file', async () => {
    const l = await labels();
    expect(l.moduleName('audio_cues')).toBe(catalogue.modules.name.audio_cues);
    expect(l.moduleDescription('audio_cues')).toBe(catalogue.modules.description.audio_cues);
    for (const value of ['ok', 'empty', 'invalid'] as const)
      expect(l.logState(value)).toBe(catalogue.audio_cues.state[value]);
  });

  it('writes a state this build does not know as a generic "unknown" text', async () => {
    const l = await labels();
    expect(l.logState('half')).toBe(catalogue.audio_cues.state.unknown);
  });
});

describe.each([
  ['en', en],
  ['pt-BR', ptBR],
] as const)('EnumLabels of UI Contrast in %s', (tag, catalogue) => {
  const labels = async (): Promise<EnumLabels> => {
    await startI18n({ hint: tag });
    return TestBed.inject(EnumLabels);
  };

  it('labels the module, what it checks and the state of an export from the locale file', async () => {
    const l = await labels();
    expect(l.moduleName('ui_contrast')).toBe(catalogue.modules.name.ui_contrast);
    expect(l.moduleDescription('ui_contrast')).toBe(catalogue.modules.description.ui_contrast);
    for (const value of ['ok', 'empty', 'invalid'] as const)
      expect(l.exportState(value)).toBe(catalogue.ui_contrast.state[value]);
  });

  it('writes a state this build does not know as a generic "unknown" text', async () => {
    const l = await labels();
    expect(l.exportState('half')).toBe(catalogue.ui_contrast.state.unknown);
  });

  it('labels the vision modes and the size classes, and shows any other value as it is', async () => {
    const l = await labels();
    for (const value of ['protanopia', 'deuteranopia', 'tritanopia'] as const)
      expect(l.visionMode(value)).toBe(catalogue.values.vision_mode[value]);
    for (const value of ['normal', 'large'] as const)
      expect(l.sizeClass(value)).toBe(catalogue.values.size_class[value]);
    expect(l.visionMode('achromatopsia')).toBe('achromatopsia');
    expect(l.sizeClass('huge')).toBe('huge');
  });
});

describe.each([
  ['en', en],
  ['pt-BR', ptBR],
] as const)('EnumLabels of Layout Stress in %s', (tag, catalogue) => {
  const labels = async (): Promise<EnumLabels> => {
    await startI18n({ hint: tag });
    return TestBed.inject(EnumLabels);
  };

  it('labels the module, what it checks and the state of an export from the locale file', async () => {
    const l = await labels();
    expect(l.moduleName('layout_stress')).toBe(catalogue.modules.name.layout_stress);
    expect(l.moduleDescription('layout_stress')).toBe(catalogue.modules.description.layout_stress);
    for (const value of ['ok', 'empty', 'invalid'] as const)
      expect(l.layoutState(value)).toBe(catalogue.layout_stress.state[value]);
  });

  it('writes a state this build does not know as a generic "unknown" text', async () => {
    const l = await labels();
    expect(l.layoutState('half')).toBe(catalogue.layout_stress.state.unknown);
  });

  it('labels the kinds and the rules of issueBits, and shows any other value as it is', async () => {
    const l = await labels();
    for (const value of ['button', 'text', 'image', 'container'] as const)
      expect(l.layoutKind(value)).toBe(catalogue.layout_stress.kind[value]);
    for (const value of [
      'offscreen',
      'outside_viewport',
      'outside_safe_area',
      'clipped',
      'overlap',
      'covered',
      'too_small',
      'text_overflow',
    ] as const)
      expect(l.layoutIssue(value)).toBe(catalogue.layout_stress.issue[value]);
    expect(l.layoutKind('hologram')).toBe('hologram');
    expect(l.layoutIssue('teleported')).toBe('teleported');
  });
});

describe.each([
  ['en', en],
  ['pt-BR', ptBR],
] as const)('EnumLabels of Session Stability in %s', (tag, catalogue) => {
  const labels = async (): Promise<EnumLabels> => {
    await startI18n({ hint: tag });
    return TestBed.inject(EnumLabels);
  };

  it('labels the module, what it checks and the state of a log from the locale file', async () => {
    const l = await labels();
    expect(l.moduleName('session_stability')).toBe(catalogue.modules.name.session_stability);
    expect(l.moduleDescription('session_stability')).toBe(
      catalogue.modules.description.session_stability,
    );
    for (const value of ['ok', 'empty', 'invalid'] as const)
      expect(l.sessionState(value)).toBe(catalogue.session_stability.state[value]);
    expect(l.sessionState('half')).toBe(catalogue.session_stability.state.unknown);
  });

  it('labels the six trends and the six kinds, and shows any other value as it is', async () => {
    const l = await labels();
    for (const value of [
      'growing',
      'step',
      'recovered',
      'plateau',
      'stable',
      'not_judged',
    ] as const)
      expect(l.sessionTrend(value)).toBe(catalogue.session_stability.trend[value]);
    for (const value of ['memory', 'gpu_memory', 'handles', 'threads', 'objects', 'other'] as const)
      expect(l.resourceKind(value)).toBe(catalogue.values.resource_kind[value]);
    expect(l.sessionTrend('soaring')).toBe('soaring');
    expect(l.resourceKind('disk')).toBe('disk');
  });
});
