import { describe, expect, it } from 'vitest';
import { buildBackendEnvironment, ENV, INHERITED_NAMES } from '../../src/main/backend/env';
import { ORIGIN } from '../../src/main/constants';

const TOKEN = 'T'.repeat(43);
const DATA = '/home/user/.config/ShipCheck/data';

const hostile = {
  PATH: '/usr/bin',
  HOME: '/home/user',
  LANG: 'pt_BR.UTF-8',
  LC_ALL: 'C',
  LC_CTYPE: 'UTF-8',
  TMPDIR: '/tmp',
  JAVA_TOOL_OPTIONS: '-javaagent:/evil.jar',
  JAVA_OPTS: '-Xmx1g',
  NODE_OPTIONS: '--require /evil.js',
  ELECTRON_RUN_AS_NODE: '1',
  ELECTRON_ENABLE_LOGGING: '1',
  SHIPCHECK_ALLOWED_HOSTS: 'evil.example',
  SHIPCHECK_SESSION_TOKEN: 'from-the-users-shell',
  SHIPCHECK_PORT: '8080',
  SHIPCHECK_ALLOWED_ORIGINS: '*',
  SHIPCHECK_DATA_DIR: '/elsewhere',
  QUARKUS_PROFILE: 'prod',
  SHIPCHECK_DESKTOP_BACKEND_COMMAND: '["x"]',
  AI_KEY: 'sk-secret',
  DATABASE_PASSWORD: 'secret',
};

describe('the packaged environment is an allowlist (section 2.5, CP1)', () => {
  const env = buildBackendEnvironment({ mode: 'packaged', parent: hostile, platform: 'linux', port: 41234, token: TOKEN, dataDir: DATA });

  it('has exactly the inherited names and the variables Electron sets', () => {
    expect(Object.keys(env).sort()).toEqual(
      [
        'HOME', 'LANG', 'LC_ALL', 'LC_CTYPE', 'PATH', 'TMPDIR',
        ENV.port, ENV.token, ENV.origins, ENV.dataDir, ENV.profile,
      ].sort(),
    );
  });

  it('sets the five values of the table, in the formats of the contract', () => {
    expect(env[ENV.port]).toBe('41234');
    expect(env[ENV.token]).toBe(TOKEN);
    expect(env[ENV.origins]).toBe(ORIGIN);
    expect(env[ENV.dataDir]).toBe(DATA);
    expect(env[ENV.profile]).toBe('desktop');
  });

  it('never sets SHIPCHECK_ALLOWED_HOSTS: absent, not empty, whatever the user exported', () => {
    expect(ENV.hosts in env).toBe(false);
  });

  it('drops Java, Node, Electron and secret variables of the user', () => {
    for (const name of ['JAVA_TOOL_OPTIONS', 'JAVA_OPTS', 'NODE_OPTIONS', 'ELECTRON_RUN_AS_NODE', 'AI_KEY', 'DATABASE_PASSWORD']) {
      expect(name in env).toBe(false);
    }
  });

  it('lists the allowed names of the contract', () => {
    expect([...INHERITED_NAMES]).toEqual([
      'PATH', 'HOME', 'USERPROFILE', 'APPDATA', 'LOCALAPPDATA', 'SystemRoot', 'TEMP', 'TMP', 'TMPDIR', 'LANG',
    ]);
  });
});

describe('the packaged environment on Windows', () => {
  const parent = {
    Path: 'C:\\Windows\\System32',
    SYSTEMROOT: 'C:\\Windows',
    UserProfile: 'C:\\Users\\u',
    AppData: 'C:\\Users\\u\\AppData\\Roaming',
    Temp: 'C:\\Temp',
    lc_all: 'C',
    Shipcheck_Allowed_Hosts: 'evil',
    shipcheck_session_token: 'old',
    Quarkus_Profile: 'prod',
    JAVA_TOOL_OPTIONS: '-x',
    ComSpec: 'C:\\Windows\\System32\\cmd.exe',
  };
  const env = buildBackendEnvironment({ mode: 'packaged', parent, platform: 'win32', port: 5000, token: TOKEN, dataDir: 'C:\\d' });

  it('matches environment names without regard to case and keeps their spelling', () => {
    expect(Object.keys(env).sort()).toEqual(
      ['AppData', 'Path', 'SYSTEMROOT', 'Temp', 'UserProfile', 'lc_all', ENV.port, ENV.token, ENV.origins, ENV.dataDir, ENV.profile].sort(),
    );
  });

  it('drops inherited copies of the variables Electron sets, whatever their case', () => {
    expect(env[ENV.token]).toBe(TOKEN);
    expect(env[ENV.profile]).toBe('desktop');
    expect(Object.keys(env).filter((name) => name.toLowerCase() === 'shipcheck_allowed_hosts')).toEqual([]);
    expect(Object.keys(env).filter((name) => name.toLowerCase() === 'shipcheck_session_token')).toEqual([ENV.token]);
  });
});

describe('the same names are case-sensitive on Linux', () => {
  it('does not treat `path` as PATH', () => {
    const env = buildBackendEnvironment({ mode: 'packaged', parent: { path: '/x', PATH: '/y' }, platform: 'linux', port: 5000, token: TOKEN, dataDir: DATA });
    expect(env['PATH']).toBe('/y');
    expect('path' in env).toBe(false);
  });
});

describe('the spawn-dev environment inherits Electron\'s (section 2.5)', () => {
  const parent = { PATH: '/usr/bin', DATABASE_URL: 'jdbc:postgresql://db/x', JAVA_TOOL_OPTIONS: '-Xmx1g', SHIPCHECK_ALLOWED_HOSTS: 'backend', QUARKUS_PROFILE: 'dev', SHIPCHECK_SESSION_TOKEN: 'old', undefinedOne: undefined };
  const env = buildBackendEnvironment({ mode: 'spawn-dev', parent, platform: 'linux', port: 41234, token: TOKEN, dataDir: DATA });

  it('keeps the developer\'s variables, so the database settings of .env arrive', () => {
    expect(env['DATABASE_URL']).toBe('jdbc:postgresql://db/x');
    expect(env['JAVA_TOOL_OPTIONS']).toBe('-Xmx1g');
    expect('undefinedOne' in env).toBe(false);
  });

  it('sets the table variables and removes SHIPCHECK_ALLOWED_HOSTS', () => {
    expect(env[ENV.port]).toBe('41234');
    expect(env[ENV.token]).toBe(TOKEN);
    expect(env[ENV.origins]).toBe(ORIGIN);
    expect(env[ENV.dataDir]).toBe(DATA);
    expect(ENV.hosts in env).toBe(false);
  });

  it('does not touch QUARKUS_PROFILE: the developer selects the profile', () => {
    expect(env[ENV.profile]).toBe('dev');
    const without = buildBackendEnvironment({ mode: 'spawn-dev', parent: {}, platform: 'linux', port: 5000, token: TOKEN, dataDir: DATA });
    expect(ENV.profile in without).toBe(false);
  });
});

describe('the port', () => {
  it.each([0, 80, 1023, 65536, 1.5, Number.NaN])('refuses %s', (port) => {
    expect(() => buildBackendEnvironment({ mode: 'packaged', parent: {}, platform: 'linux', port, token: TOKEN, dataDir: DATA })).toThrow(RangeError);
  });

  it('is a decimal integer without leading zeros', () => {
    const env = buildBackendEnvironment({ mode: 'packaged', parent: {}, platform: 'linux', port: 1024, token: TOKEN, dataDir: DATA });
    expect(env[ENV.port]).toBe('1024');
  });
});
