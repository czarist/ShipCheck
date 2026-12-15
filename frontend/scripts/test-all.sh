#!/bin/sh
# `make test-frontend` (layer 1 to 3 of docs/testing.md for the frontend): every step runs to the end, so one
# failure shows all the others; the exit status is non-zero when any step failed.
#   lint         prettier --check and tsc on tools, scripts and browser tests (`npm run lint`)
#   api         generated API files match docs/api.openapi.yaml
#   unit         Angular unit tests (Vitest, jsdom) with coverage thresholds
#   tools        tools tests: the `i18n check` suite, generators, inventory, gate; with coverage
#   build        production build           build-check  I18N-09 and the static CSP checks of the output
#   browser      Playwright: CSP, language switch, accessibility (axe), dev proxy
#   gate         coverage gate: lines, functions, files >= 80% (docs/testing.md)
cd "$(dirname "$0")/.." || exit 1

summary=$(mktemp)
failed=0

step() {
  name=$1
  shift
  echo "==> $name: $*"
  started=$(date +%s)
  "$@"
  code=$?
  printf '%-12s exit %-3s %4ss\n' "$name" "$code" "$(($(date +%s) - started))" >> "$summary"
  if [ "$code" -ne 0 ]; then failed=1; fi
}

rm -rf coverage dist test-results

step lint npm run --silent lint
step api node scripts/api-generate.ts --check
step unit npx ng test --coverage --watch=false
step tools npx vitest run --config vitest.tools.config.ts --coverage
step build npx ng build
step build-check node scripts/check-build.ts
step browser npx playwright test
step gate node scripts/coverage-gate.ts app=coverage/shipcheck/coverage-summary.json tools=coverage/tools/coverage-summary.json

echo
echo "frontend test summary"
cat "$summary"
rm -f "$summary"
exit "$failed"
