import { TestBed } from '@angular/core/testing';
import { afterEach, describe, expect, it, vi } from 'vitest';
import en from '../../locales/en.json';
import ptBR from '../../locales/pt-BR.json';
import { flush, renderComponent, settle } from '../../testing/harness';
import type { ApiFailure } from '../api/api-result';
import { ConfirmDialog } from './confirm-dialog';
import { FailureAlert } from './failure-alert';
import { Pager } from './pager';
import { RunStatusBadge } from './run-status-badge';
import { SeverityBadge } from './severity-badge';

afterEach(() => {
  vi.restoreAllMocks();
  document.body.innerHTML = '';
});

const text = (el: Element | null): string => (el?.textContent ?? '').replace(/\s+/g, ' ').trim();

describe('FailureAlert', () => {
  const api = (code: string, params: Record<string, unknown> = {}): ApiFailure => ({
    source: 'api',
    status: 400,
    code,
    params,
  });

  it('is an alert with the translated text of the code, with a heading when one is given', async () => {
    const { el } = await renderComponent(FailureAlert, {
      inputs: { failure: api('project.not_found'), heading: 'It failed' },
    });
    expect(el.querySelector('[role="alert"]')).not.toBeNull();
    expect(Array.from(el.querySelectorAll('p')).map((p) => text(p))).toEqual([
      'It failed',
      en.errors.project.not_found,
    ]);
    expect(el.querySelector('button')).toBeNull();
  });

  it('lists the violations of validation.failed as text, never the JSON Pointer, unless the form shows them itself', async () => {
    const failure = api('validation.failed', {
      violations: [{ field: '/name', code: 'validation.empty', params: {} }],
    });
    const { el, fixture } = await renderComponent(FailureAlert, { inputs: { failure } });
    expect(el.querySelectorAll('li')).toHaveLength(1);
    expect(text(el.querySelector('li'))).toBe(en.violations.validation.empty);
    expect(text(el)).not.toContain('/name');
    fixture.componentRef.setInput('showViolations', false);
    await settle(fixture);
    expect(el.querySelector('li')).toBeNull();
  });

  it('does not list again a violation that its field already shows, only the others', async () => {
    const failure = api('validation.failed', {
      violations: [
        { field: '/name', code: 'validation.empty', params: {} },
        { field: '/language', code: 'validation.invalid_language', params: {} },
      ],
    });
    const { el, fixture } = await renderComponent(FailureAlert, {
      inputs: { failure, placedFields: ['/name'] },
    });
    expect(Array.from(el.querySelectorAll('li')).map((li) => text(li))).toEqual([
      en.violations.validation.invalid_language,
    ]);
    fixture.componentRef.setInput('placedFields', ['/name', '/language']);
    await settle(fixture);
    expect(el.querySelector('li')).toBeNull();
  });

  it('shows the text of a failure of the client itself, and a Try again button that asks to retry', async () => {
    const { el, fixture } = await renderComponent(FailureAlert, {
      inputs: { failure: { source: 'client', code: 'no_response' }, retryable: true },
    });
    expect(text(el)).toContain(en.client_errors.no_response);
    let retried = 0;
    fixture.componentInstance.retry.subscribe(() => (retried += 1));
    (el.querySelector('button') as HTMLButtonElement).click();
    expect(retried).toBe(1);
    expect(text(el.querySelector('button'))).toBe(en.common.retry);
  });

  it('shows a code it does not know with the generic text and the code', async () => {
    vi.spyOn(console, 'warn').mockImplementation(() => undefined);
    const { el } = await renderComponent(FailureAlert, {
      inputs: { failure: api('something.new') },
    });
    expect(text(el)).toBe(en.fallback.error.replace('{code}', 'something.new'));
  });

  it('follows the language', async () => {
    const { el, fixture } = await renderComponent(FailureAlert, {
      inputs: { failure: api('run.not_found') },
      hint: 'pt-BR',
    });
    expect(text(el)).toBe(ptBR.errors.run.not_found);
    await settle(fixture);
  });
});

describe('Pager', () => {
  const render = (total: number, offset: number, limit = 20) =>
    renderComponent(Pager, { inputs: { total, limit, offset } });

  it('shows nothing when there is nothing to page', async () => {
    const { el } = await render(0, 0);
    expect(text(el)).toBe('');
  });

  it('shows the range of a single page without buttons', async () => {
    const { el } = await render(7, 0);
    expect(text(el)).toBe('1 to 7 of 7');
    expect(el.querySelector('nav')).toBeNull();
  });

  it('shows the range, announces it politely and offers Previous and Next as the position allows', async () => {
    const { el, fixture } = await render(45, 0);
    expect(text(el.querySelector('[role="status"]'))).toBe('1 to 20 of 45');
    const [previous, next] = Array.from(el.querySelectorAll('button')) as HTMLButtonElement[];
    expect(el.querySelector('nav')?.getAttribute('aria-label')).toBe(en.common.pager.aria_label);
    expect(previous?.disabled).toBe(true);
    expect(next?.disabled).toBe(false);

    const offsets: number[] = [];
    fixture.componentInstance.offsetChange.subscribe((offset) => offsets.push(offset));
    next?.click();
    fixture.componentRef.setInput('offset', 40);
    await settle(fixture);
    expect(text(el.querySelector('[role="status"]'))).toBe('41 to 45 of 45');
    expect(next?.disabled).toBe(true);
    previous?.click();
    fixture.componentRef.setInput('offset', 10);
    await settle(fixture);
    previous?.click();
    expect(offsets).toEqual([20, 20, 0]);
  });
});

describe('ConfirmDialog', () => {
  const render = (extra: Record<string, unknown> = {}) =>
    renderComponent(ConfirmDialog, {
      inputs: {
        title: 'Delete it?',
        message: 'This cannot be undone.',
        confirmLabel: 'Delete',
        cancelLabel: 'Cancel',
        ...extra,
      },
    });

  it('is an alert dialog named by its title and described by its message, open, with Cancel first', async () => {
    const { el } = await render();
    const dialog = el.querySelector('dialog') as HTMLDialogElement;
    expect(dialog.getAttribute('role')).toBe('alertdialog');
    expect(dialog.hasAttribute('open')).toBe(true);
    expect(text(el.querySelector(`#${dialog.getAttribute('aria-labelledby')}`))).toBe('Delete it?');
    expect(text(el.querySelector(`#${dialog.getAttribute('aria-describedby')}`))).toBe(
      'This cannot be undone.',
    );
    expect(Array.from(el.querySelectorAll('button')).map((b) => text(b))).toEqual([
      'Cancel',
      'Delete',
    ]);
  });

  it('asks to confirm or cancel with the buttons, with Escape and with a click on the backdrop', async () => {
    const { el, fixture } = await render();
    const events: string[] = [];
    fixture.componentInstance.confirmed.subscribe(() => events.push('confirmed'));
    fixture.componentInstance.cancelled.subscribe(() => events.push('cancelled'));
    const [cancel, confirm] = Array.from(el.querySelectorAll('button')) as HTMLButtonElement[];
    confirm?.click();
    cancel?.click();
    const dialog = el.querySelector('dialog') as HTMLDialogElement;
    const escape = new Event('cancel', { cancelable: true });
    dialog.dispatchEvent(escape);
    expect(escape.defaultPrevented).toBe(true);
    dialog.dispatchEvent(new MouseEvent('click', { bubbles: true }));
    (el.querySelector('h2') as HTMLElement).click();
    expect(events).toEqual(['confirmed', 'cancelled', 'cancelled', 'cancelled']);
  });

  it('is deaf to everything while the action runs', async () => {
    const { el, fixture } = await render({ busy: true });
    const events: string[] = [];
    fixture.componentInstance.cancelled.subscribe(() => events.push('cancelled'));
    expect(Array.from(el.querySelectorAll('button')).every((b) => b.disabled)).toBe(true);
    const dialog = el.querySelector('dialog') as HTMLDialogElement;
    dialog.dispatchEvent(new Event('cancel', { cancelable: true }));
    dialog.dispatchEvent(new MouseEvent('click', { bubbles: true }));
    expect(events).toEqual([]);
  });

  it('uses showModal where the browser has it, and gives the focus back to the opener when it goes away', async () => {
    const opener = document.createElement('button');
    document.body.appendChild(opener);
    opener.focus();
    const showModal = vi.fn(function (this: HTMLDialogElement) {
      this.setAttribute('open', '');
    });
    HTMLDialogElement.prototype.showModal = showModal as unknown as () => void;
    try {
      const { fixture } = await render();
      await flush();
      expect(showModal).toHaveBeenCalledTimes(1);
      opener.blur();
      fixture.destroy();
      expect(document.activeElement).toBe(opener);
    } finally {
      delete (HTMLDialogElement.prototype as Partial<HTMLDialogElement>).showModal;
    }
  });
});

describe('SeverityBadge', () => {
  it.each(['critical', 'high', 'medium', 'low', 'info'] as const)(
    'shows %s as an icon and its translated name, never by color alone',
    async (severity) => {
      const { el } = await renderComponent(SeverityBadge, { inputs: { severity } });
      expect(text(el)).toBe(en.results.severity[severity]);
      expect(el.querySelector('i.fas')?.getAttribute('aria-hidden')).toBe('true');
    },
  );

  it('looks different for each level and shows an unknown level as it is', async () => {
    const classes = new Set<string>();
    const icons = new Set<string>();
    for (const severity of ['critical', 'high', 'medium', 'low', 'info']) {
      TestBed.resetTestingModule();
      const { el } = await renderComponent(SeverityBadge, { inputs: { severity } });
      classes.add(el.querySelector('span')?.className ?? '');
      icons.add(el.querySelector('i')?.className ?? '');
    }
    expect(classes.size).toBe(5);
    expect(icons.size).toBe(5);
    TestBed.resetTestingModule();
    const { el } = await renderComponent(SeverityBadge, { inputs: { severity: 'catastrophic' } });
    expect(text(el)).toBe('catastrophic');
    expect(el.querySelector('i')?.className).toContain('fa-circle-question');
  });
});

describe('RunStatusBadge', () => {
  it.each(['queued', 'running', 'completed', 'failed'] as const)(
    'shows %s with an icon and its translated name',
    async (status) => {
      const { el } = await renderComponent(RunStatusBadge, { inputs: { status } });
      expect(text(el)).toBe(en.runs.status[status]);
      expect(el.querySelector('i.fas')?.getAttribute('aria-hidden')).toBe('true');
    },
  );

  it('adds the phase of a running run, and shows what it does not know as it is', async () => {
    const { el } = await renderComponent(RunStatusBadge, {
      inputs: { status: 'running', phase: 'analyzing' },
    });
    expect(text(el)).toBe(
      en.runs.status_with_phase
        .replace('{status}', en.runs.status.running)
        .replace('{phase}', en.runs.phase.analyzing),
    );
    expect(el.querySelector('i')?.className).toContain('fa-spin');
    TestBed.resetTestingModule();
    const unknown = await renderComponent(RunStatusBadge, {
      inputs: { status: 'paused', phase: 'verifying' },
    });
    expect(text(unknown.el)).toBe(
      en.runs.status_with_phase.replace('{status}', 'paused').replace('{phase}', 'verifying'),
    );
    expect(unknown.el.querySelector('i')?.className).toContain('fa-circle-question');
  });

  it('writes the status and the phase together from one message of the language, not by joining words', async () => {
    const { el } = await renderComponent(RunStatusBadge, {
      inputs: { status: 'running', phase: 'ingesting' },
      hint: 'pt-BR',
    });
    expect(text(el)).toBe(
      ptBR.runs.status_with_phase
        .replace('{status}', ptBR.runs.status.running)
        .replace('{phase}', ptBR.runs.phase.ingesting),
    );
  });

  it('follows the language', async () => {
    const { el } = await renderComponent(RunStatusBadge, {
      inputs: { status: 'completed' },
      hint: 'pt-BR',
    });
    expect(text(el)).toBe(ptBR.runs.status.completed);
  });
});
