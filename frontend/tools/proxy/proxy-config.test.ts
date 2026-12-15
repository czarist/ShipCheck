import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

// proxy.conf.mjs reads the environment when it is loaded, so each case loads a fresh copy of the module.
async function load(env: Record<string, string | undefined>) {
  for (const [name, value] of Object.entries(env)) {
    if (value === undefined) delete process.env[name];
    else process.env[name] = value;
  }
  vi.resetModules();
  const module = await import('../../proxy.conf.mjs');
  return module.default;
}

describe('proxy.conf.mjs', () => {
  const saved = {
    token: process.env['SHIPCHECK_SESSION_TOKEN'],
    url: process.env['SHIPCHECK_BACKEND_URL'],
  };
  let warn: ReturnType<typeof vi.spyOn>;

  beforeEach(() => {
    warn = vi.spyOn(console, 'warn').mockImplementation(() => undefined);
  });

  afterEach(() => {
    warn.mockRestore();
    const restore = (name: string, value: string | undefined) => {
      if (value === undefined) delete process.env[name];
      else process.env[name] = value;
    };
    restore('SHIPCHECK_SESSION_TOKEN', saved.token);
    restore('SHIPCHECK_BACKEND_URL', saved.url);
  });

  it('forwards only /api, to the backend of the environment, with the bearer token', async () => {
    const config = await load({
      SHIPCHECK_BACKEND_URL: 'http://127.0.0.1:18080',
      SHIPCHECK_SESSION_TOKEN: 'secret-token',
    });
    expect(Object.keys(config)).toEqual(['/api']);
    expect(config['/api']).toEqual({
      target: 'http://127.0.0.1:18080',
      changeOrigin: true,
      secure: false,
      headers: { Authorization: 'Bearer secret-token' },
    });
    expect(warn).not.toHaveBeenCalled();
  });

  it('targets the Compose backend by default', async () => {
    const config = await load({
      SHIPCHECK_BACKEND_URL: undefined,
      SHIPCHECK_SESSION_TOKEN: 'secret-token',
    });
    expect(config['/api']?.target).toBe('http://backend:8080');
  });

  it('adds no header and warns when the session token is not set', async () => {
    const config = await load({ SHIPCHECK_SESSION_TOKEN: undefined });
    expect(config['/api']?.headers).toEqual({});
    expect(warn).toHaveBeenCalledTimes(1);
    expect(String(warn.mock.calls[0]?.[0])).toContain('SHIPCHECK_SESSION_TOKEN');
  });

  it('treats an empty token like a missing one, and never prints the token', async () => {
    const empty = await load({ SHIPCHECK_SESSION_TOKEN: '' });
    expect(empty['/api']?.headers).toEqual({});
    expect(warn).toHaveBeenCalledTimes(1);
    warn.mockClear();
    await load({ SHIPCHECK_SESSION_TOKEN: 'never-printed' });
    expect(JSON.stringify(warn.mock.calls)).not.toContain('never-printed');
  });
});
