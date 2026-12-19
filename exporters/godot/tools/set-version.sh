#!/bin/sh
# `make -C exporters version`: writes SHIPCHECK_VERSION (the root VERSION file, four numeric parts,
# DECISIONS.md #12 and #21) into the plugin's version script, mounted at /out/version.gd. The file is
# rewritten in place (truncated, not replaced), because a bind-mounted single file cannot be renamed over.
set -eu

version="${1:-}"
case "$version" in
  *[!0-9.]* | "" | .* | *. | *..*)
    echo "set-version: '$version' is not MAJOR.MINOR.PATCH.BUILD" >&2
    exit 2
    ;;
esac
case "$version" in
  *.*.*.*.*) echo "set-version: '$version' is not MAJOR.MINOR.PATCH.BUILD" >&2; exit 2 ;;
  *.*.*.*) ;;
  *) echo "set-version: '$version' is not MAJOR.MINOR.PATCH.BUILD" >&2; exit 2 ;;
esac

cat > /out/version.gd <<EOF
extends RefCounted
## The exporter version: the root VERSION file, written here by \`make -C exporters version\`
## (DECISIONS.md #12, #21, docs/exporters.md 7). Not edited by hand.

const VERSION := "$version"
EOF
# The plugin's own version line (plugin.cfg, mounted at /out/plugin.cfg), rewritten in place the same way.
sed "s/^version=.*/version=\"$version\"/" /out/plugin.cfg > /tmp/plugin.cfg
cat /tmp/plugin.cfg > /out/plugin.cfg
echo "exporters: version $version written to addons/shipcheck/core/version.gd and addons/shipcheck/plugin.cfg"
