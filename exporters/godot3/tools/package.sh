#!/bin/sh
# `make -C exporters package-godot3` (E17): writes shipcheck-godot3-<version>.zip into /dist, in the pinned Godot
# 3.6.3 image. The repository is mounted read-only under /repo. The version is the argument (the root Makefile
# passes SHIPCHECK_VERSION) or, without one, the root VERSION file; the plugin must already carry it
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
cp -R /repo/exporters/godot3/tools "$tool/tools"
printf 'config_version=4\n' > "$tool/project.godot"

godot --path "$tool" --script res://tools/package.gd -- \
  "--version=$version" \
  --out=/dist \
  --addon=/repo/exporters/godot3/addons/shipcheck \
  --license=/repo/LICENSE \
  --notice=/repo/exporters/godot3/NOTICE.txt \
  --readme=/repo/exporters/godot3/README.md
