#!/bin/sh
# `make -C exporters version`: writes SHIPCHECK_VERSION (the root VERSION file, four numeric parts,
# DECISIONS.md #12 and #21) into every file of the lane that carries it, each mounted under $out. A file is
# rewritten in place (truncated, not replaced), because a bind-mounted single file cannot be renamed over.
#
# E57: nothing is skipped in silence. Every target is expected (SHIPCHECK_TARGETS, a list of the names below,
# narrows that for tests that mount only some); one that is missing, unreadable or not writable ends the run with
# its name before anything is written. The new content is prepared and checked first, and each file is read back.
# Nothing else may sit under $out: an entry that is not one of those names is a mount this script would skip.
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
three=${version%.*}
all="version.gd plugin.cfg godot3-version.gd godot3-plugin.cfg Version.cs package.json UnrealVersion.h ShipCheck.uplugin RenpyVersion.py"
# The list as words, however it is spaced; one with no word at all asks for nothing and is refused.
set -f
set -- ${SHIPCHECK_TARGETS:-$all}
set +f
[ "$#" -gt 0 ] || { echo "set-version: SHIPCHECK_TARGETS names no version file; nothing was written" >&2; exit 2; }
targets="$*"

# The repository path behind each mounted name, for the messages.
label() {
  case "$1" in
    version.gd) echo "godot/addons/shipcheck/core/version.gd" ;;
    plugin.cfg) echo "godot/addons/shipcheck/plugin.cfg" ;;
    godot3-version.gd) echo "godot3/addons/shipcheck/core/version.gd" ;;
    godot3-plugin.cfg) echo "godot3/addons/shipcheck/plugin.cfg" ;;
    Version.cs) echo "unity/Packages/com.shipcheck.exporter/Core/Version.cs" ;;
    package.json) echo "unity/Packages/com.shipcheck.exporter/package.json" ;;
    UnrealVersion.h) echo "unreal/ShipCheck/Source/ShipCheckCore/Public/Core/Version.h" ;;
    ShipCheck.uplugin) echo "unreal/ShipCheck/ShipCheck.uplugin" ;;
    RenpyVersion.py) echo "renpy/shipcheck/core/version.py" ;;
  esac
}
fail() {
  echo "set-version: $out/$1 ($(label "$1")) $2" >&2
  exit 1
}
wants() {
  case " $targets " in
    *" $1 "*) return 0 ;;
  esac
  return 1
}
for name in $targets; do
  [ -n "$(label "$name")" ] || { echo "set-version: '$name' is not a version file" >&2; exit 2; }
done

# The service and this script's list stay in step: `ls` names every entry, also one that cannot be statted.
entries=$(ls -A "$out") || { echo "set-version: $out cannot be listed; nothing was written" >&2; exit 1; }
while IFS= read -r entry; do
  if [ -n "$entry" ] && [ -z "$(label "$entry")" ]; then
    echo "set-version: $out/$entry is not a version file this script writes; nothing was written" >&2
    exit 1
  fi
done <<EOL
$entries
EOL

# The descriptor's integer Version holds each part in two digits; checked before anything is written.
number=0
if wants ShipCheck.uplugin; then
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
fi

# Every expected target first: it is there, it can be read to the end (`-r` would not see an I/O error) and it can
# be opened for writing (appending nothing changes nothing).
for name in $targets; do
  [ -f "$out/$name" ] || fail "$name" "is missing or cannot be examined; nothing was written"
  cat "$out/$name" > /dev/null 2>&1 || fail "$name" "cannot be read; nothing was written"
  (true >> "$out/$name") 2>/dev/null || fail "$name" "is not writable; nothing was written"
done

stage=$(mktemp -d)
trap 'rm -rf "$stage"' EXIT

# render <name>: the new content of one target on stdout.
render() {
  case "$1" in
    version.gd)
      cat <<EOF
extends RefCounted
## The exporter version: the root VERSION file, written here by \`make -C exporters version\`
## (DECISIONS.md #12, #21, docs/exporters.md 7). Not edited by hand.

const VERSION := "$version"
EOF
      ;;
    # The plugin's own version line, the rest of the file as it is.
    plugin.cfg | godot3-plugin.cfg) sed "s/^version=.*/version=\"$version\"/" "$out/$1" ;;
    # The Godot 3 port's version script (E15, GDScript 1: `extends Reference`, `const VERSION = ...`).
    godot3-version.gd)
      cat <<EOG
extends Reference
## The exporter version: the root VERSION file, written here by \`make -C exporters version\`
## (DECISIONS.md #12, #21, docs/exporters.md 7). Not edited by hand.

const VERSION = "$version"
EOG
      ;;
    # The Unity Core's own version file (E8).
    Version.cs)
      cat <<EOV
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
      ;;
    # The Unity package's package.json (E9): the first three parts (UPM semver).
    package.json) sed "s/^  \"version\": \".*\",/  \"version\": \"$three\",/" "$out/$1" ;;
    # The Unreal core's own version header (E20).
    UnrealVersion.h)
      cat <<EOU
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
      ;;
    # The Unreal plugin descriptor (E23): `VersionName` is the first three parts and `Version` the integer
    # MAJOR*1000000 + MINOR*10000 + PATCH*100 + BUILD (each part below 100), the one form a descriptor surely
    # accepts; the full four-part version stays in Core/Version.h.
    ShipCheck.uplugin)
      sed -e "s/^\\([[:space:]]*\"Version\": \\)[0-9]*,/\\1$number,/" -e "s/^\\([[:space:]]*\"VersionName\": \\)\".*\",/\\1\"$three\",/" "$out/$1"
      ;;
    # The Ren'Py core's version module (E27).
    RenpyVersion.py)
      cat <<EOR
"""The exporter version: the root VERSION file, written here by \`make -C exporters version\`
(DECISIONS.md #12, #21, docs/exporters.md 7). Not edited by hand."""

VERSION = "$version"
EOR
      ;;
  esac
}

# holds <name> <file>: the file carries the new version where this target keeps it.
holds() {
  case "$1" in
    version.gd) grep -qF "const VERSION := \"$version\"" "$2" ;;
    godot3-version.gd) grep -qF "const VERSION = \"$version\"" "$2" ;;
    plugin.cfg | godot3-plugin.cfg) grep -qF "version=\"$version\"" "$2" ;;
    Version.cs | UnrealVersion.h) grep -qF "Value = \"$version\";" "$2" ;;
    package.json) grep -qF "\"version\": \"$three\"," "$2" ;;
    ShipCheck.uplugin) grep -qF "\"Version\": $number," "$2" && grep -qF "\"VersionName\": \"$three\"," "$2" ;;
    RenpyVersion.py) grep -qF "VERSION = \"$version\"" "$2" ;;
  esac
}

for name in $targets; do
  render "$name" > "$stage/$name" || fail "$name" "could not be rewritten; nothing was written"
  holds "$name" "$stage/$name" || fail "$name" "has no version line to rewrite; nothing was written"
done

half="; the version files may be half written, check git diff"
for name in $targets; do
  cat "$stage/$name" > "$out/$name" || fail "$name" "could not be written$half"
  cmp -s "$stage/$name" "$out/$name" || fail "$name" "does not hold the new version when read back$half"
done

# What was written, in one line per part of the lane (the plugin's two files share a line).
for name in $targets; do
  case "$name" in
    version.gd) what="$version written to addons/shipcheck/core/version.gd" ;;
    plugin.cfg) what="$version written to addons/shipcheck/plugin.cfg" ;;
    godot3-version.gd) what="$version written to godot3 addons/shipcheck/core/version.gd" ;;
    godot3-plugin.cfg) what="$version written to godot3 addons/shipcheck/plugin.cfg" ;;
    Version.cs) what="$version written to unity Core/Version.cs" ;;
    package.json) what="$three written to unity package.json" ;;
    UnrealVersion.h) what="$version written to unreal Core/Version.h" ;;
    ShipCheck.uplugin) what="$three ($number) written to unreal ShipCheck.uplugin" ;;
    RenpyVersion.py) what="$version written to renpy shipcheck/core/version.py" ;;
  esac
  if [ "$name" = version.gd ] && wants plugin.cfg; then
    what="$what and addons/shipcheck/plugin.cfg"
  elif [ "$name" = plugin.cfg ] && wants version.gd; then
    continue
  fi
  echo "exporters: version $what"
done
