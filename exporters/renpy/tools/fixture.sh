#!/bin/sh
# Generates the Ren'Py fixture game's exports (E30, docs/exporters.md 14.9): the input files of the five formats the Ren'Py seam feeds,
# written by the plugin in the REAL Ren'Py 8.6.2 engine, in the SDK image (no network, the SDK and the repository read-only). Used by
# `make -C exporters fixture-renpy` (service exporters-fixture-renpy) and by run-sdk-tests.sh (the E30 checks).
#
#   fixture.sh <output folder>
#
# The output folder is emptied first. It gets the layout of dist/fixture/ and dist/fixture-godot3/ for the modules the seam feeds
# (performance and input are not fed in a visual novel, EX-43, and have no folder):
#   build_integrity/       the pristine Starfall build and its shipcheck.manifest.json (the `shipcheck_manifest` command)
#   session_stability/     session-001.session-stability.json (scripted clock, the periodic callback of the engine's own seam)
#   audio_cues/            session-001.audio-cues.json (two cues through the engine's real audio callback, the rest the game's calls)
#   ui_contrast/           fixture-001.ui-contrast.json (the testcase shipcheck_export_ui)
#   layout_stress/         fixture-001.layout-stress.json
#   expectations.json      what each module must find in them
# The bytes are the same on every run: the sessions are scripted with a synthetic clock, the layout is the engine's own, and no
# wall-clock value reaches a file. tools/fixture_check.py then checks the files against the conformance samples (the non-UI ones
# byte for byte but the exporter's signature line) and the expectations against the Godot 4.8 fixture's.
# Exit 0 every file written and every check passed; the first failing step stops the script with its own exit code.
set -eu

dest=${1:?usage: fixture.sh <output folder>}
work=/tmp/fixture-work
out=/tmp/fixture-out
. /repo/exporters/renpy/tools/fixture-lib.sh

rm -rf "$work" "$out" "$dest"
mkdir -p "$work" "$out"

project "$work/project"

echo "== sessions (audio cues, session stability) in the real engine"
mkdir -p "$out/audio_cues" "$out/session_stability"
FIXTURE_OUT=$out engine "$work/project" 300 "$work/sessions.txt" test fixture_sessions
cat "$work/sessions.txt"

echo "== UI contrast and layout stress (the testcase shipcheck_export_ui)"
mkdir -p "$work/ui"
FIXTURE_OUT=$work/ui engine "$work/project" 200 "$work/ui.txt" test shipcheck_export_ui
mkdir -p "$out/ui_contrast" "$out/layout_stress"
cp "$work/ui/fixture-001.ui-contrast.json" "$out/ui_contrast/"
cp "$work/ui/fixture-001.layout-stress.json" "$out/layout_stress/"
tail -n 12 "$work/ui.txt.log" | grep -i "shipcheck\|exporter\|written" || true

echo "== build manifest (the command shipcheck_manifest over the Starfall build folder)"
mkdir -p "$out/build_integrity"
cp -R "$repo/godot/fixture-project/builds/starfall/." "$out/build_integrity/"
status=0
FIXTURE_OUT=$work/ui timeout 200 "$sdk/renpy.sh" "$work/project" shipcheck_manifest --folder "$out/build_integrity" > "$work/manifest.log" 2>&1 || status=$?
if [ "$status" != 0 ]; then
  tail -n 40 "$work/manifest.log" >&2
  echo "shipcheck_manifest ended with status $status" >&2
  exit 1
fi
grep "shipcheck" "$work/manifest.log" | tail -n 3 || true

cp "$repo/renpy/fixture-project/expectations.json" "$out/expectations.json"

echo "== the checks of the files and the expectations"
"$python" -I "$repo/renpy/tools/fixture_check.py" "$out" "$repo"

mkdir -p "$dest"
cp -R "$out/." "$dest/"
echo "== fixture written to $dest"
