// Security rules for the TypeScript of the frontend and desktop lanes (task X6).
//
// Not a style check: only rules that name a security problem. `error` rules gate (severity "high" in
// `make security`); `warn` rules are listed (severity "medium") and gate only when SECURITY_FAIL_ON is
// medium or low. A rule is switched off, or an exception made, here and nowhere else: the lanes' sources
// are never edited for this scan, and an `eslint-disable` comment in them is ignored (see
// `linterOptions`), so an exception is always visible in this file, with its reason.
import sdl from '@microsoft/eslint-plugin-sdl';
import security from 'eslint-plugin-security';
import tseslint from 'typescript-eslint';

export default [
  {
    // Tests, test helpers and generated code are not shipped (the scan is of what the product runs). The two
    // folders are named one by one (paths relative to /scan, where the lanes are mounted), not by a pattern
    // such as **/testing/**, so a new folder of that name in the product code is scanned.
    ignores: ['**/*.d.ts', '**/*.spec.ts', '**/*.test.ts', 'frontend/src/testing/**', 'frontend/src/app/api/generated/**'],
  },
  {
    files: ['**/*.ts', '**/*.mts', '**/*.cts'],
    languageOptions: {
      parser: tseslint.parser,
      ecmaVersion: 'latest',
      sourceType: 'module',
    },
    // A comment in a lane's source cannot switch a rule off, and an unused one is not reported.
    linterOptions: { noInlineConfig: true, reportUnusedDisableDirectives: 'off' },
    plugins: { '@microsoft/sdl': sdl, security },
    rules: {
      // Code execution and injection.
      'no-eval': 'error',
      'no-implied-eval': 'error',
      'no-new-func': 'error',
      'no-script-url': 'error',
      'security/detect-eval-with-expression': 'error',
      'security/detect-non-literal-require': 'error',
      'security/detect-buffer-noassert': 'error',
      'security/detect-new-buffer': 'error',
      'security/detect-pseudoRandomBytes': 'error',
      // Trojan Source: bidirectional and invisible characters in source files.
      'security/detect-bidi-characters': 'error',
      'security/detect-invisible-characters': 'error',
      // Browser and Angular.
      '@microsoft/sdl/no-angular-bypass-sanitizer': 'error',
      '@microsoft/sdl/no-angular-sanitization-trusted-urls': 'error',
      '@microsoft/sdl/no-inner-html': 'error',
      '@microsoft/sdl/no-html-method': 'error',
      '@microsoft/sdl/no-document-write': 'error',
      '@microsoft/sdl/no-document-domain': 'error',
      '@microsoft/sdl/no-postmessage-star-origin': 'error',
      '@microsoft/sdl/no-cookies': 'error',
      // Electron and Node.
      '@microsoft/sdl/no-electron-node-integration': 'error',
      '@microsoft/sdl/no-insecure-random': 'error',
      '@microsoft/sdl/no-unsafe-alloc': 'error',
      '@microsoft/sdl/no-insecure-url': 'error',
      // Worth a look, not a verdict: listed as "medium". detect-unsafe-regex is a heuristic (safe-regex, star
      // height): on the first run it flagged five bounded patterns, none of them exponential, so it only warns.
      'security/detect-unsafe-regex': 'warn',
      'security/detect-child-process': 'warn',
      'security/detect-non-literal-fs-filename': 'warn',
      'security/detect-non-literal-regexp': 'warn',
      'security/detect-possible-timing-attacks': 'warn',
    },
  },
];
