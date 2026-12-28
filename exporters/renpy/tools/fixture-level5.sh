#!/bin/sh
# Level 5 of docs/exporters.md 14.3 (E30), in the SDK image: the fixture game distributed by the engine's own launcher and the plugin's
# guard run from the built package. Called by run-sdk-tests.sh (`make -C exporters test-renpy`); no network, the SDK read-only.
#   A  the default distribution (the plugin's own `build.classify` line in place): `launcher distribute --package pc --format directory`
#      holds no file of the plugin (the U of 14.5, now V); the manifest command run by the project's engine over it lists the files of
#      the package with the sizes and the SHA-256 that an independent walk computes (tools/level5_check.py)
#   B  a second distribution with that line removed, so that the plugin is in the package: run from the built package (where
#      `config.developer` is false, V), a capture with no opt-in is refused (`exporter.release_blocked`) and writes nothing, and the
#      same capture with `release_capture` set records
set -eu

. /repo/exporters/renpy/tools/fixture-lib.sh
work=/tmp/level5
rm -rf "$work"
mkdir -p "$work"

# distribute <project> <destination> <label>: the engine's own launcher; the built folder is <destination>/StarfallFixture-pc.
distribute() {
  status=0
  timeout 400 "$sdk/renpy.sh" "$sdk/launcher" distribute "$1" --package pc --format directory --destination "$2" > "$work/$3.log" 2>&1 || status=$?
  if [ "$status" != 0 ]; then
    tail -n 20 "$work/$3.log" >&2
    echo "distribute ($3) failed with status $status" >&2
    exit 1
  fi
  [ -f "$2/StarfallFixture-pc/game/script_version.txt" ] || { echo "distribute ($3) made no package" >&2; exit 1; }
}

echo "== level 5 A: the default distribution, without the plugin"
mkdir -p "$work/a"
project "$work/a/project"
distribute "$work/a/project" "$work/a/dist" a
built=$work/a/dist/StarfallFixture-pc
echo "   distribute made $(find "$built" -type f | wc -l) files"
status=0
FIXTURE_MANIFEST=package timeout 200 "$sdk/renpy.sh" "$work/a/project" shipcheck_manifest --folder "$built" > "$work/a/manifest.log" 2>&1 || status=$?
if [ "$status" != 0 ]; then
  tail -n 20 "$work/a/manifest.log" >&2
  echo "shipcheck_manifest over the built package ended with status $status" >&2
  exit 1
fi
"$python" -I "$repo/renpy/tools/level5_check.py" package "$built"

# The check must be able to fail: it exits exactly 1 and says what it saw, on a manifest whose first hash is changed, and on a build that
# holds a file of the plugin. (A planted failure that the check missed would pass any package.)
expect_red() {
  text=$1
  shift
  status=0
  "$@" > "$work/red.log" 2>&1 || status=$?
  if [ "$status" != 1 ] || ! grep -q -- "$text" "$work/red.log"; then
    cat "$work/red.log"
    echo "the check did not fail the way it must on a planted defect (status $status, expected 1 with: $text)" >&2
    exit 1
  fi
}
cp "$built/shipcheck.manifest.json" "$work/a/manifest.good"
"$python" -I -c "
import json, sys
path = sys.argv[1]
document = json.load(open(path))
document['files'][0]['sha256'] = '0' * 64
json.dump(document, open(path, 'w'))
" "$built/shipcheck.manifest.json"
expect_red "manifest entries differ from an independent size and SHA-256" "$python" -I "$repo/renpy/tools/level5_check.py" package "$built"
cp "$work/a/manifest.good" "$built/shipcheck.manifest.json"
mkdir -p "$built/game/shipcheck"
expect_red "holds the plugin's folder" "$python" -I "$repo/renpy/tools/level5_check.py" package "$built"
rmdir "$built/game/shipcheck"
"$python" -I "$repo/renpy/tools/level5_check.py" package "$built" > /dev/null

# The default distribution must also START and END cleanly without the plugin: the game's own init must not import it unguarded
# (regression test "a_distribution_without_the_plugin_fails_at_init", CodeRabbit on #20). FIXTURE_QUIT makes the story end by itself.
status=0
(cd "$built" && FIXTURE_QUIT=1 timeout 100 sh "$repo/renpy/tools/xvfb-exec.sh" 1280x720x24 ./StarfallFixture.sh "$built" > "$work/a/launch.log" 2>&1) || status=$?
if [ "$status" != 0 ] || grep -q "Traceback\|An exception has occurred\|ModuleNotFoundError\|ImportError" "$work/a/launch.log"; then
  tail -n 25 "$work/a/launch.log" >&2
  echo "the default distribution, without the plugin, did not start and end cleanly (status $status)" >&2
  exit 1
fi
echo "   the default distribution starts and ends cleanly without the plugin"

echo "== level 5 B: the plugin left in the package, run from the built package"
mkdir -p "$work/b"
project "$work/b/project"
# the exclusion line is the first statement of the plugin's init block: take it out and keep the block valid
sed 's|^    build.classify("game/shipcheck.*$|    pass|' "$work/b/project/game/shipcheck/seam.rpy" > "$work/b/seam.rpy"
if cmp -s "$work/b/seam.rpy" "$work/b/project/game/shipcheck/seam.rpy"; then
  echo "the exclusion line was not found in seam.rpy" >&2
  exit 1
fi
cp "$work/b/seam.rpy" "$work/b/project/game/shipcheck/seam.rpy"
distribute "$work/b/project" "$work/b/dist" b
built=$work/b/dist/StarfallFixture-pc
[ -f "$built/game/shipcheck/seam.rpy" ] || { echo "the plugin is not in the package made without the exclusion line" >&2; exit 1; }
echo "   the plugin is in this package, as expected"

mkdir -p "$work/b/out-blocked" "$work/b/out-open"
# The package's own launcher takes the package folder as its first argument. A refused capture ends the run with the status 0 (the
# command ends the game), so the proof is the log line and the empty folder.
(cd "$built" && timeout 100 sh "$repo/renpy/tools/xvfb-exec.sh" 1280x720x24 ./StarfallFixture.sh "$built" shipcheck_capture --out "$work/b/out-blocked" --kinds audio > "$work/b/blocked.log" 2>&1) || {
  tail -n 20 "$work/b/blocked.log" >&2
  echo "the built package ended with a failure on a refused capture" >&2
  exit 1
}
(cd "$built" && FIXTURE_RELEASE_CAPTURE=1 FIXTURE_QUIT=1 timeout 100 sh "$repo/renpy/tools/xvfb-exec.sh" 1280x720x24 ./StarfallFixture.sh "$built" shipcheck_capture --out "$work/b/out-open" --kinds audio > "$work/b/open.log" 2>&1) || {
  tail -n 20 "$work/b/open.log" >&2
  echo "the built package ended with a failure on the opted-in capture" >&2
  exit 1
}
"$python" -I "$repo/renpy/tools/level5_check.py" guard "$built" "$work/b/blocked.log" "$work/b/out-blocked" "$work/b/open.log" "$work/b/out-open"
# ... and the guard check is red on a refused capture that left a file, and on a log that does not say it was refused.
: > "$work/b/out-blocked/session-001.audio-cues.json"
expect_red "a refused capture left files" "$python" -I "$repo/renpy/tools/level5_check.py" guard "$built" "$work/b/blocked.log" "$work/b/out-blocked" "$work/b/open.log" "$work/b/out-open"
rm "$work/b/out-blocked/session-001.audio-cues.json"
expect_red "is not refused with exporter.release_blocked" "$python" -I "$repo/renpy/tools/level5_check.py" guard "$built" "$work/b/open.log" "$work/b/out-blocked" "$work/b/open.log" "$work/b/out-open"
echo "== level 5: ok"
