#!/bin/sh
# Generates the Godot 3 fixture game's exports (E17): every input file of the seven formats, written by the plugin
# in the pinned Godot 3.6.3 image. Used by `make -C exporters fixture-godot3` (service exporters-fixture-godot3)
# and by the E17 tests; the repository is mounted read-only under /repo and the project is copied into /tmp
# first, so nothing in the working tree changes.
#
#   fixture.sh <output folder>
#
# The output folder is emptied first. It gets one folder per module (the names of the module ids) and the
# expectations next to them:
#   build_integrity/       the pristine Starfall build and its shipcheck.manifest.json
#   performance_budget/    session-001.perf-capture.json
#   session_stability/     session-001.session-stability.json
#   input_sequence/        session-a-001.input-sequence.json, session-b-001.input-sequence.json
#   audio_cues/            session-001.audio-cues.json
#   ui_contrast/           fixture-default-001.ui-contrast.json
#   layout_stress/         fixture-001.layout-stress.json
#   expectations.json      what each module must find in them (exporters/README.md, "The fixture project")
# The bytes are the same on every run: the sessions are scripted with a synthetic clock, the layout is the
# engine's own and no wall-clock value reaches a file.
# Exit 0 every file written; the first failing step stops the script with its own exit code.
set -eu

dest=${1:?usage: fixture.sh <output folder>}
work=/tmp/shipcheck-fixture
out=/tmp/shipcheck-fixture-out
repo=/repo/exporters

rm -rf "$work" "$out" "$dest"
mkdir -p "$out"
cp -R "$repo/godot3/fixture-project" "$work"
mkdir -p "$work/addons"
cp -R "$repo/godot3/addons/shipcheck" "$work/addons/shipcheck"

godot_run() {
  # The image's Godot is the headless server build; the layout runs in a viewport that is never drawn.
  godot --path "$work" --script "$@"
}

echo "== sessions (performance, stability, input, audio)"
godot_run res://harness/replay.gd -- "--out=$out" "--conformance=$repo/conformance"

echo "== build manifest"
mkdir -p "$out/build_integrity"
cp -R "$work/builds/starfall/." "$out/build_integrity/"
godot_run res://addons/shipcheck/editor/write_manifest.gd -- "--manifest-folder=$out/build_integrity"

echo "== UI contrast and layout stress"
mkdir -p "$out/ui_contrast" "$out/layout_stress"
godot_run res://addons/shipcheck/editor/write_ui.gd -- --formats=ui_contrast "--ui-out=$out/ui_contrast"
godot_run res://addons/shipcheck/editor/write_ui.gd -- --formats=layout_stress "--ui-out=$out/layout_stress"

cp "$work/expectations.json" "$out/expectations.json"

# The captures were written in the container's own /tmp (a bind mounted folder can be slow, one small write
# per spool flush); the finished files are copied to the destination in one go.
mkdir -p "$dest"
cp -R "$out/." "$dest/"
echo "== fixture written to $dest"
