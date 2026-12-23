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
# The Godot 3 port's version script (E15, GDScript 1: `extends Reference`, `const VERSION = ...`), when the service mounts it
# at /out/godot3-version.gd.
if [ -f /out/godot3-version.gd ]; then
  cat > /out/godot3-version.gd <<EOG
extends Reference
## The exporter version: the root VERSION file, written here by \`make -C exporters version\`
## (DECISIONS.md #12, #21, docs/exporters.md 7). Not edited by hand.

const VERSION = "$version"
EOG
  echo "exporters: version $version written to godot3 addons/shipcheck/core/version.gd"
fi
# ... and its plugin.cfg (E17), when the service mounts it at /out/godot3-plugin.cfg.
if [ -f /out/godot3-plugin.cfg ]; then
  sed "s/^version=.*/version=\"$version\"/" /out/godot3-plugin.cfg > /tmp/godot3-plugin.cfg
  cat /tmp/godot3-plugin.cfg > /out/godot3-plugin.cfg
  echo "exporters: version $version written to godot3 addons/shipcheck/plugin.cfg"
fi
# The Unity Core's own version file (E8), when the service mounts it at /out/Version.cs.
if [ -f /out/Version.cs ]; then
  cat > /out/Version.cs <<EOV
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
# The Unity package's package.json (E9), when the service mounts it at /out/package.json: the first three parts (UPM semver).
if [ -f /out/package.json ]; then
  three=${version%.*}
  sed "s/^  \"version\": \".*\",/  \"version\": \"$three\",/" /out/package.json > /tmp/package.json
  cat /tmp/package.json > /out/package.json
  echo "exporters: version $three written to unity package.json"
fi
# The Unreal core's own version header (E20), when the service mounts it at /out/UnrealVersion.h.
if [ -f /out/UnrealVersion.h ]; then
  cat > /out/UnrealVersion.h <<EOU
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
