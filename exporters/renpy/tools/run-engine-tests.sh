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
#   ui          the testcase `shipcheck_export_ui` (E29): a declared screen shown, rendered at the virtual size, walked, written
#   ui_size     the same testcase with another virtual size set at init (`config.screen_width` and `config.screen_height`, EX-53): the layout is written at that size
#   ui_refused  the same testcase with `ui_strict`: the engine must end with a non-zero status and write nothing
#   template_preferences  (E32, R9, E33) the SDK's own `preferences` screen with no marks: its texts sit in a viewport and their full path ids are 117 characters, but the ids drop the structure-only segments (EX-54), so it is written, status 0, every id at most 64
#   template_preferences_skip  the same screen with one `skip` mark on its viewport (keyed by the full path, as before): written, status 0, nothing below the viewport
#   template_confirm  (E32, R9) the SDK's own modal `confirm` screen: exported (a timed pause holds while a modal screen is shown, so the export hung)
#   ui_blocked, ui_stuck, ui_except, ui_finally, ui_raise, ui_left, ui_hide, ui_hidestuck  (E59) declared screens that block, raise or leave the export: named in the log with a stable code, the run fails
#   tags        the text tags that leave the size alone ({i}, {u}, {s}) against one that does not
#   window      the question of 14.6 (E29): the real frame stays at the virtual size when the window is resized, and `render` at
#               another size is not what the window shows
#   package     level 5 (E29): `launcher distribute --format directory`, then `shipcheck_manifest --folder <the build>` run by the
#               project's engine; the second run and a folder under game/ are refused with the exit status 1
# L4_ONLY="ui package" runs only the named scenarios (a way to repeat one while working on it; the full run leaves it unset).
set -eu

sdk=/opt/renpy
work=${RENPY_WORK:-/tmp/renpy}
python=$sdk/lib/py3-linux-x86_64/python
export PYTHONDONTWRITEBYTECODE=1 SDL_AUDIODRIVER=dummy RENPY_RENDERER=sw RENPY_SKIP_SPLASHSCREEN=1
base=/tmp/level4
rm -rf "${base:?}"
mkdir -p "$base"

# template <name>: the SDK's own template screens (the_question's screens.rpy, gui.rpy, options.rpy and gui/ images) copied into the
# project of a scenario at run time, so the default `preferences` and `confirm` screens are exported as a real game has them. Nothing
# of the SDK is kept in the repository.
template() {
  for file in screens.rpy gui.rpy options.rpy; do
    cp "$sdk/the_question/game/$file" "$base/$1/project/game/$file"
  done
  cp -R "$sdk/the_question/game/gui" "$base/$1/project/game/gui"
}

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
  # Not `xvfb-run`, which hung once on GitHub with no output at all (E42, tools/xvfb-exec.sh). A run that times out gets SIGABRT first,
  # and the engine's faulthandler writes the stack of every thread into engine.log; runner.log names the phase it stopped in.
  # With `--foreground` the signal goes to xvfb-exec.sh alone, which stops the command and Xvfb itself; a grandchild of the engine is
  # not signalled directly and goes when Xvfb or the container does. (`renpy.sh` ends in `exec`, so the signal reaches the Python process.)
  L4_OUT="$base/$name/out" L4_RESULT="$base/$name/result.txt" XVFB_EXEC_LOG="$base/$name/runner.log" XVFB_EXEC_ABORT_DUMP=1 \
    PYTHONFAULTHANDLER=1 timeout --foreground -k 30 "$seconds" sh "$work/tools/xvfb-exec.sh" "${L4_SCREEN:-1280x720}x24" \
    "$sdk/renpy.sh" "$base/$name/project" "$@" > "$base/$name/engine.log" 2>&1 || status=$?
  echo "$status" > "$base/$name/status"
}

check() {
  timeout 120 "$python" -I "$work/tests/engine/check_level4.py" "$work" "$base" "$@" || {
    echo "level 4 check failed: $*" >&2
    # what the run had produced so far (E42): the phases the runner passed, then the engine's own output (after a timeout it holds the
    # stack of every thread)
    [ ! -f "$base/$1/runner.log" ] || { echo "-- $1 runner.log" >&2; cat "$base/$1/runner.log" >&2; }
    echo "-- $1 engine.log (last 80 lines)" >&2
    tail -n 80 "$base/$1/engine.log" >&2
    exit 1
  }
}

want() {
  [ -z "${L4_ONLY:-}" ] || case " $L4_ONLY " in *" $1 "*) return 0 ;; *) return 1 ;; esac
}

echo "== level 4: the seam in the real engine"
if want audio; then
  prepare audio
  L4_SCENARIO=audio engine audio 150 test l4_audio
  check audio
fi

if want reload; then
  prepare reload
  L4_SCENARIO=reload L4_AUTO=1 engine reload 150 test l4_reload
  check reload
fi

if want command; then
  prepare command
  L4_SCENARIO=command engine command 100 shipcheck_capture --out "$base/command/out" --kinds audio --session ci_run
  check command
fi

if want command_auto; then
  prepare command_auto
  mkdir -p "$base/command_auto/cmdout"
  L4_SCENARIO=command L4_AUTO=1 engine command_auto 100 shipcheck_capture --out "$base/command_auto/cmdout" --kinds audio --session ci_run
  check command_auto
fi

if want wrong; then
  prepare wrong
  L4_SCENARIO=command engine wrong 100 shipcheck_capture --out "$base/wrong/out" --kinds performance
  check wrong
fi

if want auto; then
  prepare auto
  L4_SCENARIO=command L4_AUTO=1 engine auto 100 run
  check auto
fi

if want release; then
  prepare release
  L4_SCENARIO=release L4_DEV=0 L4_AUTO=1 engine release 100 run
  check release
fi

if want release_set; then
  prepare release_set
  L4_SCENARIO=release L4_DEV=0 L4_RELEASE=1 engine release_set 100 run
  check release_set
fi

if want ui; then
  prepare ui
  L4_SCENARIO=ui engine ui 150 test shipcheck_export_ui
  check ui
fi

# The testcase must end non-zero when the export is refused (E29 review): `ui_strict` refuses this screen's omissions.
if want ui_size; then
  prepare ui_size
  L4_SIZE=640x480 L4_SCENARIO=ui engine ui_size 150 test shipcheck_export_ui
  check ui_size
fi

if want ui_refused; then
  prepare ui_refused
  L4_STRICT=1 L4_SCENARIO=ui engine ui_refused 150 test shipcheck_export_ui
  check ui_refused
fi

if want template_preferences; then
  prepare template_preferences
  template template_preferences
  L4_SCREENS=preferences L4_SCENARIO=ui engine template_preferences 150 test shipcheck_export_ui
  check template_preferences
fi

if want template_preferences_skip; then
  prepare template_preferences_skip
  template template_preferences_skip
  L4_SKIP=1 L4_SCREENS=preferences L4_SCENARIO=ui engine template_preferences_skip 150 test shipcheck_export_ui
  check template_preferences_skip
fi

if want template_confirm; then
  prepare template_confirm
  template template_confirm
  L4_SCREENS=confirm L4_SCENARIO=ui engine template_confirm 150 test shipcheck_export_ui
  check template_confirm
fi

# E59: a declared screen that blocks the testcase. `blocked`: two screens hold an interaction open (a new context, the game menu); each is
# stopped after its 3 s limit, the good screen after them is still walked and the testcase fails. `stuck`: a loop in Python gives the main
# thread back never, so only the message can be written; the runner ends the run once it is there (`engine_until`). `left`: a screen jumps away, and the testcase
# fails at once instead of waiting for its 120 s. `except` and `finally`: a screen that
# catches the plugin's exception, or blocks again while it unwinds, is as stuck and is said the same way. `raise`: a second interaction
# in the same context raises, and the screen is named. `hide` and `hidestuck`: the game code that runs while a screen is
# shown or hidden (`on "show"`, `on "hide"`) is under the limit too. The 90 s of `blocked`, `raise` and `left` are below the testcase's 120 s on purpose.
# engine_until <name> <text> <engine arguments...>: a run that nothing inside can end. It is ended by its limit (SIGALRM to `timeout`, as
# in timeout_dump: status 124) as soon as <text> is in engine.log, so the display start and the engine's init never count against a
# short limit; without the text it goes on for 120 s and is then ended the same way (the check fails on the missing line).
engine_until() {
  name=$1
  text=$2
  shift 2
  d=$base/$name
  L4_OUT="$d/out" L4_RESULT="$d/result.txt" XVFB_EXEC_LOG="$d/runner.log" XVFB_EXEC_ABORT_DUMP=1 PYTHONFAULTHANDLER=1 \
    timeout --foreground -k 30 600 sh "$work/tools/xvfb-exec.sh" 1280x720x24 "$sdk/renpy.sh" "$d/project" "$@" > "$d/engine.log" 2>&1 &
  until_pid=$!
  ticks=0
  until grep -q -- "$text" "$d/engine.log" 2>/dev/null || ! kill -0 "$until_pid" 2>/dev/null || [ "$ticks" -ge 600 ]; do
    ticks=$((ticks + 1))
    sleep 0.2
  done
  kill -ALRM "$until_pid" 2>/dev/null || true
  status=0
  wait "$until_pid" || status=$?
  echo "$status" > "$d/status"
}

for kind in blocked stuck except finally raise left hide hidestuck; do
  if want "ui_$kind"; then
    prepare "ui_$kind"
    case $kind in
      stuck | except | finally | hidestuck) L4_SCREENS=$kind L4_SCENARIO=ui engine_until "ui_$kind" "exporter.screen_stuck" test shipcheck_export_ui ;;
      *) L4_SCREENS=$kind L4_SCENARIO=ui engine "ui_$kind" 90 test shipcheck_export_ui ;;
    esac
    check "ui_$kind"
  fi
done

if want tags; then
  prepare tags
  L4_SCENARIO=tags engine tags 100 run
  check tags
fi

if want window; then
  prepare window
  L4_SCREEN=1920x1080 L4_SCENARIO=window engine window 150 run
  check window
fi

# E42: the stack dump of a timed-out run is proved, not assumed. The game idles and writes "ready" (label l4_hang); only then does the
# runner end the run by its limit (SIGALRM to `timeout`, which it takes as its own timer firing: status 124, SIGTERM to the command),
# so the display start and the engine's init are under their own bounds (the 600 s of `timeout` and 120 s for the marker) and never
# count. The run must end with the status 124, and engine.log must hold the faulthandler's dump of every thread with the game's frame.
if want timeout_dump; then
  prepare timeout_dump
  d=$base/timeout_dump
  L4_OUT="$d/out" L4_RESULT="$d/result.txt" L4_SCENARIO=hang XVFB_EXEC_LOG="$d/runner.log" XVFB_EXEC_ABORT_DUMP=1 PYTHONFAULTHANDLER=1 \
    timeout --foreground -k 30 600 sh "$work/tools/xvfb-exec.sh" 1280x720x24 "$sdk/renpy.sh" "$d/project" run > "$d/engine.log" 2>&1 &
  limit_pid=$!
  # every way out of this scenario goes through here: the background run is stopped and reaped first (so that the launcher's cleanup
  # has finished and "told to stop" is in runner.log), then the runner's phases and the engine's output are printed
  dump_fail() {
    kill -TERM "$limit_pid" 2>/dev/null || true
    wait "$limit_pid" 2>/dev/null || true
    echo "level 4 timeout_dump: $1" >&2
    echo "-- timeout_dump runner.log" >&2
    cat "$d/runner.log" >&2 || true
    echo "-- timeout_dump engine.log (last 80 lines)" >&2
    tail -n 80 "$d/engine.log" >&2 || true
    exit 1
  }
  ticks=0
  until grep -q '^ready' "$d/result.txt" 2>/dev/null; do
    ticks=$((ticks + 1))
    if [ "$ticks" -gt 600 ] || ! kill -0 "$limit_pid" 2>/dev/null; then
      dump_fail "the game never reported ready"
    fi
    sleep 0.2
  done
  sleep 1
  kill -ALRM "$limit_pid" 2>/dev/null || dump_fail "the run had ended before its limit was applied"
  dump_status=0
  wait "$limit_pid" || dump_status=$?
  [ "$dump_status" = 124 ] || dump_fail "the run ended with status $dump_status, expected 124 (the limit)"
  grep -q "^Current thread 0x" "$d/engine.log" && grep -q "^Thread 0x" "$d/engine.log" \
    && grep -q 'File "game/level4.rpy", line [0-9]* in <module>' "$d/engine.log" \
    && grep -q "told to stop" "$d/runner.log" \
    || dump_fail "a timed-out run left no stack dump of every thread with the game's frame in engine.log"
  echo "level 4 timeout_dump: ok (status 124, every thread's stack and the game's frame in engine.log)"
fi

# Level 5: a real distribution of the project (the engine's own launcher, no network), then the manifest command of the plugin run
# by the project's engine over the folder it made (a distribution never contains the plugin: the command is the project's).
if want package; then
  prepare package
  status=0
  timeout 400 "$sdk/renpy.sh" "$sdk/launcher" distribute "$base/package/project" --package pc --format directory --destination "$base/package/dist" \
    > "$base/package/distribute.log" 2>&1 || status=$?
  if [ "$status" != 0 ]; then
    tail -n 20 "$base/package/distribute.log" >&2
    echo "distribute failed with status $status" >&2
    exit 1
  fi
  built=$(find "$base/package/dist" -mindepth 1 -maxdepth 1 -type d | head -n 1)
  echo "== level 5: distribute made $(find "$built" -type f | wc -l) files in $(basename "$built")"
  # package_run <scenario> <folder>: the command under the project's engine, no display (the command asks for none).
  package_run() {
    mkdir -p "$base/$1"
    status=0
    L4_OUT="$base/package/out" L4_RESULT="$base/$1/result.txt" timeout 200 "$sdk/renpy.sh" "$base/package/project" shipcheck_manifest --folder "$2" \
      > "$base/$1/engine.log" 2>&1 || status=$?
    echo "$status" > "$base/$1/status"
  }
  package_run package "$built"

  check package
  mkdir -p "$base/package_again" "$base/package_refused"
  ln -sfn "$base/package/dist" "$base/package_again/dist"
  ln -sfn "$base/package/dist" "$base/package_refused/dist"
  ln -sfn "$base/package/project" "$base/package_again/project"
  ln -sfn "$base/package/project" "$base/package_refused/project"
  mkdir -p "$base/package_again/out" "$base/package_refused/out"
  package_run package_again "$built"
  check package_again
  package_run package_refused "$base/package/project/game/inside"
  check package_refused
fi
echo "== level 4: ok"
