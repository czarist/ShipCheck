#!/bin/sh
# Runs inside the exporters-renpy-sdk container (exporters/Makefile, target `test-renpy`), levels 2, 3 and 4 (tools/run-engine-tests.sh) of
# docs/exporters.md 14.3, in the pinned Ren'Py 8.6.2 SDK image: no network, the SDK read-only under /opt/renpy, the repository
# parts mounted read-only under /repo, the Ren'Py tree and the project under test copied into /tmp.
#   level 2  the core's checks on the interpreter inside the SDK (tools/run_level2.py), and the proof that the runner fails
#            when a check fails
#   level 3  `lint` and `compile` of an empty project that holds the plugin folder: they must pass, and a planted syntax error
#            and a planted import error in the seam must fail each of them, on that error (not on a timeout or a signal) (the engine really loads the seam)
set -eu

src=/repo/exporters/renpy
work=/tmp/renpy
sdk=/opt/renpy
python=$sdk/lib/py3-linux-x86_64/python
rm -rf "$work"
mkdir -p "$work"
cp -R "$src/shipcheck" "$src/tests" "$src/tools" "$work/"
export SHIPCHECK_REPO=/repo
export PYTHONDONTWRITEBYTECODE=1

echo "== engine $(cd "$sdk" && "$python" -I -c 'import sys; print(sys.version.split()[0])') in $sdk"
echo "== level 2: the core on the interpreter of the engine"
timeout 900 "$python" -I "$work/tools/run_level2.py" "$work"

echo "== level 2: the runner must fail when a check fails"
if timeout 900 "$python" -I "$work/tools/run_level2.py" "$work" --plant-failure > /tmp/level2-fault.log 2>&1; then
  cat /tmp/level2-fault.log
  echo "the level 2 runner passed a planted failure" >&2
  exit 1
fi
tail -n 2 /tmp/level2-fault.log
# A crash also exits non-zero: the log must hold the planted check's own FAIL line, so only that failure counts.
grep -q '^  FAIL  check_planted: planted' /tmp/level2-fault.log || {
  cat /tmp/level2-fault.log
  echo "the level 2 runner failed, but not on the planted check" >&2
  exit 1
}

# A project of its own for each run: `lint` and `compile` write .rpyc files and saves next to the game.
project() {
  rm -rf "$1"
  mkdir -p "$1"
  cp -R "$work/tests/empty-project/game" "$1/game"
  mkdir -p "$1/game/shipcheck"
  cp -R "$work/shipcheck/." "$1/game/shipcheck/"
}

echo "== level 3: lint and compile of an empty seam"
project /tmp/project
timeout 600 "$sdk/renpy.sh" /tmp/project lint > /tmp/lint.log 2>&1 || {
  cat /tmp/lint.log
  echo "lint failed" >&2
  exit 1
}
grep -q "lint report" /tmp/lint.log || { cat /tmp/lint.log; echo "lint printed no report" >&2; exit 1; }
grep -q "^Statistics" /tmp/lint.log || { cat /tmp/lint.log; echo "lint printed no statistics" >&2; exit 1; }
# E32 (R1): lint exits 0 whatever it reports, and the seam once sat at the init priority 1000, which the engine reports as a line of the
# lint report. Any line of the report that names the plugin is a failure.
lint_report_names_plugin() {
  sed -n '/lint report/,/^Statistics/p' "$1" | grep -i "shipcheck"
}
if lint_report_names_plugin /tmp/lint.log > /tmp/lint-plugin.log; then
  cat /tmp/lint-plugin.log
  echo "lint reported a line that names shipcheck" >&2
  exit 1
fi
timeout 600 "$sdk/renpy.sh" /tmp/project compile > /tmp/compile.log 2>&1 || {
  cat /tmp/compile.log
  echo "compile failed" >&2
  exit 1
}
# The engine compiles its own scripts (renpy/common) too and prints a traceback for each .rpyc it cannot write into the
# read-only SDK; that is expected, harmless and counted here. Anything else in the log is not.
echo "compile: $(grep -c "^OSError: .Errno 30. Read-only file system: '/opt/renpy/" /tmp/compile.log || true) engine cache file(s) not written into the read-only SDK, as expected"
if grep "^OSError" /tmp/compile.log | grep -v "Read-only file system: '/opt/renpy/" > /dev/null; then
  cat /tmp/compile.log
  echo "compile reported an error that is not the read-only SDK" >&2
  exit 1
fi
if [ ! -f /tmp/project/game/shipcheck/seam.rpyc ]; then
  echo "compile did not write the seam's .rpyc" >&2
  exit 1
fi

echo "== level 3: a planted syntax error in the seam must fail the lint and the compile"
# expect_failure <label> <log name> <text the log must hold> <command...>: the command must fail on the planted error itself. A
# status of 0 is a pass of a broken seam; 124 is the `timeout`, 137 and 143 (and any status from 128 up) a killed process: none of
# those says the engine rejected the error, so they are refused; and the log must hold the engine's own message for it.
expect_failure() {
  label=$1
  log=/tmp/$2.log
  text=$3
  shift 3
  status=0
  timeout 600 "$@" > "$log" 2>&1 || status=$?
  if [ "$status" -eq 0 ] || [ "$status" -eq 124 ] || [ "$status" -eq 137 ] || [ "$status" -eq 143 ] || [ "$status" -ge 128 ]; then
    cat "$log"
    echo "$label: the engine ended with status $status, not a failure on the planted error" >&2
    exit 1
  fi
  grep -q -- "$text" "$log" || { cat "$log"; echo "$label: it failed (status $status), but not on the planted error" >&2; exit 1; }
}

project /tmp/project-syntax
printf '\ninit python in shipcheck_seam:\n    this is not python (\n' >> /tmp/project-syntax/game/shipcheck/seam.rpy
expect_failure "lint, syntax error" lint-syntax 'game/shipcheck/seam.rpy", line .*was never closed' "$sdk/renpy.sh" /tmp/project-syntax lint
expect_failure "compile, syntax error" compile-syntax 'game/shipcheck/seam.rpy", line .*was never closed' "$sdk/renpy.sh" /tmp/project-syntax compile

echo "== level 3: a planted init priority of 1000 in the seam must show in the lint report (the check above is not blind)"
project /tmp/project-priority
sed -i 's/^init 999 python:/init 1000 python:/' /tmp/project-priority/game/shipcheck/seam.rpy
grep -q '^init 1000 python:' /tmp/project-priority/game/shipcheck/seam.rpy || { echo "the planted priority was not planted" >&2; exit 1; }
# planted_priority_seen <status> <log>: the lint must have ended normally (0: lint exits 0 even when it reports; 124 is the `timeout`,
# 128 and more a signal) and its report must hold the engine's own line about the planted priority.
planted_priority_seen() {
  [ "$1" -eq 0 ] || return 1
  lint_report_names_plugin "$2" | grep -q "The init priority (1000) is not in the -999 to 999 range"
}
printf 'lint report\ngame/shipcheck/seam.rpy:13 The init priority (1000) is not in the -999 to 999 range.\nStatistics\n' > /tmp/lint-fake.log
for fake in 124 137 143 1; do
  if planted_priority_seen "$fake" /tmp/lint-fake.log; then
    echo "the planted priority check accepted a lint that ended with status $fake" >&2
    exit 1
  fi
done
planted_priority_seen 0 /tmp/lint-fake.log || { echo "the planted priority check refused a normal lint" >&2; exit 1; }
status=0
timeout 600 "$sdk/renpy.sh" /tmp/project-priority lint > /tmp/lint-priority.log 2>&1 || status=$?
planted_priority_seen "$status" /tmp/lint-priority.log || {
  cat /tmp/lint-priority.log
  echo "the lint report check did not see the planted init priority (lint status $status)" >&2
  exit 1
}

echo "== level 3: a planted import error in the seam must fail the lint and the compile (the engine runs the seam's init block)"
project /tmp/project-import
printf '\ninit -99 python in shipcheck_seam:\n    import shipcheck.core.nothing_like_this\n' >> /tmp/project-import/game/shipcheck/seam.rpy
expect_failure "lint, import error" lint-import "No module named 'shipcheck.core.nothing_like_this'" "$sdk/renpy.sh" /tmp/project-import lint
expect_failure "compile, import error" compile-import "No module named 'shipcheck.core.nothing_like_this'" "$sdk/renpy.sh" /tmp/project-import compile
echo "== level 4: the display the engine runs on (E42: a server that is ready before the wait must not be lost)"
sh "$work/tools/test-xvfb-exec.sh"
RENPY_WORK="$work" sh "$work/tools/run-engine-tests.sh"

# E30: the fixture game, run in the real engine twice (the same bytes both times), its checks shown red on planted defects, and level 5.
echo "== E30: the fixture in the real engine"
sh "$src/tools/fixture.sh" /tmp/fixture-a
cp /tmp/fixture-work/sessions.txt /tmp/fixture-sessions.txt
cp /tmp/fixture-work/ui.txt.log /tmp/fixture-ui.log
sh "$src/tools/fixture.sh" /tmp/fixture-b > /dev/null
diff -r /tmp/fixture-a /tmp/fixture-b || { echo "the fixture's files differ between two runs" >&2; exit 1; }
echo "two runs wrote the same $(find /tmp/fixture-a -type f | wc -l) files"
# red_fixture <text> <mutation>: a copy of the output with one planted defect; the check must exit exactly 1 and say what it saw.
red_fixture() {
  rm -rf /tmp/fixture-bad
  cp -R /tmp/fixture-a /tmp/fixture-bad
  "$python" -I -c "$2" /tmp/fixture-bad
  status=0
  FIXTURE_SESSIONS_NOTE=/tmp/fixture-sessions.txt FIXTURE_UI_LOG=/tmp/fixture-ui.log "$python" -I "$src/tools/fixture_check.py" /tmp/fixture-bad /repo/exporters > /tmp/fixture-red.log 2>&1 || status=$?
  if [ "$status" != 1 ] || ! grep -q -- "$1" /tmp/fixture-red.log; then
    cat /tmp/fixture-red.log
    echo "the fixture check did not fail the way it must on a planted defect (status $status, expected 1 with: $1)" >&2
    exit 1
  fi
}
red_fixture "audio_cues is not the bytes" "
import sys
path = sys.argv[1] + '/audio_cues/session-001.audio-cues.json'
text = open(path, newline='').read().replace('Dungeon run', 'Dungeon Run')
open(path, 'w', newline='').write(text)"
red_fixture "the manifest is not the Starfall sample" "
import json, sys
path = sys.argv[1] + '/build_integrity/shipcheck.manifest.json'
document = json.load(open(path))
document['files'][0]['size'] += 1
json.dump(document, open(path, 'w'))"
red_fixture "expectations are not the Godot 4.8 fixture's" "
import json, sys
path = sys.argv[1] + '/expectations.json'
document = json.load(open(path))
document['modules']['audio_cues']['findings'].pop()
json.dump(document, open(path, 'w'))"
red_fixture "holds a path of the machine" "
import sys
path = sys.argv[1] + '/layout_stress/fixture-001.layout-stress.json'
text = open(path, newline='').read().replace('Starfall menu and HUD', '/tmp/x')
open(path, 'w', newline='').write(text)"
rm -rf /tmp/fixture-bad
sh "$src/tools/fixture-level5.sh"
echo "== levels 2, 3 and 4: ok"
