// What a test that needs the frontend production build does when it is not mounted at
// /frontend-build (copied to `renderer/` by scripts/container-run.sh). Plain Node, so the rule is
// unit-tested; `requireFrontendBuild()` in launch.ts applies it inside Playwright.
//
//   built                                   -> run
//   missing, SHIPCHECK_REQUIRE_FRONTEND_BUILD=1 -> fail  (desktop/Makefile sets it once frontend/Makefile
//                                                          has a `build` target: a skipped check there is a hole)
//   missing, otherwise                      -> skip

export const REQUIRE_FRONTEND_BUILD = 'SHIPCHECK_REQUIRE_FRONTEND_BUILD';

export type FrontendGate = 'run' | 'skip' | 'fail';

export function frontendBuildGate(env: Readonly<Record<string, string | undefined>>, built: boolean): FrontendGate {
  if (built) return 'run';
  return env[REQUIRE_FRONTEND_BUILD] === '1' ? 'fail' : 'skip';
}

export const MISSING_BUILD_FAILURE =
  `the frontend production build is required (${REQUIRE_FRONTEND_BUILD}=1) but is not mounted at /frontend-build: ` +
  'run `make -C frontend build`, then `make test-desktop`';
export const MISSING_BUILD_SKIP = 'no frontend build mounted: run `make -C frontend build` first';
