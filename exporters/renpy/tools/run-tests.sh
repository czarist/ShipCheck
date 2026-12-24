#!/bin/sh
# Runs inside the exporters-renpy container (exporters/Makefile, targets `test-renpy` and `unit-renpy`), level 1 of
# docs/exporters.md 14.3: CPython 3.12.8, no network, the repository parts the tests read mounted read-only under /repo and the
# Ren'Py tree copied into /tmp (nothing in the working tree is written).
#   1. the unit, conformance, parity and source-scan tests (unittest, warnings are errors)
#   2. the same tests under `coverage` 7.18.0, then the gate (tools/gate.py) applies the 80% rule of DECISIONS.md #52 on
#      lines, methods and classes of core/ only
#   3. the gate is shown red on a run that leaves most of the core unexecuted: a gate that cannot fail proves nothing
# Argument `unit` runs step 1 only.
set -eu

mode=all
if [ "${1:-}" = "unit" ]; then
  mode=unit
  shift
fi

src=/repo/exporters/renpy
work=/tmp/renpy
rm -rf "$work"
mkdir -p "$work"
cp -R "$src/shipcheck" "$src/tests" "$src/tools" "$work/"
export SHIPCHECK_REPO=/repo
export PYTHONPATH="$work"
export COVERAGE_FILE=/tmp/coverage.data

echo "== python $(python -c 'import sys; print(sys.version.split()[0])')"
echo "== level 1: unit, conformance, parity, scans"
timeout 900 python -W error -m unittest discover -s "$work/tests/unit" -t "$work" "$@"

if [ "$mode" = "unit" ]; then
  exit 0
fi

core="$work/shipcheck/core"
cd "$work"
echo "== coverage of core/ (coverage $(python -m coverage --version | head -n 1))"
rm -f "$COVERAGE_FILE"
timeout 900 python -W error -m coverage run --source="$core" -m unittest discover -s "$work/tests/unit" -t "$work" > /tmp/coverage-run.log 2>&1 || {
  cat /tmp/coverage-run.log
  exit 1
}
tail -n 4 /tmp/coverage-run.log
python -m coverage json -q -o /tmp/coverage.json
python -m coverage report -m --skip-covered | sed -n "1,40p"
python "$work/tools/gate.py" /tmp/coverage.json --prefix shipcheck/core/ --minimum 80

echo "== the gate must fail on a run that executes little of the core"
rm -f "$COVERAGE_FILE"
python -m coverage run --source="$core" -m unittest tests.unit.test_scans > /tmp/coverage-fault.log 2>&1 || {
  cat /tmp/coverage-fault.log
  exit 1
}
python -m coverage json -q -o /tmp/coverage-fault.json
status=0
python "$work/tools/gate.py" /tmp/coverage-fault.json --prefix shipcheck/core/ --minimum 80 > /tmp/gate-fault.log 2>&1 || status=$?
# Exactly 1 is "the rule is not met"; 2 is a report the gate could not read, and any other status is a crash or a signal.
if [ "$status" != 1 ] || ! grep -q "gate: FAILED on" /tmp/gate-fault.log; then
  cat /tmp/gate-fault.log
  echo "the gate did not fail the sparse report the way it must (exit status $status, expected 1 with \"gate: FAILED on\")" >&2
  exit 1
fi
tail -n 3 /tmp/gate-fault.log
echo "== level 1: ok"
