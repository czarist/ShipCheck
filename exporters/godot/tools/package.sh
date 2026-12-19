#!/bin/sh
# `make -C exporters package` (E7): writes shipcheck-godot-<version>.zip into /dist, in the pinned Godot image.
# The repository is mounted read-only under /repo. The version is the argument (the root Makefile passes
# SHIPCHECK_VERSION) or, without one, the root VERSION file; the plugin must already carry it
# (`make version` writes core/version.gd and plugin.cfg), else the script refuses.
#
#   package.sh [<version>]
set -eu

version=${1:-}
if [ -z "$version" ]; then
  version=$(tr -d ' \r\n' < /repo/VERSION)
fi

tool=/tmp/shipcheck-package
rm -rf "$tool"
mkdir -p "$tool"
cp -R /repo/exporters/godot/tools "$tool/tools"
printf 'config_version=5\n' > "$tool/project.godot"

godot --headless --path "$tool" --script res://tools/package.gd -- \
  "--version=$version" \
  --out=/dist \
  --addon=/repo/exporters/godot/addons/shipcheck \
  --license=/repo/LICENSE \
  --notice=/repo/exporters/godot/NOTICE.txt \
  --readme=/repo/exporters/godot/README.md
