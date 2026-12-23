#!/bin/sh
# Runs inside the exporters-unreal container (exporters/Makefile, target `test-unreal`). The repository parts the
# tests read are mounted read-only under /repo; the Unreal tree is copied into /tmp, where the build writes.
#   1. the core and its tests built as C++17 and as C++20 (the core with -fno-exceptions -fno-rtti and every warning
#      an error, the tests with exceptions), both run
#   2. the gate's own tests (fault injection on hand-made gcov reports)
#   3. the core built again with --coverage, the same tests run, `gcov --json-format` read by the gate, which
#      applies the 80% rule of DECISIONS.md #52 on lines, methods and classes
# Arguments: `unit` runs step 1 with C++17 only; anything after is passed to the doctest runners (for example
# `-tc=*Sink*`).
set -eu

mode=all
if [ "${1:-}" = "unit" ]; then
  mode=unit
  shift
fi

src=/repo/exporters/unreal
work=/tmp/unreal
rm -rf "$work"
mkdir -p "$work"
cp -R "$src/ShipCheck" "$src/tests" "$work/"
export SHIPCHECK_REPO=/repo

core="$work/ShipCheck/Source/ShipCheckCore"
public="$core/Public"
private="$core/Private"
doctest=/opt/doctest
jobs=$(nproc 2>/dev/null || echo 2)

core_flags="-fno-exceptions -fno-rtti -Wall -Wextra -Wpedantic -Wconversion -Werror -O1 -I$public"
test_flags="-Wall -Wextra -Wpedantic -Werror -O1 -I$public -isystem $doctest"

sources=$(cd "$private" && find . -name '*.cpp' | sort | sed 's|^\./||')

# build <dir> <std> <extra flags...>: the core objects of this configuration, into <dir>/core, as one archive.
build_core() {
  dir=$1
  std=$2
  shift 2
  mkdir -p "$dir/core"
  for f in $sources; do
    o="$dir/core/$(echo "$f" | tr '/' '_').o"
    echo "$f $o"
  done > "$dir/core.list"
  # shellcheck disable=SC2086
  xargs -P "$jobs" -L 1 sh -c 'g++ -std='"$std"' '"$core_flags"' '"$*"' -c "'"$private"'/$0" -o "$1"' < "$dir/core.list"
  rm -f "$dir/libcore.a"
  # shellcheck disable=SC2046
  ar rcs "$dir/libcore.a" $(awk '{print $2}' "$dir/core.list")
}

# compile_tests <dir> <std> <out> <extra flags> <files...>
compile_tests() {
  dir=$1
  std=$2
  out=$3
  extra=$4
  shift 4
  # shellcheck disable=SC2086
  g++ -std="$std" $test_flags $extra "$@" "$dir/libcore.a" -o "$out"
}

run() {
  echo "== $1"
  shift
  timeout 600 "$@"
}

# The live-bytes memory test (E21): its own program, the replaced allocation functions would disturb doctest. It
# must pass clean and must FAIL with each injected fault (kept rows, a 16-byte leak per row): a test that cannot
# fail proves nothing.
mem_dir="$work/build-memory"
mkdir -p "$mem_dir"
build_core "$mem_dir" c++17 ""
g++ -std=c++17 -Wall -Wextra -Wpedantic -Werror -O1 -I"$public" "$work/tests/memory/memory_main.cpp" "$mem_dir/libcore.a" -o "$mem_dir/memory"
run "memory test (clean)" "$mem_dir/memory"
# A red run counts only when the program itself says so: exit code 1 and one of its two failure texts. A crash (134,
# 139), an OOM kill (137) or a timeout (124) is not a test that caught the fault.
for driver in perf stability input audio; do
  for fault in keep leak; do
    echo "== memory test, $driver driver, injected fault: $fault (must fail with its own message)"
    log="$mem_dir/inject-$driver-$fault.log"
    set +e
    timeout 600 "$mem_dir/memory" "--only=$driver" "--inject=$fault" > "$log" 2>&1
    code=$?
    set -e
    if [ "$code" -ne 1 ] || ! grep -q 'MEMORY CEILING EXCEEDED\|LIVE HEAP GREW' "$log"; then
      cat "$log" >&2
      echo "memory test ($driver, $fault): exit code $code and no failure text of its own: not a proof" >&2
      exit 1
    fi
  done
done

for std in c++17 c++20; do
  if [ "$mode" = unit ] && [ "$std" = c++20 ]; then
    break
  fi
  dir="$work/build-$std"
  mkdir -p "$dir"
  echo "== core $std"
  build_core "$dir" "$std" ""
  compile_tests "$dir" "$std" "$dir/core-tests" "" "$work"/tests/core/*.cpp
  run "core tests $std" "$dir/core-tests" "$@"
  compile_tests "$dir" "$std" "$dir/gate-tests" "-I$work/tests/gate" "$work/tests/gate/gate.cpp" "$work/tests/gate/gate_tests.cpp" "$work/tests/core/support.cpp"
  run "gate tests $std" "$dir/gate-tests" "$@"
done

if [ "$mode" = unit ]; then
  exit 0
fi

# The undefined-behaviour run (E21 review): the core and its tests again under UBSan, every report fatal, so a signed
# overflow or a bad shift in the core fails here and not only on some other compiler.
ub="$work/ubsan"
mkdir -p "$ub"
echo "== core under UBSan"
build_core "$ub" c++17 "-fsanitize=undefined -fno-sanitize-recover=all"
compile_tests "$ub" c++17 "$ub/core-tests" "-fsanitize=undefined -fno-sanitize-recover=all" "$work"/tests/core/*.cpp
run "core tests (UBSan)" "$ub/core-tests" "$@"

# The coverage run: C++17, no optimisation, the core only (the tests are not measured).
cov="$work/coverage"
mkdir -p "$cov"
echo "== core coverage build"
build_core "$cov" c++17 "--coverage -O0"
compile_tests "$cov" c++17 "$cov/core-tests" "--coverage" "$work"/tests/core/*.cpp
(cd "$cov" && run "core tests (instrumented)" "$cov/core-tests" "$@")
g++ -std=c++17 $test_flags "-I$work/tests/gate" "$work/tests/gate/gate_main.cpp" "$work/tests/gate/gate.cpp" "$cov/../build-c++17/libcore.a" -o "$work/gate"

reports=""
for gcda in "$cov"/core/*.gcda; do
  json="${gcda%.gcda}.json"
  (cd "$cov/core" && gcov --json-format --stdout "$gcda" > "$json")
  reports="$reports $json"
done
echo "== coverage gate"
# shellcheck disable=SC2086
"$work/gate" --sources "$private" $reports
