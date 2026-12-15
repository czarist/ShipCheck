// CP16, the CSP half (docs/desktop.md 5.2 and 5.3): the served header is exactly the contract's,
// the fixture build loads under it with zero violations, and what the CSP must forbid is forbidden.
import { expect, test, type Page } from '@playwright/test';
import { contractCsp, normalizeNonce } from '../support/contract';
import { FakeBackend } from '../support/fake-backend';
import { launch, openProbe, type Running } from '../support/launch';

interface Fetched {
  status: number;
  headers: Record<string, string>;
  body: string;
}

/** A same-origin fetch made by the page itself, so it runs under the page's own CSP. */
async function fetchAsPage(page: Page, url: string, init?: { method: string; body?: string }): Promise<Fetched> {
  return page.evaluate(
    async ({ target, options }) => {
      const response = await fetch(target, options);
      const headers: Record<string, string> = {};
      response.headers.forEach((value, name) => (headers[name] = value));
      return { status: response.status, headers, body: await response.text() };
    },
    { target: url, options: init },
  );
}

test.describe('with a backend origin', () => {
  let backend: FakeBackend;
  let running: Running;
  let page: Page;

  test.beforeAll(async () => {
    backend = await FakeBackend.start();
    running = await launch({
      status: { state: 'ready' },
      connection: { baseUrl: backend.baseUrl, token: backend.token },
      origin: backend.origin,
    });
    page = await running.window();
    await page.waitForFunction(() => window.__fixture !== undefined);
  });

  test.afterAll(async () => {
    await running?.close();
    await backend?.stop();
  });

  test('the fixture build loads under the CSP with zero violations and every resource applied', async () => {
    const state = await page.evaluate(async () => {
      const logo = document.getElementById('logo') as HTMLImageElement;
      let logoDecoded = true;
      await logo.decode().catch(() => (logoDecoded = false));
      return {
        violations: window.__violations,
        moduleRan: window.__fixture !== undefined,
        origin: document.getElementById('origin')?.textContent,
        styledByStylesheet: getComputedStyle(document.getElementById('styled') as Element).color,
        styledByNonce: getComputedStyle(document.getElementById('nonce-styled') as Element).color,
        logoDecoded,
      };
    });
    expect(state.violations).toEqual([]);
    expect(state.moduleRan).toBe(true); // script-src 'self' honored for the app scheme
    expect(state.origin).toBe('app://shipcheck');
    expect(state.styledByStylesheet).toBe('rgb(1, 2, 3)'); // style-src 'self'
    expect(state.styledByNonce).toBe('rgb(4, 5, 6)'); // style-src 'nonce-...'
    expect(state.logoDecoded).toBe(true); // img-src 'self'
  });

  test('index.html carries exactly the CSP of section 5.3, with the backend origin in connect-src', async () => {
    const served = await fetchAsPage(page, '/index.html');
    expect(served.status).toBe(200);
    const header = served.headers['content-security-policy'] as string;
    const { csp, nonce } = normalizeNonce(header);
    expect(csp).toBe(contractCsp(backend.origin));
    expect(nonce).toMatch(/^[A-Za-z0-9_-]{22}$/); // 16 random bytes, base64url, no padding
  });

  test('every response has nosniff, no-referrer, a content type and the same CSP; HTML is no-store', async () => {
    // Only a document that uses the placeholder gets a nonce (5.3); every other response carries
    // the same policy with style-src 'self' alone.
    const withNonce = contractCsp(backend.origin);
    const withoutNonce = withNonce.replace(" 'nonce-<nonce>'", '');
    expect(withoutNonce).not.toBe(withNonce);
    const cases: Array<[string, string, boolean]> = [
      ['/index.html', 'text/html; charset=utf-8', true],
      ['/', 'text/html; charset=utf-8', true],
      ['/some/angular/route', 'text/html; charset=utf-8', true],
      ['/main.js', 'text/javascript; charset=utf-8', false],
      ['/styles.css', 'text/css; charset=utf-8', false],
      ['/logo.svg', 'image/svg+xml', false],
      ['/data.json', 'application/json; charset=utf-8', false],
    ];
    for (const [url, contentType, isHtml] of cases) {
      const served = await fetchAsPage(page, url);
      expect(served.status, url).toBe(200);
      expect(served.headers['content-type'], url).toBe(contentType);
      expect(served.headers['x-content-type-options'], url).toBe('nosniff');
      expect(served.headers['referrer-policy'], url).toBe('no-referrer');
      expect(normalizeNonce(served.headers['content-security-policy'] as string).csp, url).toBe(
        isHtml ? withNonce : withoutNonce,
      );
      expect(served.headers['cache-control'], url).toBe(isHtml ? 'no-store' : undefined);
    }
  });

  test('a missing file with an extension is 404 and anything but GET and HEAD is 405', async () => {
    const missing = await fetchAsPage(page, '/missing.js');
    expect(missing.status).toBe(404);
    expect(missing.headers['x-content-type-options']).toBe('nosniff');
    expect((await fetchAsPage(page, '/..%2f..%2fetc%2fhostname')).status).toBe(404);
    expect((await fetchAsPage(page, '/assets%5cmain.js')).status).toBe(404);

    const post = await fetchAsPage(page, '/index.html', { method: 'POST', body: 'x' });
    expect(post.status).toBe(405);
    expect(post.headers['allow']).toBe('GET, HEAD');
    const head = await fetchAsPage(page, '/index.html', { method: 'HEAD' });
    expect(head.status).toBe(200);
    expect(head.body).toBe('');
  });

  test('the nonce is fresh for every response and replaces the placeholder everywhere', async () => {
    const first = await fetchAsPage(page, '/index.html');
    const second = await fetchAsPage(page, '/index.html');
    const a = normalizeNonce(first.headers['content-security-policy'] as string).nonce as string;
    const b = normalizeNonce(second.headers['content-security-policy'] as string).nonce as string;
    expect(a).not.toBe(b);
    expect(first.body).not.toContain('__CSP_NONCE__');
    expect(first.body).toContain(`<style nonce="${a}">`);
    expect(second.body).toContain(`<style nonce="${b}">`);
  });

  test('remote requests are refused by the CSP and reported as violations', async () => {
    const result = await page.evaluate(async () => {
      const fetchOutcome = await fetch('https://example.org/').then(
        () => 'resolved',
        (error: Error) => error.name,
      );
      await new Promise<void>((resolve) => {
        const image = new Image();
        image.onload = () => resolve();
        image.onerror = () => resolve();
        image.src = 'https://example.org/pixel.png';
      });
      await new Promise((resolve) => setTimeout(resolve, 200));
      return { fetchOutcome, violations: window.__violations ?? [] };
    });
    expect(result.fetchOutcome).toBe('TypeError');
    const directives = result.violations.map((violation) => violation.directive);
    expect(directives).toContain('connect-src');
    expect(directives).toContain('img-src');
    expect(result.violations.every((violation) => violation.blocked.includes('example.org'))).toBe(true);
  });

  test('inline script, inline handler, inline style attribute, eval and new Function are all blocked', async () => {
    const probe = await openProbe(running, 'probe-preload.cjs');
    try {
      const result = await probe.evaluate(() => {
        document.getElementById('handler')?.click();
        return {
          inlineRan: window.__inlineRan ?? false,
          handlerRan: window.__handlerRan ?? false,
          evalResult: window.__evalResult,
          evalError: window.__evalError,
          functionResult: window.__functionResult,
          functionError: window.__functionError,
          inlineStyleColor: getComputedStyle(document.getElementById('inline-style') as Element).color,
          directives: (window.__violations ?? []).map((violation) => violation.directive),
        };
      });
      expect(result.inlineRan).toBe(false);
      expect(result.handlerRan).toBe(false);
      expect(result.evalResult).toBeUndefined();
      expect(result.evalError).toBe('EvalError');
      expect(result.functionResult).toBeUndefined();
      expect(result.functionError).toBe('EvalError');
      expect(result.inlineStyleColor).not.toBe('rgb(9, 9, 9)');
      for (const directive of ['script-src-elem', 'script-src-attr', 'style-src-attr', 'script-src']) {
        expect(result.directives, directive).toContain(directive);
      }
    } finally {
      await probe.close();
    }
  });
});

test.describe('without a backend', () => {
  let running: Running;

  test.beforeAll(async () => {
    running = await launch({ supervisor: 'stub' });
  });

  test.afterAll(async () => {
    await running?.close();
  });

  test('connect-src is just self', async () => {
    const page = await running.window();
    const served = await fetchAsPage(page, '/index.html');
    expect(normalizeNonce(served.headers['content-security-policy'] as string).csp).toBe(contractCsp(undefined));
    expect(served.headers['content-security-policy']).toContain("connect-src 'self';");
  });

  test('no part of the policy allows an inline or remote source', async () => {
    const page = await running.window();
    const served = await fetchAsPage(page, '/index.html');
    const csp = served.headers['content-security-policy'] as string;
    expect(csp).not.toMatch(/unsafe-inline|unsafe-eval|https?:\/\/|\*/);
  });
});
