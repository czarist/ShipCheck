#!/bin/sh
# `make -C exporters version`: writes SHIPCHECK_VERSION (the root VERSION file, four numeric parts,
# DECISIONS.md #12 and #21) into the plugin's version script, mounted at $out/version.gd. The file is
# rewritten in place (truncated, not replaced), because a bind-mounted single file cannot be renamed over.
set -eu

out="${SHIPCHECK_OUT:-/out}"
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

# A part with a leading zero is refused: shell arithmetic would read `010` as octal, and `08` as an error.
for part in $(echo "$version" | tr . ' '); do
  case "$part" in
    0?*) echo "set-version: a part of '$version' has a leading zero" >&2; exit 2 ;;
  esac
done
# The descriptor's integer Version holds each part in two digits; checked before anything is written.
if [ -f "$out/ShipCheck.uplugin" ]; then
  for part in $(echo "$version" | tr . ' '); do
    if [ "$part" -gt 99 ]; then
      echo "set-version: a part of '$version' is above 99 and does not fit the descriptor's integer Version" >&2
      exit 2
    fi
  done
fi

cat > $out/version.gd <<EOF
extends RefCounted
## The exporter version: the root VERSION file, written here by \`make -C exporters version\`
## (DECISIONS.md #12, #21, docs/exporters.md 7). Not edited by hand.

const VERSION := "$version"
EOF
# The plugin's own version line (plugin.cfg, mounted at $out/plugin.cfg), rewritten in place the same way.
sed "s/^version=.*/version=\"$version\"/" $out/plugin.cfg > /tmp/plugin.cfg
cat /tmp/plugin.cfg > $out/plugin.cfg
echo "exporters: version $version written to addons/shipcheck/core/version.gd and addons/shipcheck/plugin.cfg"
# The Godot 3 port's version script (E15, GDScript 1: `extends Reference`, `const VERSION = ...`), when the service mounts it
# at $out/godot3-version.gd.
if [ -f $out/godot3-version.gd ]; then
  cat > $out/godot3-version.gd <<EOG
extends Reference
## The exporter version: the root VERSION file, written here by \`make -C exporters version\`
## (DECISIONS.md #12, #21, docs/exporters.md 7). Not edited by hand.

const VERSION = "$version"
EOG
  echo "exporters: version $version written to godot3 addons/shipcheck/core/version.gd"
fi
# ... and its plugin.cfg (E17), when the service mounts it at $out/godot3-plugin.cfg.
if [ -f $out/godot3-plugin.cfg ]; then
  sed "s/^version=.*/version=\"$version\"/" $out/godot3-plugin.cfg > /tmp/godot3-plugin.cfg
  cat /tmp/godot3-plugin.cfg > $out/godot3-plugin.cfg
  echo "exporters: version $version written to godot3 addons/shipcheck/plugin.cfg"
fi
# The Unity Core's own version file (E8), when the service mounts it at $out/Version.cs.
if [ -f $out/Version.cs ]; then
  cat > $out/Version.cs <<EOV
namespace ShipCheck.Exporters.Core
{
    /// <summary>
    /// The exporter version: the root VERSION file, written here by \`make -C exporters version\`
    /// (DECISIONS.md #12, #21, docs/exporters.md 7). Not edited by hand.
    /// </summary>
    public static class Version
    {
        public const string Value = "$version";
    }
}
EOV
  echo "exporters: version $version written to unity Core/Version.cs"
fi
# The Unity package's package.json (E9), when the service mounts it at $out/package.json: the first three parts (UPM semver).
if [ -f $out/package.json ]; then
  three=${version%.*}
  sed "s/^  \"version\": \".*\",/  \"version\": \"$three\",/" $out/package.json > /tmp/package.json
  cat /tmp/package.json > $out/package.json
  echo "exporters: version $three written to unity package.json"
fi
# The Unreal core's own version header (E20), when the service mounts it at $out/UnrealVersion.h.
if [ -f $out/UnrealVersion.h ]; then
  cat > $out/UnrealVersion.h <<EOU
#pragma once

namespace shipcheck {
namespace exporters {

// The exporter version: the root VERSION file, written here by \`make -C exporters version\`
// (DECISIONS.md #12, #21, docs/exporters.md 7). Not edited by hand.
class Version {
 public:
  static constexpr const char* Value = "$version";
};

}  // namespace exporters
}  // namespace shipcheck
EOU
  echo "exporters: version $version written to unreal Core/Version.h"
fi
# The Unreal plugin descriptor (E23), when the service mounts it at $out/ShipCheck.uplugin: `VersionName` is the first three
# parts and `Version` the integer MAJOR*1000000 + MINOR*10000 + PATCH*100 + BUILD (each part below 100), the one form a
# descriptor surely accepts; the full four-part version stays in Core/Version.h.
if [ -f $out/ShipCheck.uplugin ]; then
  three=${version%.*}
  major=${version%%.*}
  rest=${version#*.}
  minor=${rest%%.*}
  rest=${rest#*.}
  patch=${rest%%.*}
  build=${rest#*.}
  for part in "$major" "$minor" "$patch" "$build"; do
    if [ "$part" -gt 99 ]; then
      echo "set-version: a part of '$version' is above 99 and does not fit the descriptor's integer Version" >&2
      exit 2
    fi
  done
  number=$((major * 1000000 + minor * 10000 + patch * 100 + build))
  sed -e "s/^\\([[:space:]]*\"Version\": \\)[0-9]*,/\\1$number,/" -e "s/^\\([[:space:]]*\"VersionName\": \\)\".*\",/\\1\"$three\",/" $out/ShipCheck.uplugin > /tmp/ShipCheck.uplugin
  cat /tmp/ShipCheck.uplugin > $out/ShipCheck.uplugin
  echo "exporters: version $three ($number) written to unreal ShipCheck.uplugin"
fi
# The Ren'Py core's version module (E27), when the service mounts it at $out/RenpyVersion.py.
if [ -f $out/RenpyVersion.py ]; then
  cat > $out/RenpyVersion.py <<EOR
"""The exporter version: the root VERSION file, written here by \`make -C exporters version\`
(DECISIONS.md #12, #21, docs/exporters.md 7). Not edited by hand."""

VERSION = "$version"
EOR
  echo "exporters: version $version written to renpy shipcheck/core/version.py"
fi
