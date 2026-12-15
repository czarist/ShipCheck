#!/bin/sh
# Entry point of the frontend-tools container. Makes sure the pinned dependencies are installed
# (npm ci into the frontend_node_modules volume; skipped while package.json and package-lock.json
# are unchanged), checks that the npm version of Playwright equals the browsers baked into the image,
# then runs the given command. Install output goes to stderr so stdout stays clean (make licenses).
# SHIPCHECK_SKIP_INSTALL=1 skips both steps (version, licenses and the first lockfile creation).
set -eu
cd /app
mkdir -p "$HOME"

if [ "${SHIPCHECK_SKIP_INSTALL:-}" != "1" ]; then
  stamp=node_modules/.shipcheck-install-stamp
  want=$(cat package.json package-lock.json | sha256sum | cut -d' ' -f1)
  if [ ! -f "$stamp" ] || [ "$(cat "$stamp")" != "$want" ]; then
    echo "frontend: installing dependencies (npm ci)" >&2
    npm ci >&2
    echo "$want" > "$stamp"
  fi
  have=$(node -p "require('./node_modules/@playwright/test/package.json').version")
  if [ "$have" != "$PLAYWRIGHT_VERSION" ]; then
    echo "frontend: @playwright/test $have does not match the browsers in the image ($PLAYWRIGHT_VERSION); rebuild the image" >&2
    exit 1
  fi
fi

exec "$@"
