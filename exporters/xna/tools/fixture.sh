#!/bin/sh
# Generates the MonoGame fixture game's exports (E51, docs/exporters.md 15.6): the input files of the five formats the
# MonoGame seam feeds, written inside a real MonoGame game under Xvfb and the software renderer, in the pinned image (no
# network, the repository read-only). Used by `make -C exporters fixture-monogame` (service exporters-fixture-monogame)
# and by run-tests.sh (level 4).
#
#   fixture.sh <output folder>
#
# The output folder is emptied first. It gets the layout of the other fixtures for the modules the seam feeds (UI contrast
# and layout stress have no marks API yet and have no folder):
#   build_integrity/       the pristine Starfall build and its shipcheck.manifest.json (the tool shipcheck-manifest)
#   performance_budget/    session-001.perf-capture.json
#   session_stability/     session-001.session-stability.json
#   input_sequence/        session-a-001.input-sequence.json, session-b-001.input-sequence.json
#   audio_cues/            session-001.audio-cues.json
#   expectations.json      what each module must find in them
# The bytes are the same on every run: the sessions are scripted and no wall-clock value reaches a file.
# Exit 0 every file written; the first failing step stops the script with its own exit code.
set -eu

dest=${1:?usage: fixture.sh <output folder>}
repo=/repo/exporters
work=/tmp/fixture-work
out=/tmp/fixture-out

rm -rf "$work" "$out" "$dest"
mkdir -p "$work/exporters" "$out" /tmp/home
export HOME=/tmp/home
cp -R "$repo/xna" "$repo/unity" "$work/exporters/"
cd "$work/exporters/xna"

for project in tests/SeamGame/SeamGame.csproj tool/ShipCheck.Manifest.csproj; do
  dotnet restore "$project" --locked-mode -p:NuGetAudit=false -v quiet
  dotnet build "$project" --no-restore -c Release -v quiet -nologo
done

echo "== sessions (performance, stability, input, audio) in MonoGame under Xvfb"
status=0
SDL_AUDIODRIVER=dummy ALSOFT_DRIVERS=null XVFB_EXEC_LOG="$work/xvfb.log" timeout -k 10 300 sh "$repo/renpy/tools/xvfb-exec.sh" 320x180x24 \
  dotnet tests/SeamGame/bin/Release/net8.0/SeamGame.dll fixture "$out" "$repo/conformance" > "$work/sessions.txt" 2>&1 || status=$?
cat "$work/sessions.txt"
if [ "$status" != 0 ]; then
  cat "$work/xvfb.log" >&2 || true
  echo "the fixture game ended with status $status" >&2
  exit 1
fi

echo "== build manifest (shipcheck-manifest over the Starfall build folder)"
mkdir -p "$out/build_integrity"
cp -R "$repo/godot/fixture-project/builds/starfall/." "$out/build_integrity/"
dotnet tool/bin/Release/net8.0/shipcheck-manifest.dll --manifest-folder "$out/build_integrity" --settings fixture-game/manifest-settings.json

cp fixture-game/expectations.json "$out/expectations.json"
mkdir -p "$dest"
cp -R "$out/." "$dest/"
echo "== fixture written to $dest"
