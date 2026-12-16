#!/bin/sh
# Entry of the container `e2e-app` (task X9, `make e2e-mcp`): prepares the app like infra/e2e/run.sh, starts Xvfb (1280 x 800) and
# the real Electron app with Chromium remote debugging on 127.0.0.1:9222, and stays up until stopped (`make e2e-mcp-down`). The
# debugging port is only for the MCP container that shares this network namespace; nothing is published. POSIX sh.
#   /src /e2e /frontend-build /samples  read-only, as in run.sh        /reports  infra/reports/e2e-mcp, writable
set -u

IMAGE=/opt/desktop
APP=/work/app
DISPLAY_NUMBER=99
DEBUG_PORT=9222
export DISPLAY=":$DISPLAY_NUMBER"

fail() { # $1 exit code, $2 what is wrong
    echo "e2e-mcp: $2" >&2
    exit "$1"
}

[ -n "${SHIPCHECK_SESSION_TOKEN:-}" ] || fail 3 "SHIPCHECK_SESSION_TOKEN is not set (make env, then make up EXTERNAL=1 and make e2e-mcp)"
[ -f /samples/samples.json ] || fail 3 "the samples volume has no samples.json (make samples)"
[ -f /frontend-build/index.html ] || fail 3 "the frontend production build is not mounted (make frontend-build)"
node /src/scripts/image-sync.mjs /src "$IMAGE" || fail 2 "the desktop image is out of step with package-lock.json (make desktop-image, then make e2e-image e2e-mcp-image)"

mkdir -p "${HOME:-/work/home}" "$APP" || fail 2 "no work folder could be made"
(cd /src && tar cf - --exclude=./node_modules --exclude=./dist --exclude=./dist-test --exclude=./coverage --exclude=./test-results \
    --exclude=./playwright-report --exclude=./renderer --exclude=./build --exclude=./release .) | (cd "$APP" && tar xf -) || fail 2 "the app could not be copied"
ln -sfn "$IMAGE/node_modules" "$APP/node_modules" || fail 2 "node_modules could not be linked"
mkdir -p "$APP/renderer" && cp -R /frontend-build/. "$APP/renderer/" || fail 2 "the renderer could not be copied"
(cd "$APP" && node scripts/build.mjs) || fail 2 "the app could not be built"
echo "e2e-mcp: app built, renderer copied ($(find "$APP/renderer" -type f | wc -l) files)"

pids=
cleanup() {
    for pid in $pids; do kill "$pid" 2>/dev/null; done
}
trap cleanup EXIT
trap 'exit 143' INT TERM

Xvfb "$DISPLAY" -screen 0 1280x800x24 -nolisten tcp >/work/xvfb.log 2>&1 &
pids="$!"
tries=0
while [ ! -S "/tmp/.X11-unix/X$DISPLAY_NUMBER" ] && [ "$tries" -lt 50 ]; do
    tries=$((tries + 1))
    sleep 0.2
done
[ -S "/tmp/.X11-unix/X$DISPLAY_NUMBER" ] || fail 2 "Xvfb did not start: $(tail -n 3 /work/xvfb.log)"

echo "e2e-mcp: starting the app, remote debugging on 127.0.0.1:$DEBUG_PORT (inside this container only)"
cd "$APP" || fail 2 "no app folder"
./node_modules/.bin/electron "$APP" --no-sandbox --disable-gpu --disable-dev-shm-usage "--user-data-dir=$HOME/user-data" \
    "--remote-debugging-port=$DEBUG_PORT" &
electron_pid=$!
pids="$pids $electron_pid"
# The view-only live view of the app page on port 6080 (published to 127.0.0.1 only by Compose); a second CDP client, it never types.
node /e2e/viewer.mjs &
pids="$pids $!"
wait "$electron_pid"
code=$?
echo "e2e-mcp: the app exited $code" >&2
exit "$code"
