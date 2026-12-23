#!/bin/sh
# E23: `make -C exporters version` writes the plugin descriptor's `Version` (an integer) and `VersionName`. Runs the real script
# (godot/tools/set-version.sh) against scratch copies: a normal version is written, a part of 100 and a part with a leading zero
# are refused and nothing is written.
set -eu
script=/repo/exporters/godot/tools/set-version.sh
work=${1:?scratch folder}
fresh() {
  rm -rf "$work"
  mkdir -p "$work"
  cp /repo/exporters/unreal/ShipCheck/ShipCheck.uplugin "$work/ShipCheck.uplugin"
  : > "$work/version.gd"
  echo 'version="0"' > "$work/plugin.cfg"
}
fresh
SHIPCHECK_OUT="$work" sh "$script" 1.2.3.4 > /dev/null
grep -q '"Version": 1020304,' "$work/ShipCheck.uplugin"
grep -q '"VersionName": "1.2.3",' "$work/ShipCheck.uplugin"
SHIPCHECK_OUT="$work" sh "$script" 0.8.0.0 > /dev/null
grep -q '"Version": 80000,' "$work/ShipCheck.uplugin"
grep -q '"VersionName": "0.8.0",' "$work/ShipCheck.uplugin"
for bad in 0.100.0.0 0.8.0.100 0.010.0.0 00.8.0.0 0.8.0.01 0.8.0 a.b.c.d; do
  fresh
  cp "$work/ShipCheck.uplugin" "$work/before"
  if SHIPCHECK_OUT="$work" sh "$script" "$bad" > /dev/null 2>&1; then
    echo "set-version accepted $bad" >&2
    exit 1
  fi
  cmp -s "$work/before" "$work/ShipCheck.uplugin"
  [ ! -s "$work/version.gd" ]
done
echo "set-version: ok"
