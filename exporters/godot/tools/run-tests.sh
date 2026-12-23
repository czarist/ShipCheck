#!/bin/sh
# Runs inside the exporters-godot container (exporters/Makefile, target `test`). The repository is mounted
# read-only under /repo; the Godot project is copied into /tmp, where Godot may write its .godot folder.
#   1. the unit tests on the plain core
#   2. the core instrumented in the copy (tests/counting/instrument.gd), the same tests again with the
#      counter on, and the 80% gate of DECISIONS.md #52 on lines, methods and classes
# Arguments: `unit` runs step 1 only; `--filter <text>` narrows the tests of both steps.
set -eu

mode=all
if [ "${1:-}" = "unit" ]; then
  mode=unit
  shift
fi

work=/tmp/project
rm -rf "$work"
cp -R /repo/exporters/godot "$work"

run() {
  # The Linux build looks for fontconfig at start and says so on stderr; the headless tests need no font.
  # A hang fails the step (exit 124) instead of waiting for the CI job limit.
  timeout 600 godot --headless --path "$work" --script res://tests/run.gd -- "$@"
}

echo "== unit tests (Godot $(godot --version 2>/dev/null))"
run "$@"
[ "$mode" = unit ] && exit 0

echo "== coverage of addons/shipcheck/core"
timeout 600 godot --headless --path "$work" --script res://tests/counting/instrument.gd -- /tmp/coverage-map.json
run --coverage /tmp/coverage-map.json "$@"
