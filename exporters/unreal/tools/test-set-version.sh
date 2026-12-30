#!/bin/sh
# E23: `make -C exporters version` writes the plugin descriptor's `Version` (an integer) and `VersionName`. Runs the real script
# (godot/tools/set-version.sh) against scratch copies: a normal version is written, a part of 100 and a part with a leading zero
# are refused and nothing is written. E57: a target that is missing, unreadable or not writable is named, the exit is not zero
# and nothing is written; what was written is read back.
set -eu
script=/repo/exporters/godot/tools/set-version.sh
base=${1:?scratch folder}
work="$base/out"
export SHIPCHECK_TARGETS="version.gd plugin.cfg ShipCheck.uplugin"
fresh() {
  rm -rf "$base"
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
  cp "$work/ShipCheck.uplugin" "$base/before"
  if SHIPCHECK_OUT="$work" sh "$script" "$bad" > /dev/null 2>&1; then
    echo "set-version accepted $bad" >&2
    exit 1
  fi
  cmp -s "$base/before" "$work/ShipCheck.uplugin"
  [ ! -s "$work/version.gd" ]
done

# E57, "make version skipped a file it could not read and exited 0": every target, as the `version` service mounts them
# (SHIPCHECK_TARGETS unset), one of them broken at a time.
unset SHIPCHECK_TARGETS
all="version.gd plugin.cfg godot3-version.gd godot3-plugin.cfg Version.cs package.json UnrealVersion.h ShipCheck.uplugin RenpyVersion.py"
work="$base"
out="$work/out"
before="$work/before-all"
failures=0
[ "$(id -u)" != 0 ] || { echo "test-set-version: root ignores file modes, run as another user" >&2; exit 1; }
everything() {
  rm -rf "$work"
  mkdir -p "$out" "$before"
  for f in $all; do
    echo old > "$out/$f"
  done
  echo 'version="0"' > "$out/plugin.cfg"
  echo 'version="0"' > "$out/godot3-plugin.cfg"
  echo '  "version": "0.0.0",' > "$out/package.json"
  cp /repo/exporters/unreal/ShipCheck/ShipCheck.uplugin "$out/ShipCheck.uplugin"
  cp "$out"/* "$before/"
}
problem() {
  echo "set-version test: $1" >&2
  failures=$((failures + 1))
}
# refused <case> <target>: a non-zero exit, the target named, and every other target as it was.
refused() {
  code=0
  SHIPCHECK_OUT="$out" sh "$script" 1.2.3.4 > "$work/log" 2>&1 || code=$?
  [ "$code" -ne 0 ] || problem "$1 $2: exit 0"
  grep -qF "/$2" "$work/log" || problem "$1 $2: the file is not named"
  for other in $all; do
    [ "$other" = "$2" ] || cmp -s "$before/$other" "$out/$other" || problem "$1 $2: $other was written"
  done
}
everything
SHIPCHECK_OUT="$out" sh "$script" 1.2.3.4 > /dev/null || problem "the whole set: refused"
for t in $all; do
  ! cmp -s "$before/$t" "$out/$t" || problem "the whole set: $t was not written"
done
for t in $all; do
  everything
  rm "$out/$t"
  refused missing "$t"
  [ ! -e "$out/$t" ] || problem "missing $t: it was created"
  # A name that is listed but cannot be statted (here a link to itself), as `-?????????` was in the incident.
  everything
  ln -sf "$t" "$out/$t"
  refused "not statable" "$t"
  # A real EIO on read: the start of a process's own memory.
  everything
  ln -sf /proc/self/mem "$out/$t"
  refused "input/output error" "$t"
  everything
  chmod 000 "$out/$t"
  refused unreadable "$t"
  everything
  chmod 444 "$out/$t"
  refused unwritable "$t"
  cmp -s "$before/$t" "$out/$t" || problem "unwritable $t: it was written"
done
# A file whose version line the rewrite cannot find is not written as if it had worked.
for t in plugin.cfg godot3-plugin.cfg package.json ShipCheck.uplugin; do
  everything
  echo nothing > "$out/$t"
  cp "$out/$t" "$before/$t"
  refused "no version line" "$t"
done
# The read back: a `cat` that loses the write of one file and still succeeds.
everything
mkdir "$work/bin"
printf '#!/bin/sh\ncase "${1:-}" in */Version.cs) exit 0 ;; esac\nexec /bin/cat "$@"\n' > "$work/bin/cat"
chmod +x "$work/bin/cat"
if PATH="$work/bin:$PATH" SHIPCHECK_OUT="$out" sh "$script" 1.2.3.4 > "$work/log" 2>&1; then
  problem "lost write: exit 0"
fi
grep -qF "/Version.cs" "$work/log" || problem "lost write: the file is not named"
everything
if SHIPCHECK_TARGETS="version.gd nonsense" SHIPCHECK_OUT="$out" sh "$script" 1.2.3.4 > /dev/null 2>&1; then
  problem "an unknown target name: exit 0"
fi
# A list with no word in it asks for nothing: refused, not a run that writes nothing and succeeds.
for empty in " " "   " "	" "
"; do
  everything
  if SHIPCHECK_TARGETS="$empty" SHIPCHECK_OUT="$out" sh "$script" 1.2.3.4 > "$work/log" 2>&1; then
    problem "a list with no word: exit 0"
  fi
  grep -qF "names no version file" "$work/log" || problem "a list with no word: the message does not say so"
done
# A list over several lines is a list of words like any other.
everything
SHIPCHECK_TARGETS="version.gd
plugin.cfg" SHIPCHECK_OUT="$out" sh "$script" 1.2.3.4 > /dev/null 2>&1 || problem "a list over two lines: refused"
grep -qF 'version="1.2.3.4"' "$out/plugin.cfg" || problem "a list over two lines: plugin.cfg was not written"
# A file mounted for the script that its list does not know (the service and the list drifted apart) is not skipped,
# also when it cannot be statted or is hidden, in the default mode and with a narrowed list.
for extra in NewVersion.txt .hidden "two words" loop; do
  for list in "" "version.gd plugin.cfg"; do
    everything
    case "$extra" in
      loop) ln -s loop "$out/loop" ;;
      *) echo old > "$out/$extra" ;;
    esac
    if SHIPCHECK_TARGETS="$list" SHIPCHECK_OUT="$out" sh "$script" 1.2.3.4 > "$work/log" 2>&1; then
      problem "unknown entry $extra [$list]: exit 0"
    fi
    grep -qF "/$extra" "$work/log" || problem "unknown entry $extra [$list]: the file is not named"
    for other in $all; do
      cmp -s "$before/$other" "$out/$other" || problem "unknown entry $extra [$list]: $other was written"
    done
  done
done
[ "$failures" -eq 0 ] || { echo "set-version: $failures failure(s)" >&2; exit 1; }
echo "set-version: ok"
