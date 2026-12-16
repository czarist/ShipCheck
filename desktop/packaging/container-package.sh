#!/bin/sh
# Entry of the packaging container (task D3, docker-compose.package.yml service `pkg-build`).
#
#   container-package.sh linux | windows
#
# /src is the lane folder (read-only), /stage the staged inputs (read-only: the backend app, the two
# runtimes, the PostgreSQL binaries, the frontend build, the legal files, the icon), /release the
# output. The work happens on a private copy in /work (a tmpfs owned by the running user), next to a link
# to the node_modules of the image, so nothing is written to the host except the installers and the
# cache of the tools.
set -eu

platform="${1:-linux}"
case "$platform" in
  linux | windows) ;;
  *) echo "usage: container-package.sh linux|windows" >&2; exit 64 ;;
esac

IMAGE=/opt/desktop
WORK=/work
node /src/scripts/image-sync.mjs /src "$IMAGE" || exit 2
mkdir -p "$WORK/home"
ln -sfn "$IMAGE/node_modules" "$WORK/node_modules"
(cd /src && tar cf - --exclude=./node_modules --exclude=./dist --exclude=./dist-test --exclude=./build \
  --exclude=./release --exclude=./renderer --exclude=./coverage --exclude=./test-results \
  --exclude=./playwright-report .) | (cd "$WORK" && tar xf -)
mkdir -p "$WORK/build"
ln -sfn /stage "$WORK/build/stage"

cd "$WORK"
node scripts/build.mjs
export SHIPCHECK_PKG_PLATFORM="$platform"
export SHIPCHECK_PKG_OUT=/release
exec node packaging/build.mjs "$platform"
