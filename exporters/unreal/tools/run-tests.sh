#!/bin/sh
# Runs inside the exporters-unreal container (exporters/Makefile, target `test-unreal`). The repository parts the
# tests read are mounted read-only under /repo; the Unreal tree is copied into /tmp, where the build writes.
#   1. the core and its tests built as C++17 and as C++20 (the core with -fno-exceptions -fno-rtti and every warning
#      an error, the tests with exceptions), both run
#   2. the gate's own tests (fault injection on hand-made gcov reports)
#   3. the core built again with --coverage, the same tests run, `gcov --json-format` read by the gate, which
#      applies the 80% rule of DECISIONS.md #52 on lines, methods and classes
#   4. the package content test and the scripted fixture (E24)
# Arguments: `unit` runs step 1 with C++17 only; anything after is passed to the doctest runners (for example
# `-tc=*Sink*`).
set -eu

mode=all
if [ "${1:-}" = "unit" ] || [ "${1:-}" = "seam" ]; then
  mode=$1
  shift
fi

src=/repo/exporters/unreal
work=/tmp/unreal
rm -rf "$work"
mkdir -p "$work"
cp -R "$src/ShipCheck" "$src/tests" "$work/"
export SHIPCHECK_REPO=/repo
sh "$src/tools/test-set-version.sh" /tmp/unreal-set-version

core="$work/ShipCheck/Source/ShipCheckCore"
public="$core/Public"
private="$core/Private"
doctest=/opt/doctest
jobs=$(nproc 2>/dev/null || echo 2)

core_flags="-fno-exceptions -fno-rtti -Wall -Wextra -Wpedantic -Wconversion -Werror -O1 -I$public"
test_flags="-Wall -Wextra -Wpedantic -Werror -O1 -I$public -isystem $doctest"

sources=$(cd "$private" && find Core -name '*.cpp' | sort)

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
if [ "$mode" != seam ]; then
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
# E31: the manifest walk over 100000 ignored files holds no name; the fault of the old walk (every name kept) must make
# the walk driver fail with the ceiling text.
echo "== memory test, walk driver, injected fault: keep (must fail with its own message)"
log="$mem_dir/inject-walk-keep.log"
set +e
timeout 600 "$mem_dir/memory" "--only=walk" "--inject=keep" > "$log" 2>&1
code=$?
set -e
if [ "$code" -ne 1 ] || ! grep -q 'MEMORY CEILING EXCEEDED' "$log"; then
  cat "$log" >&2
  echo "memory test (walk, keep): exit code $code and no failure text of its own: not a proof" >&2
  exit 1
fi
fi

runtime="$work/ShipCheck/Source/ShipCheckRuntime"
editor="$work/ShipCheck/Source/ShipCheckEditor"
seam_flags="-I$runtime/Public -I$editor/Public"

# seam_build <dir> <std>: the plain seam objects (runtime Plain, editor EditorPlain) into <dir>/seam, then the seam tests.
seam_build() {
  sdir=$1/seam
  mkdir -p "$sdir"
  for f in "$runtime"/Private/Plain/*.cpp "$editor"/Private/EditorPlain/*.cpp; do
    # shellcheck disable=SC2086
    g++ -std=$2 $core_flags $seam_flags -c "$f" -o "$sdir/$(basename "$f").o"
  done
  rm -f "$1/libseam.a"
  ar rcs "$1/libseam.a" "$sdir"/*.o
  # shellcheck disable=SC2086
  g++ -std=$2 $test_flags $seam_flags -I"$work/tests/core" "$work"/tests/seam/*.cpp "$work/tests/core/support.cpp" "$1/libseam.a" "$1/libcore.a" -pthread -o "$1/seam-tests"
}

# glue_check: the Unreal-facing files of the three modules compiled against the stubs (tests/stubs), warnings as errors, once
# per define set of docs/exporters.md 13.9 (E23). A compile check only: nothing here runs or links, and the stubs are our own
# declarations, so a pass says the seam is consistent with what we declared, not that Unreal agrees (docs/manual-tests.md
# section 3 is where a real engine is asked).
glue_check() {
  stubs="$work/tests/stubs"
  gdir="$work/glue"
  rm -rf "$gdir"
  mkdir -p "$gdir"
  glue_flags="-std=c++20 -fno-exceptions -fno-rtti -Wall -Wextra -Wpedantic -Wundef -Wshadow -Werror -O0 -I$stubs -I$runtime/Public -I$runtime/Private -I$editor/Public -I$editor/Private -I$public -DSHIPCHECKRUNTIME_API= -DSHIPCHECKEDITOR_API= -DUE_BUILD_DEBUG=0 -DUE_BUILD_TEST=0"
  # glue_set <name> <development> <shipping> <editor> <extra define>
  glue_set() {
    name=$1
    out="$gdir/$name"
    mkdir -p "$out"
    echo "== glue compile check: $name"
    files="$core/Private/ShipCheckCoreModule.cpp $runtime/Private/*.cpp $runtime/Private/Plain/*.cpp"
    if [ "$4" = 1 ]; then
      files="$files $editor/Private/*.cpp $editor/Private/EditorPlain/*.cpp"
    fi
    for f in $files; do
      # shellcheck disable=SC2086
      g++ $glue_flags -DUE_BUILD_DEVELOPMENT="$2" -DUE_BUILD_SHIPPING="$3" -DWITH_EDITOR="$4" $5 -c "$f" -o "$out/$(echo "$f" | sed "s|^$work/||" | tr '/' '_').o"
    done
  }
  glue_set development 1 0 0 ""
  glue_set editor 1 0 1 ""
  glue_set shipping-no-opt-in 0 1 0 ""
  glue_set shipping-opt-in 0 1 0 "-DSHIPCHECK_RELEASE_CAPTURE=1"
  # The release guard, read from the objects (docs/exporters.md 13.9): a Shipping build without the opt-in holds no capture
  # code at all, so none of the recorder, the backend or the bus is in any object of it, and the opt-in build holds them.
  echo "== release guard on the Shipping objects"
  # Code symbols only (T, t, W, w): a constant table of option names that a header declares is data, not capture code.
  shipping_symbols=$(nm -C "$gdir"/shipping-no-opt-in/*.o | grep -E ' [TtWw] ' || true)
  for banned in 'seam::Recorder::' 'seam::Backend::' 'ShipCheckBus::' 'FShipCheckInputProcessor' 'FShipCheckUnrealHost'; do
    if echo "$shipping_symbols" | grep -q "$banned"; then
      echo "a Shipping build without the opt-in still holds $banned:" >&2
      echo "$shipping_symbols" | grep "$banned" | head -5 >&2
      exit 1
    fi
  done
  opt_symbols=$(nm -C "$gdir"/shipping-opt-in/*.o | grep -E ' [TtWw] ')
  for wanted in 'seam::Recorder::Start' 'seam::Backend::Boot' 'ShipCheckBus::NowMicros' 'FShipCheckInputProcessor::HandleKeyDownEvent'; do
    if ! echo "$opt_symbols" | grep -q "$wanted"; then
      echo "the opt-in Shipping build lost $wanted: the guard test cannot tell" >&2
      exit 1
    fi
  done
  echo "release guard: ok"
}

for std in c++17 c++20; do
  if { [ "$mode" = unit ] || [ "$mode" = seam ]; } && [ "$std" = c++20 ]; then
    break
  fi
  dir="$work/build-$std"
  mkdir -p "$dir"
  echo "== core $std"
  build_core "$dir" "$std" ""
  if [ "$mode" != seam ]; then
  compile_tests "$dir" "$std" "$dir/core-tests" "" "$work"/tests/core/*.cpp
  run "core tests $std" "$dir/core-tests" "$@"
  compile_tests "$dir" "$std" "$dir/gate-tests" "-I$work/tests/gate" "$work/tests/gate/gate.cpp" "$work/tests/gate/gate_tests.cpp" "$work/tests/core/support.cpp"
  run "gate tests $std" "$dir/gate-tests" "$@"
  fi
  # The seam (E23): the plain glue of the runtime and editor modules, built with the core's flags, and its tests.
  seam_build "$dir" "$std"
  run "seam tests $std" "$dir/seam-tests" "$@"
done

if [ "$mode" != unit ]; then
  glue_check
fi

if [ "$mode" = unit ] || [ "$mode" = seam ]; then
  exit 0
fi

# The package and the scripted fixture (E24): the content test of the zip (twice built, exact entry list, refusals) and the
# fixture program, which checks its own output against the conformance samples and the Godot 4.8 expectations.
echo "== package content test"
timeout 600 python3 -I "$src/tools/test-package.py"
echo "== scripted fixture"
timeout 900 sh "$src/tools/fixture.sh" /tmp/unreal-fixture-check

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
"$work/gate" --sources "$private/Core" $reports
