#!/bin/sh
# Entry of the infra-e2e container (task X8): prepares the app like the desktop lane's `external` run, starts Xvfb (1280 x 800) and
# runs the Playwright tests of /e2e/tests (the video is Playwright's own recorder, switched off by E2E_VIDEO=0). The exit code is the
# one of the tests (0 only when every step passed); the screenshots, the video and the JSON report are in /reports. POSIX sh.
#   /src       the desktop lane folder, read-only (copied to /work/app, where dist/ is built)
#   /e2e       infra/e2e, read-only (copied to /work/e2e)
#   /frontend-build  frontend/dist/shipcheck/browser, read-only (copied to /work/app/renderer: the app serves it as app://shipcheck)
#   /samples   the samples volume, read-only (samples.json holds the plan)
#   /reports   infra/reports/e2e, writable
set -u

IMAGE=/opt/desktop
APP=/work/app
TESTS=/work/e2e
DISPLAY_NUMBER=99
export DISPLAY=":$DISPLAY_NUMBER"
export E2E_APP_DIR=$APP
export E2E_JSON_REPORT=/reports/e2e-report.json

fail() { # $1 exit code, $2 what is wrong
    echo "e2e: $2" >&2
    exit "$1"
}

[ -n "${SHIPCHECK_SESSION_TOKEN:-}" ] || fail 3 "SHIPCHECK_SESSION_TOKEN is not set (make env, then make up EXTERNAL=1 and make e2e)"
[ -f /samples/samples.json ] || fail 3 "the samples volume has no samples.json (make samples)"
[ -f /frontend-build/index.html ] || fail 3 "the frontend production build is not mounted (make frontend-build)"
node /src/scripts/image-sync.mjs /src "$IMAGE" || fail 2 "the desktop image is out of step with package-lock.json (make desktop-image, then make e2e-image)"

mkdir -p "${HOME:-/work/home}" "$APP" "$TESTS" || fail 2 "no work folder could be made"
(cd /src && tar cf - --exclude=./node_modules --exclude=./dist --exclude=./dist-test --exclude=./coverage --exclude=./test-results \
    --exclude=./playwright-report --exclude=./renderer --exclude=./build --exclude=./release .) | (cd "$APP" && tar xf -) || fail 2 "the app could not be copied"
ln -sfn "$IMAGE/node_modules" "$APP/node_modules" || fail 2 "node_modules could not be linked"
mkdir -p "$APP/renderer" && cp -R /frontend-build/. "$APP/renderer/" || fail 2 "the renderer could not be copied"
(cd /e2e && tar cf - --exclude=./node_modules .) | (cd "$TESTS" && tar xf -) || fail 2 "the tests could not be copied"
ln -sfn "$IMAGE/node_modules" "$TESTS/node_modules" || fail 2 "node_modules could not be linked"
export E2E_LOCALES_DIR="$APP/renderer/locales"

(cd "$APP" && node scripts/build.mjs) || fail 2 "the app could not be built"
echo "e2e: app built, renderer copied ($(find "$APP/renderer" -type f | wc -l) files)"

xvfb_pid=
cleanup() {
    [ -n "$xvfb_pid" ] && kill "$xvfb_pid" 2>/dev/null
}
trap cleanup EXIT
trap 'exit 130' INT TERM

Xvfb "$DISPLAY" -screen 0 1280x800x24 -nolisten tcp >/work/xvfb.log 2>&1 &
xvfb_pid=$!
tries=0
while [ ! -S "/tmp/.X11-unix/X$DISPLAY_NUMBER" ] && [ "$tries" -lt 50 ]; do
    tries=$((tries + 1))
    sleep 0.2
done
[ -S "/tmp/.X11-unix/X$DISPLAY_NUMBER" ] || fail 2 "Xvfb did not start: $(tail -n 3 /work/xvfb.log)"

cd "$TESTS" || fail 2 "no tests folder"
start=$(date +%s)
./node_modules/.bin/playwright test -c playwright.config.ts
code=$?
echo "e2e: the tests exited $code in $(($(date +%s) - start)) s"
exit "$code"
