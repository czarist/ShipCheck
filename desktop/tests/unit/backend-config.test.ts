import { describe, expect, it } from 'vitest';
import { isValidPort, resolveBackendConfig } from '../../src/main/backend/config';
import { EXTERNAL_TOKEN_MAX_CHARS, URL_MAX_CHARS } from '../../src/main/constants';

const COMMAND = 'SHIPCHECK_DESKTOP_BACKEND_COMMAND';
const URL_VAR = 'SHIPCHECK_DESKTOP_BACKEND_URL';
const TOKEN = 'SHIPCHECK_SESSION_TOKEN';

describe('backend mode (section 2.1)', () => {
  it('a packaged app is always packaged and ignores every development variable', () => {
    const env = { [COMMAND]: '["node"]', [URL_VAR]: 'http://x:1', [TOKEN]: 'abc', SHIPCHECK_DESKTOP_LOG_LEVEL: 'debug' };
    expect(resolveBackendConfig(env, true)).toEqual({ mode: 'packaged' });
  });

  it('an unpackaged run with neither variable has no backend', () => {
    expect(resolveBackendConfig({}, false)).toEqual({ mode: 'none' });
    expect(resolveBackendConfig({ [TOKEN]: 'only-a-token' }, false)).toEqual({ mode: 'none' });
  });

  it('both development variables set is a configuration error that names the variables only', () => {
    const result = resolveBackendConfig({ [COMMAND]: '["node"]', [URL_VAR]: 'http://backend:8080', [TOKEN]: 'secret-token' }, false);
    expect(result.mode).toBe('invalid');
    expect(JSON.stringify(result)).toContain(COMMAND);
    expect(JSON.stringify(result)).not.toContain('secret-token');
  });
});

describe('spawn-dev: SHIPCHECK_DESKTOP_BACKEND_COMMAND', () => {
  it('is a JSON array of strings, executable first, passed through untouched (no shell, no expansion)', () => {
    expect(resolveBackendConfig({ [COMMAND]: '["node","$HOME/x.js","a b","*"]' }, false)).toEqual({
      mode: 'spawn-dev',
      command: ['node', '$HOME/x.js', 'a b', '*'],
    });
  });

  it.each([
    ['not JSON', 'node server.js'],
    ['an empty string', ''],
    ['an empty array', '[]'],
    ['an object', '{"a":1}'],
    ['a string', '"node"'],
    ['an array with a non-string', '["node", 1]'],
    ['an array whose executable is empty', '["", "x"]'],
    ['an array with a NUL byte', '["node", "a\\u0000b"]'],
  ])('%s is a configuration error', (_name, value) => {
    expect(resolveBackendConfig({ [COMMAND]: value }, false).mode).toBe('invalid');
  });
});

describe('external: SHIPCHECK_DESKTOP_BACKEND_URL and SHIPCHECK_SESSION_TOKEN', () => {
  const token = 'dev-token_0123456789-ABC';

  it('takes the host, the port and the origin from http://<host>:<port> and the token from the environment', () => {
    expect(resolveBackendConfig({ [URL_VAR]: 'http://backend:8080', [TOKEN]: token }, false)).toEqual({
      mode: 'external',
      origin: 'http://backend:8080',
      hostname: 'backend',
      port: 8080,
      token,
    });
    expect(resolveBackendConfig({ [URL_VAR]: 'http://127.0.0.1:65535', [TOKEN]: token }, false)).toMatchObject({
      mode: 'external',
      hostname: '127.0.0.1',
      port: 65535,
    });
    expect(resolveBackendConfig({ [URL_VAR]: 'http://[::1]:8080', [TOKEN]: token }, false)).toMatchObject({
      mode: 'external',
      hostname: '::1',
      origin: 'http://[::1]:8080',
    });
  });

  it.each([
    ['https', 'https://backend:8080'],
    ['a path', 'http://backend:8080/api'],
    ['a trailing slash', 'http://backend:8080/'],
    ['a query', 'http://backend:8080?x=1'],
    ['user info', 'http://user:pw@backend:8080'],
    ['no port', 'http://backend'],
    ['port 0', 'http://backend:0'],
    ['a port above 65535', 'http://backend:65536'],
    ['a leading zero in the port', 'http://backend:080'],
    ['whitespace', ' http://backend:8080'],
    ['an empty string', ''],
    ['a host that is not a host', 'http://bad host:8080'],
    [`more than ${URL_MAX_CHARS} characters`, `http://${'a'.repeat(URL_MAX_CHARS)}:8080`],
  ])('a URL with %s is a configuration error', (_name, value) => {
    expect(resolveBackendConfig({ [URL_VAR]: value, [TOKEN]: token }, false).mode).toBe('invalid');
  });

  it.each([
    ['missing', undefined],
    ['empty', ''],
    ['with a space', 'a b'],
    ['with a newline', 'a\nb'],
    ['with a tab', 'a\tb'],
    ['not printable ASCII', 'tökén'],
    [`longer than ${EXTERNAL_TOKEN_MAX_CHARS} characters`, 'x'.repeat(EXTERNAL_TOKEN_MAX_CHARS + 1)],
  ])('a token that is %s is a configuration error', (_name, value) => {
    const env: Record<string, string | undefined> = { [URL_VAR]: 'http://backend:8080', [TOKEN]: value };
    expect(resolveBackendConfig(env, false).mode).toBe('invalid');
  });

  it(`accepts a token of exactly ${EXTERNAL_TOKEN_MAX_CHARS} characters`, () => {
    const exact = 'x'.repeat(EXTERNAL_TOKEN_MAX_CHARS);
    expect(resolveBackendConfig({ [URL_VAR]: 'http://backend:8080', [TOKEN]: exact }, false).mode).toBe('external');
  });

  it('never repeats the token in the reason of a configuration error', () => {
    const result = resolveBackendConfig({ [URL_VAR]: 'http://backend', [TOKEN]: token }, false);
    expect(JSON.stringify(result)).not.toContain(token);
  });
});

describe('isValidPort', () => {
  it('accepts the range of the contract and nothing else', () => {
    expect(isValidPort(1024)).toBe(true);
    expect(isValidPort(65535)).toBe(true);
    for (const bad of [0, 80, 1023, 65536, -1, 1.5, Number.NaN]) expect(isValidPort(bad)).toBe(false);
  });
});
