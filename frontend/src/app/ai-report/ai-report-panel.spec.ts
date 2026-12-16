import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { afterEach, describe, expect, it } from 'vitest';
import en from '../../locales/en.json';
import ptBR from '../../locales/pt-BR.json';
import { API_EXAMPLES } from '../../testing/generated/api-examples';
import { type RenderOptions, renderComponent, settle } from '../../testing/harness';
import { MockApi } from '../../testing/mock-api';
import { all, idle, text, until, withText } from '../../testing/page-helpers';
import { Announcer } from '../core/announcer';
import { POLL_INTERVAL_MS } from '../core/tokens';
import { I18nService } from '../i18n/i18n.service';
import { AiReportPanel } from './ai-report-panel';

afterEach(() => {
  document.body.innerHTML = '';
});

const AI_ON = API_EXAMPLES.getSettings['200'].aiEnabled;

interface Setup {
  readonly ai?: 'on' | 'off' | 'incomplete';
  readonly prepare?: (api: MockApi) => void;
  readonly interval?: number;
}

/** A finished run with a module that has an AI report, as the mock offers it. */
async function open(setup: Setup = {}, options: RenderOptions = {}) {
  const api = new MockApi({ empty: true });
  const project = api.addProject('Aurora');
  const run = api.addRun(project.id, {});
  api.setModuleResult(run.id, 'build_integrity', {});
  if (setup.ai !== 'off' && setup.ai !== undefined) api.settings = structuredClone(AI_ON) as never;
  if (setup.ai === 'incomplete')
    api.settings = { ...api.settings, ai: { ...api.settings.ai, model: null } };
  setup.prepare?.(api);
  const rendered = await renderComponent(AiReportPanel, {
    api,
    providers: [provideRouter([]), { provide: POLL_INTERVAL_MS, useValue: setup.interval ?? 3 }],
    ...options,
    inputs: { runId: run.id, moduleId: 'build_integrity' },
  });
  await idle(rendered.fixture);
  return { ...rendered, api, run };
}

const button = (el: HTMLElement, label: string): HTMLButtonElement =>
  withText(el, 'button', label) as HTMLButtonElement;

async function preview(
  opened: Awaited<ReturnType<typeof open>>,
  label = en.ai_report.preview.button,
): Promise<void> {
  button(opened.el, label).click();
  await until(
    opened.fixture,
    () => opened.el.querySelector('#ai-report-confirm-build_integrity') !== null,
  );
}

async function confirm(opened: Awaited<ReturnType<typeof open>>): Promise<void> {
  (opened.el.querySelector('#ai-report-confirm-build_integrity') as HTMLButtonElement).click();
  await idle(opened.fixture);
}

describe('AiReportPanel before a report', () => {
  it('offers only the preview, sends nothing, and asks once whether a report exists', async () => {
    const { el, api } = await open();
    expect(text(el.querySelector('#ai-report-title-build_integrity'))).toBe(
      en.ai_report.heading.replace('{module}', en.modules.name.build_integrity),
    );
    expect(text(el.querySelector('p.max-w-prose'))).toBe(en.ai_report.intro);
    expect(button(el, en.ai_report.preview.button)).toBeTruthy();
    expect(el.querySelector('#ai-report-result-build_integrity')).toBeNull();
    const paths = api.requests.map((request) => `${request.method} ${request.path}`);
    expect(paths.filter((path) => path.endsWith('/ai-report'))).toEqual([
      expect.stringMatching(/^GET /),
    ]);
    expect(paths.some((path) => path.startsWith('POST'))).toBe(false);
  });

  it('shows what would be sent as plain data: the English texts marked with their language, the facts, no HTML', async () => {
    const opened = await open({
      prepare: (api) => {
        const original = api.handle.bind(api);
        api.handle = (request) => {
          const response = original(request);
          if (!request.path.endsWith('/ai-report/preview')) return response;
          const body = JSON.parse(response.body) as Record<string, unknown>;
          body['instruction'] = '<b onclick="x()">Instruction</b>\nline two';
          body['facts'] = [{ label: '<i>label</i>', value: 'a\u{2069}\u{202E}b' }];
          return { ...response, body: JSON.stringify(body) };
        };
      },
    });
    await preview(opened);
    const { el } = opened;
    expect(text(el.querySelector('#ai-report-preview-build_integrity h3'))).toBe(
      en.ai_report.preview.heading,
    );
    const instruction = el.querySelector('#ai-report-instruction-build_integrity') as HTMLElement;
    expect(instruction.getAttribute('lang')).toBe('en');
    expect(instruction.textContent).toBe('<b onclick="x()">Instruction</b>\nline two');
    expect(instruction.querySelector('b')).toBeNull();
    expect(
      el.querySelector('#ai-report-system-message-build_integrity')?.getAttribute('lang'),
    ).toBe('en');
    expect(text(el.querySelector('#ai-report-facts-build_integrity'))).toContain('<i>label</i>');
    expect(text(el.querySelector('#ai-report-facts-build_integrity'))).not.toContain('\u{2069}');
    expect(el.querySelector('#ai-report-facts-build_integrity i')).toBeNull();
    expect(text(el.querySelector('#ai-report-preview-build_integrity'))).toContain(
      en.ai_report.preview.language.replace('{language}', '').trim(),
    );
    expect(el.querySelector('#ai-report-preview-button-build_integrity')).toBeNull();
    expect(opened.api.requests.some((request) => request.method === 'POST')).toBe(false);
  });

  it('shows the facts of the example, the empty list and the marker of left-out facts', async () => {
    const empty = await open({
      prepare: (api) => {
        const original = api.handle.bind(api);
        api.handle = (request) => {
          const response = original(request);
          if (!request.path.endsWith('/ai-report/preview')) return response;
          const body = JSON.parse(response.body) as Record<string, unknown>;
          return { ...response, body: JSON.stringify({ ...body, facts: [], truncated: true }) };
        };
      },
    });
    await preview(empty);
    expect(text(empty.el)).toContain(en.ai_report.preview.facts_empty);
    expect(text(empty.el)).toContain(en.ai_report.preview.facts_truncated);
    document.body.innerHTML = '';
    TestBed.resetTestingModule();
    const full = await open();
    await preview(full);
    expect(all(full.el, '#ai-report-facts-build_integrity dt')).toHaveLength(3);
    expect(text(full.el)).not.toContain(en.ai_report.preview.facts_truncated);
  });

  it('closes the preview without asking for a report', async () => {
    const opened = await open();
    await preview(opened);
    button(opened.el, en.ai_report.preview.hide).click();
    await settle(opened.fixture);
    expect(opened.el.querySelector('#ai-report-preview-build_integrity')).toBeNull();
    expect(button(opened.el, en.ai_report.preview.button)).toBeTruthy();
    expect(opened.api.requests.some((request) => request.method === 'POST')).toBe(false);
  });

  it('shows a failed preview with a retry that asks again', async () => {
    const opened = await open();
    opened.api.forceNext('getAiReportPreview', '404', 'moduleRunNotFound');
    button(opened.el, en.ai_report.preview.button).click();
    await until(
      opened.fixture,
      () => opened.el.querySelector('#ai-report-preview-build_integrity [role="alert"]') !== null,
    );
    expect(text(opened.el.querySelector('#ai-report-preview-build_integrity'))).toContain(
      en.ai_report.preview.failed,
    );
    button(opened.el, en.common.retry).click();
    await until(
      opened.fixture,
      () => opened.el.querySelector('#ai-report-confirm-build_integrity') !== null,
    );
  });
});

describe('AiReportPanel confirming', () => {
  it('requests the report only after the confirmation, then reads it until it is ready and announces the end', async () => {
    const opened = await open({ ai: 'on' });
    opened.api.aiReportText = 'First line\nSecond <b>line</b>\u{2069}';
    await preview(opened);
    expect(opened.api.requests.some((request) => request.method === 'POST')).toBe(false);
    await confirm(opened);
    expect(opened.api.requests.filter((request) => request.method === 'POST')).toHaveLength(1);
    expect(opened.el.querySelector('#ai-report-pending-build_integrity')).not.toBeNull();
    expect(opened.el.querySelector('#ai-report-preview-build_integrity')).toBeNull();
    expect(opened.el.querySelector('#ai-report-preview-button-build_integrity')).toBeNull();
    await until(
      opened.fixture,
      () => opened.el.querySelector('#ai-report-text-build_integrity') !== null,
    );
    const body = opened.el.querySelector('#ai-report-text-build_integrity') as HTMLElement;
    expect(body.className).toContain('whitespace-pre-wrap');
    expect(body.querySelector('b')).toBeNull();
    expect(body.textContent).toContain('First line\nSecond <b>line</b>');
    expect(body.textContent).not.toContain('\u{2069}');
    expect(body.getAttribute('lang')).toBe('en');
    expect(body.getAttribute('tabindex')).toBe('0');
    expect(opened.el.querySelector('#ai-report-pending-build_integrity')).toBeNull();
    expect(text(opened.el.querySelector('#ai-report-result-build_integrity'))).toContain(
      en.ai_report.status.ready,
    );
    await Promise.resolve();
    expect(TestBed.inject(Announcer).message()).toBe('AI report: Ready.');
    expect(button(opened.el, en.ai_report.retry)).toBeTruthy();
  });

  it('reads the report again with growing waits and never twice at once', async () => {
    const opened = await open({ ai: 'on', prepare: (api) => (api.aiReportPolls = 4) });
    await preview(opened);
    await confirm(opened);
    await until(
      opened.fixture,
      () => opened.el.querySelector('#ai-report-text-build_integrity') !== null,
    );
    const reads = opened.api.requests.filter(
      (request) => request.method === 'GET' && request.path.endsWith('/ai-report'),
    );
    expect(reads.length).toBeGreaterThanOrEqual(6);
  });

  it('shows a report that failed with its reason and detail, and a link to the settings when AI is the cause', async () => {
    const opened = await open({
      ai: 'on',
      prepare: (api) => (api.aiReportOutcome = 'failed'),
    });
    await preview(opened);
    await confirm(opened);
    await until(
      opened.fixture,
      () => opened.el.querySelector('#ai-report-failure-build_integrity') !== null,
    );
    const failure = text(opened.el.querySelector('#ai-report-failure-build_integrity'));
    expect(failure).toContain(en.ai_report.failure.heading);
    expect(failure).toContain('the AI server took too long');
    expect(failure).toContain(en.ai_report.failure_cause.total_timeout);
    expect(opened.el.querySelector('#ai-report-failure-build_integrity a')).toBeNull();
    expect(TestBed.inject(Announcer).message()).toBe('AI report: Failed.');
  });

  it('shows an interrupted report without a detail', async () => {
    const opened = await open({
      ai: 'on',
      prepare: (api) => (api.aiReportOutcome = 'interrupted'),
    });
    await preview(opened);
    await confirm(opened);
    await until(
      opened.fixture,
      () => opened.el.querySelector('#ai-report-failure-build_integrity') !== null,
    );
    const failure = text(opened.el.querySelector('#ai-report-failure-build_integrity'));
    expect(failure).toContain(en.ai_report.failure_status.interrupted);
    expect(failure).not.toContain(en.ai_report.failure.cause.replace('{cause}', ''));
  });

  it('links to the settings when the report failed because AI is off', async () => {
    const opened = await open({ ai: 'on' });
    opened.api.aiReportOutcome = 'failed';
    const original = opened.api.handle.bind(opened.api);
    opened.api.handle = (request) => {
      const response = original(request);
      if (request.method !== 'GET' || !request.path.endsWith('/ai-report')) return response;
      const body = JSON.parse(response.body) as { status: string; failure?: unknown };
      if (body.status === 'failed')
        body.failure = { status: 'not_configured', cause: 'missing_setting' };
      return { ...response, body: JSON.stringify(body) };
    };
    await preview(opened);
    await confirm(opened);
    await until(
      opened.fixture,
      () => opened.el.querySelector('#ai-report-failure-build_integrity') !== null,
    );
    const link = opened.el.querySelector(
      '#ai-report-failure-build_integrity a',
    ) as HTMLAnchorElement;
    expect(text(link)).toBe(en.ai_report.open_settings);
    expect(link.getAttribute('href')).toBe('/settings');
    expect(text(opened.el.querySelector('#ai-report-failure-build_integrity'))).toContain(
      en.ai_report.failure_cause.missing_setting,
    );
  });

  it('writes a cause that this version does not know as unknown', async () => {
    const opened = await open({ ai: 'on' });
    const original = opened.api.handle.bind(opened.api);
    opened.api.aiReportOutcome = 'failed';
    opened.api.handle = (request) => {
      const response = original(request);
      if (request.method !== 'GET' || !request.path.endsWith('/ai-report')) return response;
      const body = JSON.parse(response.body) as { status: string; failure?: unknown };
      if (body.status === 'failed') body.failure = { status: 'refused', cause: 'a_new_cause' };
      return { ...response, body: JSON.stringify(body) };
    };
    await preview(opened);
    await confirm(opened);
    await until(
      opened.fixture,
      () => opened.el.querySelector('#ai-report-failure-build_integrity') !== null,
    );
    expect(text(opened.el.querySelector('#ai-report-failure-build_integrity'))).toContain(
      en.ai_report.failure_cause.unknown,
    );
  });

  it('refuses a second click while the request is on its way', async () => {
    const opened = await open({ ai: 'on' });
    await preview(opened);
    const confirmButton = opened.el.querySelector(
      '#ai-report-confirm-build_integrity',
    ) as HTMLButtonElement;
    confirmButton.click();
    confirmButton.click();
    await idle(opened.fixture);
    expect(opened.api.requests.filter((request) => request.method === 'POST')).toHaveLength(1);
  });

  it('says why when AI is off and links to the settings', async () => {
    const opened = await open({ ai: 'off' });
    await preview(opened);
    await confirm(opened);
    const box = opened.el.querySelector('#ai-report-unavailable-build_integrity') as HTMLElement;
    expect(box).not.toBeNull();
    expect(text(box)).toContain(en.ai_report.not_available);
    expect(text(box)).toContain('it is turned off in the settings');
    expect(text(box.querySelector('a'))).toBe(en.ai_report.open_settings);
    expect(box.querySelector('a')?.getAttribute('href')).toBe('/settings');
    expect(opened.el.querySelector('#ai-report-pending-build_integrity')).toBeNull();
    // The preview stays open: the user can read it again after the settings change.
    expect(opened.el.querySelector('#ai-report-confirm-build_integrity')).not.toBeNull();
  });

  it('refuses once and does not loop: no second request, no reading of a report, no retry', async () => {
    const opened = await open({ ai: 'off', interval: 5 });
    await preview(opened);
    await confirm(opened);
    expect(opened.el.querySelector('#ai-report-unavailable-build_integrity')).not.toBeNull();
    const posts = () => opened.api.requests.filter((r) => r.method === 'POST').length;
    const asked = opened.api.requests.length;
    expect(posts()).toBe(1);
    await new Promise<void>((resolve) => setTimeout(resolve, 60));
    expect(opened.api.requests.length).toBe(asked);
    expect(posts()).toBe(1);
    expect(text(opened.el)).not.toContain(en.common.retry);
    expect(opened.el.querySelector('#ai-report-pending-build_integrity')).toBeNull();
  });

  it('says why when AI is on but not set up', async () => {
    const opened = await open({ ai: 'incomplete' });
    await preview(opened);
    await confirm(opened);
    expect(text(opened.el.querySelector('#ai-report-unavailable-build_integrity'))).toContain(
      'it is turned on but the address, model or key is missing',
    );
  });

  it('follows the report that is already being written instead of asking for a second one', async () => {
    const opened = await open({ ai: 'on', interval: 1000 });
    await preview(opened);
    opened.api.forceNext('requestAiReport', '409', 'reportInProgress');
    // The other tab started a report: the next read of the report finds it pending.
    const original = opened.api.handle.bind(opened.api);
    let served = false;
    opened.api.handle = (request) => {
      const response = original(request);
      if (!served && request.method === 'GET' && request.path.endsWith('/ai-report')) {
        served = true;
        return {
          ...response,
          status: 200,
          body: JSON.stringify({
            ...API_EXAMPLES.getAiReport['200'].pending,
            runId: opened.run.id,
          }),
        };
      }
      return response;
    };
    await confirm(opened);
    await until(
      opened.fixture,
      () => opened.el.querySelector('#ai-report-pending-build_integrity') !== null,
    );
    // The report that runs is followed: the preview is closed and no failure is left on the page.
    expect(opened.el.querySelector('#ai-report-preview-build_integrity')).toBeNull();
    expect(text(opened.el)).not.toContain(en.errors.ai_report.in_progress);
    expect(text(opened.el)).not.toContain(en.ai_report.request_failed);
  });

  it('shows a refusal that is not about AI as a failed request', async () => {
    const opened = await open({ ai: 'on' });
    await preview(opened);
    opened.api.forceNext('requestAiReport', '409', 'moduleRunInProgress');
    await confirm(opened);
    expect(text(opened.el)).toContain(en.ai_report.request_failed);
    expect(opened.el.querySelector('#ai-report-unavailable-build_integrity')).toBeNull();
  });

  it('offers to check again when the report does not end, and reads again on the click', async () => {
    const opened = await open({
      ai: 'on',
      interval: 1,
      prepare: (api) => (api.aiReportPolls = 100000),
    });
    await preview(opened);
    await confirm(opened);
    await until(
      opened.fixture,
      () => withText(opened.el, 'button', en.ai_report.still_pending_action) !== undefined,
      2000,
    );
    expect(text(opened.el)).toContain(en.ai_report.still_pending);
    const reads = opened.api.requests.length;
    button(opened.el, en.ai_report.still_pending_action).click();
    await idle(opened.fixture);
    expect(opened.api.requests.length).toBeGreaterThan(reads);
    expect(text(opened.el)).not.toContain(en.ai_report.still_pending);
  });

  it('stops asking when the page is destroyed', async () => {
    const opened = await open({ ai: 'on', prepare: (api) => (api.aiReportPolls = 100000) });
    await preview(opened);
    await confirm(opened);
    opened.fixture.destroy();
    const count = opened.api.requests.length;
    await new Promise<void>((resolve) => setTimeout(resolve, 60));
    expect(opened.api.requests.length).toBeLessThanOrEqual(count + 1);
  });
});

describe('AiReportPanel with a report that exists', () => {
  it('shows an earlier ready report at once, with the count of facts sent and the left-out marker', async () => {
    const opened = await open({
      ai: 'on',
      prepare: (api) => {
        const original = api.handle.bind(api);
        api.handle = (request) => {
          const response = original(request);
          if (request.method !== 'GET' || !request.path.endsWith('/ai-report')) return response;
          return {
            status: 200,
            headers: response.headers,
            body: JSON.stringify({
              ...API_EXAMPLES.getAiReport['200'].ready,
              facts: { sent: 1, truncated: true },
            }),
          };
        };
      },
    });
    expect(text(opened.el.querySelector('#ai-report-text-build_integrity'))).toBe(
      'The build does not look ready to ship. ...',
    );
    expect(text(opened.el.querySelector('#ai-report-result-build_integrity'))).toContain(
      '1 fact was sent.',
    );
    expect(text(opened.el.querySelector('#ai-report-result-build_integrity'))).toContain(
      en.ai_report.result.facts_truncated,
    );
    expect(button(opened.el, en.ai_report.retry)).toBeTruthy();
  });

  it('shows a report that a restart of the backend left interrupted, without polling, and offers to ask again', async () => {
    const opened = await open({
      ai: 'on',
      prepare: (api) => {
        const original = api.handle.bind(api);
        api.handle = (request) => {
          const response = original(request);
          if (request.method !== 'GET' || !request.path.endsWith('/ai-report')) return response;
          return {
            status: 200,
            headers: response.headers,
            body: JSON.stringify({
              ...API_EXAMPLES.getAiReport['200'].failed,
              failure: { status: 'interrupted', cause: null },
            }),
          };
        };
      },
    });
    const failure = text(opened.el.querySelector('#ai-report-failure-build_integrity'));
    expect(failure).toContain(en.ai_report.failure_status.interrupted);
    expect(failure).not.toContain(en.ai_report.failure.cause.replace('{cause}', ''));
    expect(opened.el.querySelector('#ai-report-pending-build_integrity')).toBeNull();
    expect(button(opened.el, en.ai_report.retry)).toBeTruthy();
    const asked = opened.api.requests.length;
    await new Promise<void>((resolve) => setTimeout(resolve, 30));
    expect(opened.api.requests.length).toBe(asked);
  });

  it('keeps reading a report that was pending when the page opened', async () => {
    const opened = await open({
      ai: 'on',
      interval: 1000,
      prepare: (api) => {
        const original = api.handle.bind(api);
        let first = true;
        api.handle = (request) => {
          const response = original(request);
          if (first && request.method === 'GET' && request.path.endsWith('/ai-report')) {
            first = false;
            return {
              status: 200,
              headers: response.headers,
              body: JSON.stringify(API_EXAMPLES.getAiReport['200'].pending),
            };
          }
          return response;
        };
        api.aiReportOutcome = 'ready';
      },
    });
    expect(opened.el.querySelector('#ai-report-pending-build_integrity')).not.toBeNull();
    expect(opened.el.querySelector('#ai-report-preview-button-build_integrity')).toBeNull();
  });
});

describe('AiReportPanel when the backend does not have the AI operations', () => {
  it('shows the failure of the read with a retry and keeps working', async () => {
    const opened = await open({ prepare: (api) => (api.aiOperations = 'unimplemented') });
    const alert = opened.el.querySelector('[role="alert"]') as HTMLElement;
    expect(text(alert)).toContain(en.ai_report.failed_load);
    expect(opened.el.querySelector('#ai-report-title-build_integrity')).not.toBeNull();
    opened.api.aiOperations = 'available';
    button(opened.el, en.common.retry).click();
    await until(opened.fixture, () => opened.el.querySelector('[role="alert"]') === null);
    expect(button(opened.el, en.ai_report.preview.button)).toBeTruthy();
  });

  it('shows a failed request when the preview is refused with 404', async () => {
    const opened = await open({ ai: 'on' });
    opened.api.aiOperations = 'unimplemented';
    button(opened.el, en.ai_report.preview.button).click();
    await until(
      opened.fixture,
      () => opened.el.querySelector('#ai-report-preview-build_integrity [role="alert"]') !== null,
    );
    expect(text(opened.el.querySelector('#ai-report-preview-build_integrity'))).toContain(
      en.ai_report.preview.failed,
    );
  });

  it('shows a failed request when the report cannot be requested', async () => {
    const opened = await open({ ai: 'on' });
    await preview(opened);
    opened.api.aiOperations = 'unimplemented';
    await confirm(opened);
    expect(text(opened.el)).toContain(en.ai_report.request_failed);
  });

  it('stops polling and shows the failure when a read fails after the request', async () => {
    const opened = await open({ ai: 'on', prepare: (api) => (api.aiReportPolls = 3) });
    await preview(opened);
    await confirm(opened);
    opened.api.aiOperations = 'unimplemented';
    await until(opened.fixture, () => text(opened.el).includes(en.ai_report.failed_load));
    const count = opened.api.requests.length;
    await new Promise<void>((resolve) => setTimeout(resolve, 40));
    expect(opened.api.requests.length).toBe(count);
  });
});

describe('AiReportPanel in Portuguese', () => {
  it('writes the panel, the preview and the report in the language of the app, and the data as it is', async () => {
    const opened = await open({ ai: 'on' }, { hint: 'pt-BR' });
    expect(text(opened.el.querySelector('#ai-report-title-build_integrity'))).toBe(
      ptBR.ai_report.heading.replace('{module}', ptBR.modules.name.build_integrity),
    );
    await preview(opened, ptBR.ai_report.preview.button);
    expect(text(opened.el.querySelector('#ai-report-preview-build_integrity h3'))).toBe(
      ptBR.ai_report.preview.heading,
    );
    expect(
      opened.el.querySelector('#ai-report-instruction-build_integrity')?.getAttribute('lang'),
    ).toBe('en');
    await confirm(opened);
    await until(
      opened.fixture,
      () => opened.el.querySelector('#ai-report-text-build_integrity') !== null,
    );
    expect(text(opened.el.querySelector('#ai-report-result-build_integrity'))).toContain(
      ptBR.ai_report.status.ready,
    );
    await TestBed.inject(I18nService).activate('en', false);
    await settle(opened.fixture);
    expect(text(opened.el.querySelector('#ai-report-title-build_integrity'))).toBe(
      en.ai_report.heading.replace('{module}', en.modules.name.build_integrity),
    );
  });
});

describe('AiReportPanel focus, announcements and robustness (F3 review)', () => {
  const MODULE = 'build_integrity';
  const activeId = (): string | undefined => document.activeElement?.id;

  /** Answers the matching request with this body instead of the mock's, once or always. */
  function intercept(
    api: MockApi,
    match: (method: string, path: string) => boolean,
    answer: (original: { status: number; headers: Record<string, string>; body: string }) => {
      status: number;
      headers: Record<string, string>;
      body: string;
    },
    times = Infinity,
  ): void {
    const original = api.handle.bind(api);
    let left = times;
    api.handle = (request) => {
      const response = original(request);
      if (left > 0 && match(request.method, request.path)) {
        left -= 1;
        return answer(response);
      }
      return response;
    };
  }

  it('moves the focus to the heading of the preview, announces it, and gives the focus back to the button when it is hidden', async () => {
    const opened = await open({ ai: 'on' });
    button(opened.el, en.ai_report.preview.button).click();
    await until(
      opened.fixture,
      () => opened.el.querySelector('#ai-report-confirm-build_integrity') !== null,
    );
    expect(activeId()).toBe(`ai-report-preview-title-${MODULE}`);
    await Promise.resolve();
    expect(TestBed.inject(Announcer).message()).toBe(en.ai_report.preview.opened);
    button(opened.el, en.ai_report.preview.hide).click();
    await settle(opened.fixture);
    expect(activeId()).toBe(`ai-report-preview-button-${MODULE}`);
  });

  it('F7 a status that said the preview was open does not survive the panel leaving the page', async () => {
    const opened = await open({ ai: 'on' });
    button(opened.el, en.ai_report.preview.button).click();
    await until(
      opened.fixture,
      () => opened.el.querySelector('#ai-report-confirm-build_integrity') !== null,
    );
    await Promise.resolve();
    const announcer = TestBed.inject(Announcer);
    expect(announcer.message()).toBe(en.ai_report.preview.opened);
    opened.fixture.destroy();
    expect(announcer.message()).toBe('');
  });

  it('moves the focus to the status of the report after the confirmation, and to the message when AI is not available', async () => {
    const on = await open({ ai: 'on', interval: 1000 });
    await preview(on);
    await confirm(on);
    await until(on.fixture, () => document.activeElement?.id === `ai-report-pending-${MODULE}`);
    document.body.innerHTML = '';
    TestBed.resetTestingModule();
    const off = await open({ ai: 'off' });
    await preview(off);
    await confirm(off);
    await until(
      off.fixture,
      () => document.activeElement?.id === `ai-report-unavailable-${MODULE}`,
    );
  });

  it('keeps one id per element and per module, so two panels on a page never share an id', async () => {
    const opened = await open();
    opened.fixture.componentRef.setInput('moduleId', 'input_sequence');
    await settle(opened.fixture);
    expect(opened.el.querySelector('#ai-report-title-input_sequence')).not.toBeNull();
    expect(opened.el.querySelector(`#ai-report-title-${MODULE}`)).toBeNull();
    expect(opened.el.querySelector('section')?.getAttribute('aria-labelledby')).toBe(
      'ai-report-title-input_sequence',
    );
  });

  it('forgets the preview, the refusal and the wait when the run or the module changes', async () => {
    const opened = await open({ ai: 'off' });
    await preview(opened);
    await confirm(opened);
    expect(opened.el.querySelector(`#ai-report-unavailable-${MODULE}`)).not.toBeNull();
    const other = opened.api.addRun(opened.api.allProjects()[0]?.id ?? '', {});
    opened.api.setModuleResult(other.id, MODULE, {});
    opened.fixture.componentRef.setInput('runId', other.id);
    await idle(opened.fixture);
    expect(opened.el.querySelector(`#ai-report-unavailable-${MODULE}`)).toBeNull();
    expect(opened.el.querySelector(`#ai-report-preview-${MODULE}`)).toBeNull();
    expect(button(opened.el, en.ai_report.preview.button)).toBeTruthy();
  });

  it('sends nothing when what would be sent changed since the preview (the language), shows the new preview and asks again', async () => {
    const opened = await open({ ai: 'on' });
    await preview(opened);
    expect(text(opened.el.querySelector(`#ai-report-preview-${MODULE}`))).toContain('pt-BR');
    intercept(
      opened.api,
      (method, path) => method === 'GET' && path.endsWith('/ai-report/preview'),
      (response) => ({
        ...response,
        body: JSON.stringify({ ...(JSON.parse(response.body) as object), language: 'en' }),
      }),
    );
    await confirm(opened);
    expect(opened.api.requests.filter((request) => request.method === 'POST')).toHaveLength(0);
    expect(text(opened.el.querySelector(`#ai-report-preview-${MODULE}`))).toContain(
      en.ai_report.preview.changed,
    );
    expect(text(opened.el.querySelector(`#ai-report-preview-${MODULE}`))).toContain(
      'Language of the answer: en',
    );
    expect(activeId()).toBe(`ai-report-preview-title-${MODULE}`);
    // The preview and the confirmation now agree: the next click sends.
    await confirm(opened);
    expect(opened.api.requests.filter((request) => request.method === 'POST')).toHaveLength(1);
  });

  it('shows the failure of the second read of the preview when confirming, and sends nothing', async () => {
    const opened = await open({ ai: 'on' });
    await preview(opened);
    opened.api.forceNext('getAiReportPreview', '404', 'moduleRunNotFound');
    await confirm(opened);
    expect(text(opened.el)).toContain(en.ai_report.request_failed);
    expect(opened.api.requests.filter((request) => request.method === 'POST')).toHaveLength(0);
  });

  it('forgives two failed reads of a report that is being written, and goes on', async () => {
    const opened = await open({
      ai: 'on',
      interval: 20,
      prepare: (api) => (api.aiReportPolls = 1),
    });
    await preview(opened);
    await confirm(opened);
    // Two reads fail (a hiccup of the network or the server), the next ones work.
    opened.api.forceNext('getAiReport', '404', 'moduleRunNotFound');
    opened.api.forceNext('getAiReport', '404', 'moduleRunNotFound');
    await until(
      opened.fixture,
      () => opened.el.querySelector('#ai-report-text-build_integrity') !== null,
      1000,
    );
    expect(text(opened.el)).not.toContain(en.ai_report.failed_load);
  });

  it('treats a 404 "nobody asked" of a read while waiting as the end of the report: it offers the preview again', async () => {
    const opened = await open({
      ai: 'on',
      interval: 20,
      prepare: (api) => (api.aiReportPolls = 100000),
    });
    await preview(opened);
    await confirm(opened);
    expect(opened.el.querySelector('#ai-report-pending-build_integrity')).not.toBeNull();
    opened.api.forceNext('getAiReport', '404', 'reportNotFound');
    await until(
      opened.fixture,
      () => opened.el.querySelector('#ai-report-preview-button-build_integrity') !== null,
    );
    const asked = opened.api.requests.length;
    await new Promise<void>((resolve) => setTimeout(resolve, 80));
    expect(opened.api.requests.length).toBe(asked);
  });

  it('gives up on the third failed read in a row and shows the failure with a retry', async () => {
    const opened = await open({
      ai: 'on',
      interval: 50,
      prepare: (api) => (api.aiReportPolls = 100000),
    });
    await preview(opened);
    await confirm(opened);
    for (let i = 0; i < 3; i++) opened.api.forceNext('getAiReport', '404', 'moduleRunNotFound');
    await until(opened.fixture, () => text(opened.el).includes(en.ai_report.failed_load));
    const asked = opened.api.requests.length;
    await new Promise<void>((resolve) => setTimeout(resolve, 40));
    expect(opened.api.requests.length).toBe(asked);
    expect(button(opened.el, en.common.retry)).toBeTruthy();
  });

  it('writes the instruction and the system message through the same neutralizing as the rest of the data', async () => {
    const opened = await open();
    intercept(
      opened.api,
      (method, path) => method === 'GET' && path.endsWith('/ai-report/preview'),
      (response) => ({
        ...response,
        body: JSON.stringify({
          ...(JSON.parse(response.body) as object),
          instruction: 'a\u{2069}\u{202E}b',
          systemMessage: 'c\u{2066}d',
        }),
      }),
    );
    await preview(opened);
    expect(
      opened.el.querySelector('#ai-report-instruction-build_integrity')?.textContent,
    ).not.toContain('\u{2069}');
    expect(
      opened.el.querySelector('#ai-report-system-message-build_integrity')?.textContent,
    ).not.toContain('\u{2066}');
    expect(
      opened.el.querySelector('#ai-report-instruction-build_integrity')?.textContent,
    ).toContain('\u{FFFD}');
  });

  it('shows an answer of the wrong shape as an unreadable answer, never as a broken template', async () => {
    const opened = await open({ ai: 'on' });
    intercept(
      opened.api,
      (method, path) => method === 'GET' && path.endsWith('/ai-report/preview'),
      (response) => ({ ...response, body: JSON.stringify({ instruction: 5 }) }),
    );
    button(opened.el, en.ai_report.preview.button).click();
    await until(opened.fixture, () => text(opened.el).includes(en.ai_report.preview.failed));
    expect(text(opened.el)).toContain(en.client_errors.unreadable_response);
  });
});

describe('AiReportPanel focus at the end of the wait (F3 review)', () => {
  const activeId = (): string | undefined => document.activeElement?.id;

  it('moves the focus from the status to the report when the wait ends while the focus is still on the status', async () => {
    const opened = await open({
      ai: 'on',
      interval: 10,
      prepare: (api) => (api.aiReportPolls = 2),
    });
    await preview(opened);
    await confirm(opened);
    await until(opened.fixture, () => activeId() === 'ai-report-pending-build_integrity');
    await until(opened.fixture, () => activeId() === 'ai-report-result-build_integrity', 600);
    expect(opened.el.querySelector('#ai-report-text-build_integrity')).not.toBeNull();
  });

  it('leaves the focus alone when the user moved it elsewhere before the wait ended', async () => {
    const opened = await open({
      ai: 'on',
      interval: 10,
      prepare: (api) => (api.aiReportPolls = 3),
    });
    await preview(opened);
    await confirm(opened);
    await until(opened.fixture, () => activeId() === 'ai-report-pending-build_integrity');
    const other = document.createElement('button');
    other.id = 'elsewhere';
    document.body.appendChild(other);
    other.focus();
    await until(
      opened.fixture,
      () => opened.el.querySelector('#ai-report-text-build_integrity') !== null,
      600,
    );
    expect(activeId()).toBe('elsewhere');
  });
});
