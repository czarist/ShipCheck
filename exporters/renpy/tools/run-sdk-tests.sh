#!/bin/sh
# Runs inside the exporters-renpy-sdk container (exporters/Makefile, target `test-renpy`), levels 2, 3 and 4 (tools/run-engine-tests.sh) of
# docs/exporters.md 14.3, in the pinned Ren'Py 8.6.2 SDK image: no network, the SDK read-only under /opt/renpy, the repository
# parts mounted read-only under /repo, the Ren'Py tree and the project under test copied into /tmp.
#   level 2  the core's checks on the interpreter inside the SDK (tools/run_level2.py), and the proof that the runner fails
#            when a check fails
#   level 3  `lint` and `compile` of an empty project that holds the plugin folder: they must pass, and a planted syntax error
#            and a planted import error in the seam must fail them (the engine really loads the seam)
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

echo "== level 3: a planted syntax error in the seam must fail the lint"
project /tmp/project-syntax
printf '\ninit python in shipcheck_seam:\n    this is not python (\n' >> /tmp/project-syntax/game/shipcheck/seam.rpy
if timeout 600 "$sdk/renpy.sh" /tmp/project-syntax lint > /tmp/lint-syntax.log 2>&1; then
  cat /tmp/lint-syntax.log
  echo "lint passed a syntax error in the seam" >&2
  exit 1
fi
grep -q 'game/shipcheck/seam.rpy", line .*was never closed' /tmp/lint-syntax.log || { cat /tmp/lint-syntax.log; echo "lint failed, but not on the planted syntax error" >&2; exit 1; }

echo "== level 3: a planted import error in the seam must fail the lint (the engine runs the seam's init block)"
project /tmp/project-import
printf '\ninit -99 python in shipcheck_seam:\n    import shipcheck.core.nothing_like_this\n' >> /tmp/project-import/game/shipcheck/seam.rpy
if timeout 600 "$sdk/renpy.sh" /tmp/project-import lint > /tmp/lint-import.log 2>&1; then
  cat /tmp/lint-import.log
  echo "lint passed an import error in the seam" >&2
  exit 1
fi
grep -q "No module named 'shipcheck.core.nothing_like_this'" /tmp/lint-import.log || { cat /tmp/lint-import.log; echo "lint failed, but not on the planted import error" >&2; exit 1; }
if timeout 600 "$sdk/renpy.sh" /tmp/project-import compile > /tmp/compile-import.log 2>&1; then
  echo "compile passed an import error in the seam" >&2
  exit 1
fi
RENPY_WORK="$work" sh "$work/tools/run-engine-tests.sh"
echo "== levels 2, 3 and 4: ok"
