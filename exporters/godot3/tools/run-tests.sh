#!/bin/sh
# Runs inside the exporters-godot3 container (exporters/Makefile, target `test-godot3`). The repository is
# mounted read-only under /repo; the Godot project is copied into /tmp, where Godot may write its cache.
#   1. the unit tests on the plain core
#   2. the core instrumented in the copy (tests/counting/instrument.gd), the same tests again with the
#      counter on, and the 80% gate of DECISIONS.md #52 on lines, methods and classes
# Arguments: `unit` runs step 1 only; `--filter <text>` narrows the tests of both steps.
#
# Godot 3 has no logger hook, so every step's whole output is read here: a line that starts with `ERROR:` or
# `SCRIPT ERROR:` (a script error, a parse error, an engine error such as a bad `to_int`) fails the step, and
# the line is shown with the last `[test]` line before it, which names the test that logged it.
set -u

mode=all
if [ "${1:-}" = "unit" ]; then
  mode=unit
  shift
fi

work=/tmp/project
rm -rf "$work"
cp -R /repo/exporters/godot3 "$work"
log=/tmp/godot3.log

# One step: its output is shown (without the per-test marker lines), then checked for engine errors.
step() {
  # A hang fails the step (exit 124) instead of waiting for the CI job limit; the longest local run takes about 130 s.
  timeout 600 godot --path "$work" "$@" > "$log" 2>&1
  code=$?
  grep -v '^\[test\] ' "$log"
  errors=$(awk '
    /^\[test\] / { last = $0 }
    shown { print "    " $0; shown = 0 }
    /^(SCRIPT )?ERROR:/ { print "engine error after " (last == "" ? "the start" : last) ": " $0; n++; shown = 1 }
    END { exit (n > 0 ? 1 : 0) }
  ' "$log")
  if [ $? -ne 0 ]; then
    echo "$errors"
    echo "godot3: the engine logged errors (Godot 3 has no hook, so the run fails on them)"
    return 1
  fi
  return $code
}

echo "== unit tests (Godot $(godot --version 2>/dev/null))"
step --script res://tests/run.gd -- "$@" || exit $?
[ "$mode" = unit ] && exit 0

echo "== coverage of addons/shipcheck/core"
step --script res://tests/counting/instrument.gd -- /tmp/coverage-map.json || exit $?
step --script res://tests/run.gd -- --coverage /tmp/coverage-map.json "$@" || exit $?
