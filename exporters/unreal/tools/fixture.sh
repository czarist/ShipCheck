#!/bin/sh
# The SCRIPTED fixture of the Unreal exporter (E24, docs/exporters.md 13.7). Used by `make -C exporters fixture-unreal`
# (service exporters-fixture-unreal) and by run-tests.sh. The repository parts it reads are mounted read-only under /repo;
# the tree is copied into /tmp, where the build writes, so nothing in the working tree changes.
#
#   fixture.sh <output folder>
#
# No Unreal Engine takes part: the sessions are the conformance rows fed to the core's captures with a synthetic clock, the
# manifest is the core's builder over the Starfall build folder, and the UI files come from a hand-written scene description
# (unreal/fixture/scenes.json) served to the editor module's own plain glue. A green round trip over these files proves
# nothing about Unreal. The output folder is emptied first; it gets the layout of dist/fixture/ and dist/fixture-godot3/:
#   build_integrity/       the pristine Starfall build and its shipcheck.manifest.json
#   performance_budget/    session-001.perf-capture.json
#   session_stability/     session-001.session-stability.json
#   input_sequence/        session-a-001.input-sequence.json, session-b-001.input-sequence.json
#   audio_cues/            session-001.audio-cues.json
#   ui_contrast/           fixture-default-001.ui-contrast.json
#   layout_stress/         fixture-001.layout-stress.json
#   expectations.json      what each module must find in them
# The bytes are the same on every run: no wall-clock value reaches a file. The program checks its own output (the non-UI
# files against the conformance samples and the non-UI expectations against the Godot 4.8 fixture's) and exits 1 on any
# difference. Exit 0 every file written and every check passed.
set -eu

dest=${1:?usage: fixture.sh <output folder>}
repo=/repo/exporters
work=/tmp/shipcheck-unreal-fixture
out=/tmp/shipcheck-unreal-fixture-out

rm -rf "$work" "$out" "$dest"
mkdir -p "$work" "$out"
cp -R "$repo/unreal/ShipCheck" "$repo/unreal/fixture" "$work/"

core="$work/ShipCheck/Source/ShipCheckCore"
runtime="$work/ShipCheck/Source/ShipCheckRuntime"
editor="$work/ShipCheck/Source/ShipCheckEditor"
flags="-std=c++17 -fno-exceptions -fno-rtti -Wall -Wextra -Wpedantic -Wconversion -Werror -O1 -I$core/Public -I$runtime/Public -I$editor/Public"
jobs=$(nproc 2>/dev/null || echo 2)

echo "== core and plain glue"
mkdir -p "$work/obj"
(cd "$core/Private" && find Core -name '*.cpp' | sort) | while IFS= read -r f; do echo "$core/Private/$f $work/obj/core_$(echo "$f" | tr '/' '_').o"; done > "$work/objects.list"
for f in "$runtime"/Private/Plain/*.cpp "$editor"/Private/EditorPlain/*.cpp; do echo "$f $work/obj/glue_$(basename "$f").o"; done >> "$work/objects.list"
# shellcheck disable=SC2086
xargs -P "$jobs" -L 1 sh -c 'g++ '"$flags"' -c "$0" -o "$1"' < "$work/objects.list"
# shellcheck disable=SC2046
g++ -std=c++17 -Wall -Wextra -Wpedantic -Werror -O1 "-I$core/Public" "-I$runtime/Public" "-I$editor/Public" \
  "$work/fixture/fixture_main.cpp" $(awk '{print $2}' "$work/objects.list") -o "$work/fixture-program"

echo "== scripted sessions, manifest and scene description"
"$work/fixture-program" "$out" "$repo/conformance" "$repo/godot/fixture-project" "$work/fixture"

mkdir -p "$dest"
cp -R "$out/." "$dest/"
echo "== scripted fixture written to $dest"
