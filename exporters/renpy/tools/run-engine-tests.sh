#!/bin/sh
# Level 4 of docs/exporters.md 14.3 (E28): the seam in the real Ren'Py 8.6.2 engine, under Xvfb with the software renderer and the
# SDL dummy audio driver, no network. Called by run-sdk-tests.sh inside the SDK image (the SDK read-only under /opt/renpy, the
# repository read-only under /repo, everything written under /tmp). Each scenario copies the engine project of tests/engine and the
# plugin into its own folder, runs the engine once, and then tests/engine/check_level4.py (the SDK's own Python) checks what was
# written.
#   audio       a testcase: sounds played once, looped and queued reach the callback; visual and cue calls; the stability sampler
#   reload      a testcase: a rollback and a reload (Shift+R) neither rewind the capture nor start a second session
#   command     `shipcheck_capture --out <dir> --kinds audio` registered with uses_display=True: the true path starts the game
#   command_auto  the same command in a developer build with `auto_start`: the command wins, the auto session is finalised first
#   wrong       a wrong argument starts nothing
#   auto        `auto_start` in developer mode
#   release     config.developer false: no capture and no file, then the same with release_capture set
set -eu

sdk=/opt/renpy
work=${RENPY_WORK:-/tmp/renpy}
python=$sdk/lib/py3-linux-x86_64/python
export PYTHONDONTWRITEBYTECODE=1 SDL_AUDIODRIVER=dummy RENPY_RENDERER=sw RENPY_SKIP_SPLASHSCREEN=1
base=/tmp/level4
rm -rf "${base:?}"
mkdir -p "$base"

# prepare <name>: a project of its own (the engine writes .rpyc, cache and saves next to the game), an empty output folder.
prepare() {
  rm -rf "${base:?}/${1:?}"
  mkdir -p "$base/$1/project/game/shipcheck" "$base/$1/project/game/audio" "$base/$1/out"
  cp -R "$work/tests/engine/game/." "$base/$1/project/game/"
  cp -R "$work/shipcheck/." "$base/$1/project/game/shipcheck/"
  "$python" -I "$work/tools/make_wav.py" "$base/$1/project/game/audio"
}

# engine <name> <seconds> <engine arguments...>: one run under Xvfb, the output in $base/<name>/engine.log.
engine() {
  name=$1
  seconds=$2
  shift 2
  status=0
  L4_OUT="$base/$name/out" L4_RESULT="$base/$name/result.txt" timeout "$seconds" xvfb-run -a -s "-screen 0 1280x720x24" \
    "$sdk/renpy.sh" "$base/$name/project" "$@" > "$base/$name/engine.log" 2>&1 || status=$?
  echo "$status" > "$base/$name/status"
}

check() {
  timeout 120 "$python" -I "$work/tests/engine/check_level4.py" "$work" "$base" "$@" || {
    echo "level 4 check failed: $*" >&2
    tail -n 40 "$base/$1/engine.log" >&2
    exit 1
  }
}

echo "== level 4: the seam in the real engine"
prepare audio
L4_SCENARIO=audio engine audio 150 test l4_audio
check audio

prepare reload
L4_SCENARIO=reload L4_AUTO=1 engine reload 150 test l4_reload
check reload

prepare command
L4_SCENARIO=command engine command 100 shipcheck_capture --out "$base/command/out" --kinds audio --session ci_run
check command

prepare command_auto
mkdir -p "$base/command_auto/cmdout"
L4_SCENARIO=command L4_AUTO=1 engine command_auto 100 shipcheck_capture --out "$base/command_auto/cmdout" --kinds audio --session ci_run
check command_auto

prepare wrong
L4_SCENARIO=command engine wrong 100 shipcheck_capture --out "$base/wrong/out" --kinds performance
check wrong

prepare auto
L4_SCENARIO=command L4_AUTO=1 engine auto 100 run
check auto

prepare release
L4_SCENARIO=release L4_DEV=0 L4_AUTO=1 engine release 100 run
check release

prepare release_set
L4_SCENARIO=release L4_DEV=0 L4_RELEASE=1 engine release_set 100 run
check release_set
echo "== level 4: ok"
