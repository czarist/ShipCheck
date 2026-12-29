#!/bin/sh
# Regression test "a_server_ready_before_the_wait_is_not_lost" and its neighbours (E42): tools/xvfb-exec.sh against fake Xvfb servers
# (a script on the PATH of the test), so the cases that decide a hang are exact and need no display. Run inside the SDK image by
# run-sdk-tests.sh, before level 4. `xvfb-run`, which this replaced, waited for a SIGUSR1 that a fast server sent before the wait
# began, and so waited for ever (GitHub run 51834110827, the `auto` run of level 4, 100 s of silence).
set -u

here=$(cd "$(dirname "$0")" && pwd)
exec_script=${XVFB_EXEC_UNDER_TEST:-$here/xvfb-exec.sh}  # another script may be put under the same checks (the E42 red run used an xvfb-run shim)
limit=${XVFB_TEST_LIMIT:-90}  # the watchdog of each case, in seconds
work=$(mktemp -d)
mkdir -p "$work/bin"
failures=0

fail() {
  echo "  FAIL  $1" >&2
  failures=$((failures + 1))
}
pass() {
  echo "  ok    $1"
}

# The watchdog (every launcher run is under one, independent of the code under test): `guard_begin` tags the run (the tag goes into the
# environment of the launcher, so of everything it starts: the command, the fake server) and starts a background watcher; if the case
# is not finished within `limit` seconds the watcher kills every process that carries the tag. `guard_end` stops the watcher and, if it
# had to act, fails the whole test at once ("the launcher hung"). `fake` begins a case, so every case is guarded.
tag=none
main=$$
guard_n=0
guard_open=
guard_pid=
nested_marks=  # marks of the nested runs of this test that may be alive (cleanup_test reaps them)
fixture_marks=  # marks of the fixture processes of tests 14 and 15, kept apart from the state under test (cleanup_test reaps them)
nested_pids=    # pids of the nested runs of this test that may be alive (cleanup_test kills them)
fixture_pids=   # pid:start time of the fixture processes of tests 14 to 16, own record apart from nested_pids (the state test 14 checks); see launch_fixture
launching=0    # set around a nested run's fork and the recording of its pid: a TERM then is only noted (pending), see on_term
pending=0
# reap_env_pass <NAME=value>: SIGKILL to every process whose environment holds that exact entry (this shell excepted)
reap_env_pass() {
  for env in /proc/[0-9]*/environ; do
    victim=${env#/proc/}
    victim=${victim%/environ}
    [ "$victim" != "$$" ] || continue
    if { tr '\0' '\n' < "$env"; } 2> /dev/null | grep -qx "$1"; then
      kill -KILL "$victim" 2> /dev/null || true
    fi
  done
}
# reap_env: one pass; XVFB_TEST_REAP_HOOK (a function name, test 15 only) is called after it with the same entry
reap_env() {
  reap_env_pass "$1"
  [ -z "${XVFB_TEST_REAP_HOOK:-}" ] || "$XVFB_TEST_REAP_HOOK" "$1"
}
# count_env <NAME=value>: how many processes hold that exact entry in their environment (this shell excepted; zombies read as none)
count_env() {
  seen=0
  for env in /proc/[0-9]*/environ; do
    victim=${env#/proc/}
    victim=${victim%/environ}
    [ "$victim" != "$$" ] || continue
    if { tr '\0' '\n' < "$env"; } 2> /dev/null | grep -qx "$1"; then seen=$((seen + 1)); fi
  done
  echo "$seen"
}
# reap_all <NAME=value>: reap_env repeated (up to 5 passes, 0.2 s apart) until none is left: one pass can kill a child before its parent,
# and the parent may start one more process before it is killed itself
reap_all() {
  passes=0
  while [ "$passes" -lt 5 ]; do
    reap_env "$1"
    [ "$(count_env "$1")" != 0 ] || return 0
    sleep 0.2
    passes=$((passes + 1))
  done
  reap_env "$1"
}
reap_tagged() {
  reap_all "XVFB_TEST_TAG=$1"
}
# proc_start <pid>: the start time of a process (field 22 of /proc/<pid>/stat, in clock ticks since boot), empty when it is gone. The
# fields are counted after the last `)`: the name in field 2 may hold spaces and parentheses. A pid is signalled only while it still has
# the start time recorded with it, so a pid that was reaped (dash reaps a background child while it waits for a foreground one) and
# given to another process is never hit.
proc_start() {
  stat=$(cat "/proc/$1/stat" 2> /dev/null) || return 0
  stat=${stat##*) }
  set -- $stat
  [ "$#" -ge 20 ] || return 0
  shift 19
  echo "$1"
}
# proc_running <pid>: the process exists and is not a zombie (a killed child stays one until it is waited for)
proc_running() {
  stat=$(cat "/proc/$1/stat" 2> /dev/null) || return 1
  stat=${stat##*) }
  [ "${stat%% *}" != Z ]
}
# kill_nested_pids: SIGKILL to each recorded nested pid that still has the start time recorded with it (see proc_start); one that has
# gone, or whose pid is now another process, is left alone
kill_recorded() {
  for nested in $1; do
    pid=${nested%%:*}
    started_at=${nested#*:}
    [ -n "$started_at" ] && [ "$(proc_start "$pid")" = "$started_at" ] && kill -KILL "$pid" 2> /dev/null || true
  done
}
kill_nested_pids() {
  kill_recorded "$nested_pids"
}
# reap_marks: every recorded nested mark, in the order recorded (parents before the children they may start), in full passes repeated
# (bounded) until one pass over all of them finds nothing alive: a process started during the cleanup by a parent not yet killed is
# caught by the next pass.
reap_marks() {
  rounds=0
  while [ "$rounds" -lt 5 ]; do
    for nested in $nested_marks; do
      reap_env "XVFB_TEST_MARK=$nested"
    done
    alive=0
    for nested in $nested_marks; do
      alive=$((alive + $(count_env "XVFB_TEST_MARK=$nested")))
    done
    [ "$alive" != 0 ] || return 0
    sleep 0.2
    rounds=$((rounds + 1))
  done
}
# reap_nested: the nested runs of this test, all of them (the part of cleanup_test that test 14 runs on real processes)
reap_nested() {
  # test 13 only (XVFB_TEST_GATE): the driver held before it starts its child is released first, and the cleanup waits (bounded) for the
  # child's marker, so the child really exists when the pid kill and the mark passes below run; outside the hook nothing changes
  if [ -n "${XVFB_TEST_GATE:-}" ] && [ -n "$nested_pids" ]; then
    echo go > "$XVFB_TEST_GATE"
    wait_file "$XVFB_TEST_GATE.child" 10 || true
  fi
  kill_nested_pids
  reap_marks
}
# The EXIT trap (regression "the_guard_watcher_ends_with_the_test"): a test that ends with a guard open (a TERM, any early exit) must
# not leave the watcher polling for up to `limit` seconds, after which it would reap and signal a finished test, with the launcher, the
# command and the server alive meanwhile. The tagged processes go first, then the watcher is stopped and reaped.
cleanup_test() {
  # a nested run of this test (cases 10 and 11), whether or not a guard is open: its mark is recorded before it starts, so a stop at any
  # point finds it, and every process of it (the test, its watcher, launcher, server, command) carries the mark
  reap_nested
  # the fixtures by pid first (a fixture still between its fork and its exec has only this test's own environment, with no fixture mark), then the marks as the second net
  kill_recorded "$fixture_pids"
  for nested in $fixture_marks; do
    reap_all "XVFB_TEST_MARK=$nested"
  done
  if [ -n "$guard_open" ]; then
    guard_open=
    reap_tagged "$tag"
    if [ -n "$guard_pid" ]; then
      kill "$guard_pid" 2> /dev/null || true
      wait "$guard_pid" 2> /dev/null || true
    fi
  fi
  rm -rf "$work"
}
trap cleanup_test EXIT
watchdog_fired() {
  echo "  FAIL  the launcher did not finish within ${limit} s: killed by the watchdog (it, the command and the server)" >&2
  echo "test-xvfb-exec: stopped by the watchdog" >&2
  exit 1
}
# A stop between the fork of a nested run and the recording of its pid and mark finds nothing to reap, and the child would then run on:
# while `launching` is set the TERM is only noted and acted on right after the pid is recorded (the launcher's pattern in xvfb-exec.sh).
# The few instructions of that window cannot be forced from outside, so there is no deterministic test for it (as for the launcher's).
# Case 10's run is started inside a command substitution, where no pid can be recorded: its mark and its own 3 s watchdog cover it.
on_term() {
  if [ "$launching" = 1 ]; then
    pending=1
    return 0
  fi
  watchdog_fired
}
trap on_term TERM
# launch_fixture <mark> <command...>: a fixture process of tests 14 to 16, started with XVFB_TEST_MARK=<mark> (set only at its exec: until
# then the forked shell still has this test's own environment, which holds no mark of the fixture, so a scan of /proc cannot find it). Regression "a_term_between_a_fixture_fork_and_its_exec_leaves_no_fixture"
# (CodeRabbit, PR #48): the pid and start time go into fixture_pids right after the fork, a TERM in that window is only noted (launching,
# pending) and acted on after the registration, so cleanup_test always finds the fixture by pid. The pid is left in fixture_last.
# XVFB_TEST_FIXTURE_WINDOW (a function name, test 16 only) is called inside the window.
launch_fixture() {
  fixture_mark=$1
  shift
  launching=1
  XVFB_TEST_MARK="$fixture_mark" "$@" &
  fixture_last=$!
  [ -z "${XVFB_TEST_FIXTURE_WINDOW:-}" ] || "$XVFB_TEST_FIXTURE_WINDOW"
  fixture_pids="$fixture_pids $fixture_last:$(proc_start "$fixture_last")"
  launching=0
  [ "$pending" != 1 ] || watchdog_fired
}
guard_begin() {
  guard_n=$((guard_n + 1))
  tag=$$-$guard_n
  guard_open=1
  rm -f "$work/guard-done" "$work/guard-expired"
  (
    t=$tag
    n=0
    while [ ! -e "$work/guard-done" ] && [ "$n" -lt $((limit * 10)) ]; do
      sleep 0.1
      n=$((n + 1))
    done
    if [ ! -e "$work/guard-done" ]; then
      echo expired > "$work/guard-expired"
      # TERM first, then the reap: the signal waits while the test is blocked on the launcher and is acted on the moment the reap ends it,
      # before the next command (the other order let a loop start its next launcher first, which then held the deferred TERM for ever)
      kill -TERM "$main" 2> /dev/null
      reap_tagged "$t"
    fi
  ) &
  guard_pid=$!
}
guard_end() {
  [ -n "$guard_open" ] || return 0
  guard_open=
  : > "$work/guard-done"
  wait "$guard_pid" 2> /dev/null
  if [ -e "$work/guard-expired" ]; then
    watchdog_fired
  fi
}

# fake <body>: an `Xvfb` that records its pid, then does what the body says. $3 is the file descriptor of `-displayfd`.
fake() {
  guard_end
  guard_begin
  printf '#!/bin/sh\necho $$ >> "%s/servers"\n%s\n' "$work" "$1" > "$work/bin/Xvfb"
  chmod +x "$work/bin/Xvfb"
  : > "$work/servers"
}

alive_servers() {
  count=0
  for pid in $(cat "$work/servers"); do
    kill -0 "$pid" 2>/dev/null && count=$((count + 1))
  done
  echo "$count"
}

# wait_file <file> [seconds]: a bounded wait for a file the command writes when it is up (never a fixed sleep).
wait_file() {
  ticks=0
  while [ ! -s "$1" ] && [ "$ticks" -lt $((${2:-20} * 10)) ]; do
    sleep 0.1
    ticks=$((ticks + 1))
  done
  [ -s "$1" ]
}

# wait_log <text> [seconds]: a bounded wait for a line of the launcher's phase log.
wait_log() {
  ticks=0
  while ! grep -q "$1" "$work/runner.log" 2> /dev/null && [ "$ticks" -lt $((${2:-20} * 10)) ]; do
    sleep 0.1
    ticks=$((ticks + 1))
  done
  grep -q "$1" "$work/runner.log" 2> /dev/null
}

# settle: a bounded wait until no fake server is alive.
settle() {
  ticks=0
  while [ "$(alive_servers)" != 0 ] && [ "$ticks" -lt 50 ]; do
    sleep 0.1
    ticks=$((ticks + 1))
  done
}

run() {
  PATH="$work/bin:$PATH" XVFB_EXEC_LOG="$work/runner.log" XVFB_TEST_TAG="$tag" sh "$exec_script" "$@"
}

# marked_count <mark>: the number of processes whose environment holds XVFB_TEST_MARK=<mark> (this shell excepted)
marked_count() {
  count_env "XVFB_TEST_MARK=$1"
}

# nested_case: test 11 and, in the driver run of test 12, the same case alone (XVFB_TEST_NESTED_ONLY).
nested_case() {
  # 11. Regression test "the_guard_watcher_ends_with_the_test": the test is told to stop while a guard is open (the run above holds a
  # guarded launcher, a command and a server, and waits on them): the EXIT trap must reap them and stop the watcher at once, where it
  # once left all four alive until the watcher's own limit (90 s). Every process of that run carries XVFB_TEST_MARK, so anything of it
  # still alive after the stop is a leftover; the check first proves the mark is seen (a scan that sees nothing would pass for ever).
  if [ -z "${XVFB_TEST_SELF:-}" ] && [ -z "${XVFB_EXEC_UNDER_TEST:-}" ]; then
    mark=${XVFB_TEST_NESTED_MARK:-guard-$$-$(date +%s)}
    nested_marks="$nested_marks $mark"
    if [ -n "${XVFB_TEST_GATE:-}" ]; then  # test 13: the driver is held here, up but before it starts its child
      echo ready > "$XVFB_TEST_GATE.ready"  # tells test 13 it is at the gate
      wait_file "$XVFB_TEST_GATE" 60
    fi
    rm -f "$work/held-up"
    launching=1
    XVFB_TEST_MARK="$mark" XVFB_TEST_SELF=1 XVFB_TEST_HOLD="$work/held-up" XVFB_TEST_LIMIT=90 sh "$here/test-xvfb-exec.sh" > /dev/null 2>&1 &
    inner=$!
    nested_pids="$nested_pids $inner:$(proc_start "$inner")"
    launching=0
    [ "$pending" != 1 ] || watchdog_fired
    if wait_file "$work/held-up" 30; then
      before=$(marked_count "$mark")
      [ "$before" -ge 4 ] || fail "case 11: only $before process(es) of the held run carry the mark before the stop (setup error: expected the test, watcher, launcher, command and server)"
      started=$(date +%s)
      [ -z "${XVFB_TEST_NESTED_HOLD:-}" ] || wait_file "$work/never-written" 120  # driver run of test 12: stopped here, inside the wait
      kill -TERM "$inner"
      wait "$inner" 2> /dev/null
      nested_pids=
      ticks=0
      left=$(marked_count "$mark")
      while [ "$left" != 0 ] && [ "$ticks" -lt 50 ]; do
        sleep 0.1
        ticks=$((ticks + 1))
        left=$(marked_count "$mark")
      done
      elapsed=$(($(date +%s) - started))
      [ "$left" = 0 ] && [ "$elapsed" -le 10 ] && pass "a test stopped with a guard open leaves no watcher and no tagged process (all gone ${elapsed} s after the stop)" \
        || fail "the guard watcher or a tagged process outlived the test: $left process(es) of the stopped run alive after ${elapsed} s"
      reap_env "XVFB_TEST_MARK=$mark"
    else
      kill -TERM "$inner" 2> /dev/null
      wait "$inner" 2> /dev/null
      nested_pids=
      reap_env "XVFB_TEST_MARK=$mark"
      fail "case 11: the held run did not start within 30 s (setup error)"
    fi
  fi
}

# The held case of test 11 (XVFB_TEST_HOLD=<file>, only in the run test 11 starts, which the driver run of test 12 reaches too): one guarded launcher, then the test waits on it with
# the shell's `wait`, where a stop request is acted on at once. The command writes the file when it is up.
if [ -n "${XVFB_TEST_GATE:-}" ] && [ -n "${XVFB_TEST_HOLD:-}" ]; then
  echo child > "$XVFB_TEST_GATE.child"  # test 13: the child run says it started (the cleanup of the stopped outer run waits for this)
fi
if [ -n "${XVFB_TEST_HOLD:-}" ]; then
  fake 'echo 99 >&3; exec sleep 300'
  run 64x64x24 sh -c 'echo up > "$1"; exec sleep 300' sh "$XVFB_TEST_HOLD" > /dev/null 2>&1 &
  wait
  exit 0
fi

# driver_case: test 12, "a_stopped_outer_test_takes_the_nested_run_with_it" (also, with XVFB_TEST_C12_ONLY, the case alone: the outer run
# that test 13 stops). The test is told to stop while it waits for the nested run of case 11, with no guard open (the outer guard is
# closed by then). Its EXIT trap once left the nested test, its watcher, launcher, server and command alive until the nested watchdog
# expired (90 s; a probe found 7 processes). The driver is the test itself run as case 11 alone (XVFB_TEST_NESTED_ONLY), holding inside
# the wait (XVFB_TEST_NESTED_HOLD); the nested run carries a mark the driver knows. The driver's mark is recorded first (parents before
# the children they may start), both before the driver starts. XVFB_TEST_C12_EARLY (test 13): stop-ready as soon as the driver is up.
driver_case() {
  if [ -z "${XVFB_TEST_SELF:-}" ] && [ -z "${XVFB_EXEC_UNDER_TEST:-}" ] && [ -z "${XVFB_TEST_NESTED_ONLY:-}" ]; then
    dmark=${XVFB_TEST_C12_MARK:-outer-$$-$(date +%s)}
    nested_marks="$nested_marks $dmark-driver $dmark"
    launching=1
    XVFB_TEST_MARK="$dmark-driver" XVFB_TEST_C12_ONLY= XVFB_TEST_C12_EARLY= XVFB_TEST_NESTED_ONLY=1 XVFB_TEST_NESTED_HOLD=1 XVFB_TEST_NESTED_MARK="$dmark" sh "$here/test-xvfb-exec.sh" > /dev/null 2>&1 &
    driven=$!
    nested_pids="$nested_pids $driven:$(proc_start "$driven")"
    launching=0
    [ "$pending" != 1 ] || watchdog_fired
    want=5
    [ -z "${XVFB_TEST_C12_EARLY:-}" ] || want=1
    ticks=0
    up=0
    while [ "$up" -lt "$want" ] && [ "$ticks" -lt 300 ]; do
      sleep 0.1
      ticks=$((ticks + 1))
      if [ -n "${XVFB_TEST_C12_EARLY:-}" ]; then up=$(marked_count "$dmark-driver"); else up=$(marked_count "$dmark"); fi
    done
    if [ "$up" -ge "$want" ]; then
      [ -z "${XVFB_TEST_C12_EARLY:-}" ] || wait_file "$work/never-written" 120  # test 13 stops this run here
      started=$(date +%s)
      kill -TERM "$driven"
      wait "$driven" 2> /dev/null
      nested_pids=
      ticks=0
      left=$(marked_count "$dmark")
      while [ "$left" != 0 ] && [ "$ticks" -lt 50 ]; do
        sleep 0.1
        ticks=$((ticks + 1))
        left=$(marked_count "$dmark")
      done
      elapsed=$(($(date +%s) - started))
      [ "$left" = 0 ] && [ "$elapsed" -le 10 ] && pass "a test stopped while it waits for its nested run takes the nested run with it (all gone ${elapsed} s after the stop)" \
        || fail "the nested run outlived the stopped outer test: $left process(es) alive after ${elapsed} s"
      reap_all "XVFB_TEST_MARK=$dmark-driver"
      reap_all "XVFB_TEST_MARK=$dmark"
    else
      kill -TERM "$driven" 2> /dev/null
      wait "$driven" 2> /dev/null
      nested_pids=
      reap_all "XVFB_TEST_MARK=$dmark-driver"
      reap_all "XVFB_TEST_MARK=$dmark"
      fail "case 12: the nested run was not up within 30 s ($up marked process(es); setup error)"
    fi
  fi
}

# The outer run of test 13 (XVFB_TEST_C12_ONLY): test 12 alone, so it can be stopped before its driver has started its child.
if [ -n "${XVFB_TEST_C12_ONLY:-}" ]; then
  driver_case
  [ "$failures" = 0 ]
  exit
fi

# The driver run of test 12 (XVFB_TEST_NESTED_ONLY): case 11 alone, so it can be stopped inside its waits.
if [ -n "${XVFB_TEST_NESTED_ONLY:-}" ]; then
  nested_case
  [ "$failures" = 0 ]
  exit
fi

# The run of test 16 (XVFB_TEST_FIXTURE_ONLY=<the outer work folder>): one fixture launch whose window gets a TERM, nothing else. The fixture
# waits for <folder>/go and only then execs `sleep` with XVFB_TEST_FIXTURE_EXEC_MARK, so until then it has no exec mark of its own (the launch mark, which the nested run does not scan, is set by launch_fixture at the exec of the `sh`).
fixture_term_hook() {
  echo "$fixture_last:$(proc_start "$fixture_last")" > "$XVFB_TEST_FIXTURE_ONLY/fixture-pid"  # pid:start time (the same record as fixture_pids)
  kill -TERM "$main"  # lands inside the window: noted, acted on after the registration
}
if [ -n "${XVFB_TEST_FIXTURE_ONLY:-}" ]; then
  XVFB_TEST_FIXTURE_WINDOW=fixture_term_hook
  launch_fixture "${XVFB_TEST_FIXTURE_LAUNCH_MARK:-fixture-launch}" sh -c 'n=0; while [ ! -e "$1" ] && [ "$n" -lt 200 ]; do sleep 0.05; n=$((n + 1)); done; [ -e "$1" ] || exit 1; XVFB_TEST_MARK="$2" exec sleep 60' sh "$XVFB_TEST_FIXTURE_ONLY/go" "$XVFB_TEST_FIXTURE_EXEC_MARK"
  exit 0  # not reached: the TERM was lost
fi

# 0. Why `xvfb-run` could hang: the shell loses a trapped signal that arrives before its `wait` begins (a measurement, not a check of
# this script; the 4 s are the lifetime of the stand-in server).
started=$(date +%s)
sh -c 'trap : USR1; (trap "" USR1; exec sleep 4) & kill -USR1 $$; wait || :'
echo "  measured: a SIGUSR1 sent before the shell's wait did not end the wait: it lasted $(($(date +%s) - started)) s, the whole life of the server (xvfb-run's pattern)"

# 1. The bug: a server that is ready at once (the display number is written before the script looks) must be used, never waited for.
fake 'echo 99 >&3; exec sleep 60'
bad=0
for round in $(seq 1 40); do
  : > "$work/runner.log"
  out=$(run 64x64x24 sh -c 'echo "$DISPLAY"; exit 7') && status=0 || status=$?
  [ "$status" = 7 ] && [ "$out" = ":99" ] || bad=$((bad + 1))
done
settle
[ "$bad" = 0 ] && pass "a server ready at once is used: 40 runs, the command's status and DISPLAY each time" || fail "a server ready at once was lost in $bad of 40 runs"
[ "$(alive_servers)" = 0 ] && pass "and no server is left running" || fail "a server is left running after a normal end"

# 2. A server that never comes up: bounded, retried with a fresh server, status 125, nothing left running.
fake 'exec sleep 60'
started=$(date +%s)
out=$(XVFB_EXEC_TRIES=2 XVFB_EXEC_TICKS=5 run 64x64x24 true 2>&1) && status=0 || status=$?
elapsed=$(($(date +%s) - started))
[ "$status" = 125 ] && pass "a server that never comes up ends with status 125" || fail "a silent server ended with status $status, expected 125"
[ "$elapsed" -le 20 ] && pass "in a bounded time (${elapsed} s)" || fail "a silent server took ${elapsed} s"
[ "$(wc -l < "$work/servers")" = 2 ] && pass "after trying a second, fresh server" || fail "the silent server was tried $(wc -l < "$work/servers") time(s), expected 2"
[ "$(alive_servers)" = 0 ] && pass "and neither is left running" || fail "a silent server is left running"

# 3. The first server hangs, the second works: the run goes on with the second.
fake 'if [ "$(wc -l < "'"$work"'/servers")" -ge 2 ]; then echo 5 >&3; exec sleep 60; fi; exec sleep 60'
out=$(XVFB_EXEC_TICKS=5 run 64x64x24 sh -c 'echo "$DISPLAY"; exit 3') && status=0 || status=$?
[ "$status" = 3 ] && [ "$out" = ":5" ] && pass "a second server is used when the first never comes up" || fail "retry: status $status, output '$out'"

# 4. A server that dies before it is ready is tried again at once, not waited for.
fake 'if [ "$(wc -l < "'"$work"'/servers")" -ge 2 ]; then echo 6 >&3; exec sleep 60; fi; exit 1'
out=$(run 64x64x24 sh -c 'echo "$DISPLAY"') && status=0 || status=$?
[ "$status" = 0 ] && [ "$out" = ":6" ] && pass "a server that dies at start is replaced" || fail "dead server: status $status, output '$out'"

# 5. A half-written number (no line feed yet) is not a display.
fake 'printf 1 >&3; sleep 1; echo 2 >&3; exec sleep 60'  # "1" alone is a valid number: only the line feed says it is complete
out=$(run 64x64x24 sh -c 'echo "$DISPLAY"') && status=0 || status=$?
[ "$out" = ":12" ] && pass "a number is read only when its line is complete" || fail "partial number: output '$out'"

# 5b. A stop request that reaches the launcher while it starts the server (E42 review): the server must not be left running. The fake
# server signals the launcher from inside itself; whether that lands before or after the launcher recorded the pid cannot be forced
# from outside (the window is the few instructions between the fork and `server=$!`), so this runs many times and checks the outcome
# either way. The deferred handling itself is the `launching` flag of xvfb-exec.sh.
fake 'kill -TERM $PPID; exec sleep 60'
bad=0
for round in $(seq 1 30); do
  run 64x64x24 sleep 30 >/dev/null 2>&1
  status=$?
  [ "$status" = 143 ] || bad=$((bad + 1))
done
settle
[ "$bad" = 0 ] && pass "a stop during the server start ends with 143 (30 runs)" || fail "a stop during the server start ended otherwise in $bad of 30 runs"
[ "$(alive_servers)" = 0 ] && pass "and leaves no server running" || fail "a stop during the server start left $(alive_servers) server(s) running"

# 6. A stop request ends the command and the server, and with XVFB_EXEC_ABORT_DUMP the command gets SIGABRT first.
fake 'echo 7 >&3; exec sleep 60'
rm -f "$work/aborted"
rm -f "$work/child"
PATH="$work/bin:$PATH" XVFB_EXEC_LOG="$work/runner.log" XVFB_EXEC_ABORT_DUMP=1 XVFB_TEST_TAG="$tag" timeout --foreground 120 sh "$exec_script" 64x64x24 \
  sh -c 'trap "echo yes > '"$work"'/aborted; exit 9" ABRT; echo $$ > '"$work"'/child; while :; do sleep 0.1; done' &
limit=$!
if wait_file "$work/child"; then
  kill -ALRM "$limit"  # the limit, as `timeout` takes it: status 124 and SIGTERM to the launcher
else
  kill -TERM "$limit" 2> /dev/null
  fail "case 6: the command did not start within 20 s"
fi
status=0
wait "$limit" || status=$?
settle
[ "$status" = 124 ] && pass "a run past its limit ends with the status 124 of timeout" || fail "stop: status $status, expected 124"
[ -f "$work/aborted" ] && pass "the command got SIGABRT first (the engine's faulthandler writes every stack then)" || fail "the command was not sent SIGABRT"
[ "$(alive_servers)" = 0 ] && ! kill -0 "$(cat "$work/child")" 2>/dev/null && pass "and neither the command nor the server is left" || fail "something is left running after a stop"
grep -q "told to stop" "$work/runner.log" && grep -q "command started" "$work/runner.log" && pass "the log names the phases" || fail "the phase log: $(cat "$work/runner.log")"

# 7. Regression test "a_second_stop_during_cleanup_does_not_restart_it": a second TERM that arrives while the cleanup runs is ignored.
# Without the `stopping` guard the handler runs the cleanup again inside the first and logs "told to stop" twice. The command makes the
# timing certain: it notes SIGABRT and SIGTERM in files without ending, and holds until a release file appears (at most 15 s), so the
# launcher is inside its cleanup (the 3 s dump wait, then the wait for the command) while the test works: it sends the second TERM
# after the SIGABRT note and releases the command after the SIGTERM note, that is after the launcher's dump wait is over.
fake 'echo 8 >&3; exec sleep 60'
: > "$work/runner.log"
rm -f "$work/child2" "$work/abrt-received" "$work/term-received" "$work/release"
PATH="$work/bin:$PATH" XVFB_EXEC_LOG="$work/runner.log" XVFB_EXEC_ABORT_DUMP=1 XVFB_TEST_TAG="$tag" sh "$exec_script" 64x64x24 \
  sh -c 'trap "echo yes > '"$work"'/abrt-received" ABRT; trap "echo yes > '"$work"'/term-received" TERM; echo $$ > '"$work"'/child2; n=0; while [ ! -e '"$work"'/release ] && [ "$n" -lt 150 ]; do sleep 0.1; n=$((n + 1)); done' &
launcher=$!
if wait_file "$work/child2"; then
  started=$(date +%s)
  kill -TERM "$launcher"
  if wait_file "$work/abrt-received" 5; then
    kill -TERM "$launcher"
    # the launcher says it ignored the repeated stop: without that line the guard was not exercised (a setup failure, never a pass)
    wait_log "stop ignored: cleanup already running" 12 || { fail "case 7: the launcher never logged that it ignored the second stop"; setup_failed=1; }
    # hold the command until the launcher has got through its dump wait to the SIGTERM (the first one, or without the guard the
    # second one's nested cleanup after its own dump wait): until then the launcher is certainly inside the cleanup
    wait_file "$work/term-received" 12 || fail "case 7: the launcher never sent SIGTERM to the command (setup error)"
    echo yes > "$work/release"
    status=0
    wait "$launcher" || status=$?
    elapsed=$(($(date +%s) - started))
    told=$(grep -c "told to stop" "$work/runner.log")
    settle
  else
    echo yes > "$work/release"
    wait "$launcher" 2> /dev/null
    fail "case 7: the launcher never sent SIGABRT after the first stop (setup error); the second-stop assertions were not run"
    status=setup elapsed=0 told=0
  fi
else
  kill -TERM "$launcher" 2> /dev/null
  wait "$launcher" 2> /dev/null
  fail "case 7: the command did not start within 20 s (setup error); the stop assertions were not run"
  status=setup elapsed=0 told=0
fi
[ -z "${setup_failed:-}" ] && [ "$status" = 143 ] && [ "$elapsed" -le 8 ] && [ "$told" = 1 ] && pass "a second stop during the cleanup does not restart it (status 143 in ${elapsed} s, one dump)" \
  || fail "second stop (or its acknowledgement line): status $status, ${elapsed} s, 'told to stop' logged $told time(s); expected 143, at most 8 s, once"
[ "$(alive_servers)" = 0 ] && ! kill -0 "$(cat "$work/child2")" 2>/dev/null && pass "and neither the server nor the command is left" || fail "something is left after the second stop"

# 8. A stop ends the descendants of the command too (its process group), not only the command.
fake 'echo 9 >&3; exec sleep 60'
rm -f "$work/grandchild"
PATH="$work/bin:$PATH" XVFB_TEST_TAG="$tag" timeout --foreground 120 sh "$exec_script" 64x64x24 sh -c 'sleep 300 & echo $! > '"$work"'/grandchild; wait' &
limit=$!
if wait_file "$work/grandchild"; then
  kill -ALRM "$limit"
else
  kill -TERM "$limit" 2> /dev/null
  fail "case 8: the command did not start within 20 s"
fi
wait "$limit" 2> /dev/null
settle
[ -s "$work/grandchild" ] && ! kill -0 "$(cat "$work/grandchild")" 2>/dev/null && pass "a stop ends a descendant of the command" || fail "a descendant of the command is left running"

# 8b. Regression test "a_stop_before_setsid_has_made_the_group_still_ends_the_command" (E42 review): a stop that arrives between the
# fork and the `setsid` call finds no process group; the old cleanup then waited for the command without stopping it. A stand-in
# `setsid` that waits before it hands over to the real one holds that window open.
fake 'echo 10 >&3; exec sleep 60'
real_setsid=$(command -v setsid)
printf '#!/bin/sh\necho up > "%s/setsid-up"\nsleep 6\nexec "%s" "$@"\n' "$work" "$real_setsid" > "$work/bin/setsid"
chmod +x "$work/bin/setsid"
rm -f "$work/setsid-up" "$work/late-command"
PATH="$work/bin:$PATH" XVFB_TEST_TAG="$tag" timeout --foreground 60 sh "$exec_script" 64x64x24 sh -c 'echo started > '"$work"'/late-command; sleep 300' &
launcher=$!
if wait_file "$work/setsid-up"; then
  started=$(date +%s)
  kill -TERM "$launcher"
  status=0
  wait "$launcher" || status=$?
  elapsed=$(($(date +%s) - started))
  settle
  [ "$status" = 143 ] && [ "$elapsed" -le 5 ] && pass "a stop before setsid made the group ends the run at once (status 143 in ${elapsed} s)" \
    || fail "stop before setsid: status $status after ${elapsed} s, expected 143 within 5 s (the stand-in setsid waits 6 s)"
  sleep 7  # past the stand-in's wait: the command must never have started
  [ ! -e "$work/late-command" ] && [ "$(alive_servers)" = 0 ] && pass "and the command never started, no server is left" || fail "the command ran or a server is left after a stop before setsid"
else
  kill -TERM "$launcher" 2> /dev/null
  wait "$launcher" 2> /dev/null
  fail "case 8b: setsid was not reached within 20 s"
fi
rm -f "$work/bin/setsid"

# Case 8c needs the signal log of xvfb-exec.sh: it is expected to fail under XVFB_EXEC_UNDER_TEST with a shim (an xvfb-run shim has no XVFB_EXEC_SIGNAL_LOG).
# 8c. Regression test "no_signal_to_the_command_pid_after_its_reap" (CodeRabbit, PR #42): once `wait` has reaped the command its pid
# may belong to another process, so the cleanup after a normal end signals the group only. dash's `kill` is a builtin and cannot be
# intercepted from the PATH, so XVFB_EXEC_SIGNAL_LOG (off by default) makes xvfb-exec.sh log the arguments of every `kill` it runs.
# A descendant keeps the group alive, so the cleanup does signal it (the check that the log sees the group signals).
fake 'echo 11 >&3; exec sleep 60'
rm -f "$work/signals" "$work/cmdpid"
export XVFB_EXEC_SIGNAL_LOG="$work/signals"
run 64x64x24 sh -c 'sleep 300 & echo $$ > '"$work"'/cmdpid; exit 0' > /dev/null 2>&1 && status=0 || status=$?
unset XVFB_EXEC_SIGNAL_LOG
settle
cmdpid=$(cat "$work/cmdpid" 2> /dev/null || echo none)
direct=$(grep -c -- " $cmdpid\$" "$work/signals" 2> /dev/null || true)
group=$(grep -c -- " -$cmdpid\$" "$work/signals" 2> /dev/null || true)
[ "$status" = 0 ] && [ "${group:-0}" -ge 1 ] && pass "the cleanup after a normal end signals the command's group ($group signal(s) logged)" \
  || fail "signal log: status $status, group signals '$group' (the hook or the group signal is missing): $(cat "$work/signals" 2> /dev/null)"
[ "${direct:-1}" = 0 ] && pass "and no signal goes to the command's pid after its reap" \
  || fail "the command pid $cmdpid was signalled directly '$direct' time(s) after its reap: $(grep -- " $cmdpid\$" "$work/signals" 2> /dev/null)"

# 9. The display has an authorisation cookie of its own (real Xvfb; no X client tool is installed in the image, so the check talks
# to the display through libX11 with the engine's own Python): the command, given XAUTHORITY, connects; a client without the cookie
# is refused.
cat > "$work/connect.py" <<'PYEND'
import ctypes, ctypes.util, os, sys
lib = ctypes.CDLL(ctypes.util.find_library("X11"))
lib.XOpenDisplay.restype = ctypes.c_void_p
lib.XOpenDisplay.argtypes = [ctypes.c_char_p]
opened = lib.XOpenDisplay(os.environ["DISPLAY"].encode()) is not None
if len(sys.argv) > 1:
    os.environ["XAUTHORITY"] = "/dev/null"
    print("with:%s without:%s" % (opened, lib.XOpenDisplay(os.environ["DISPLAY"].encode()) is not None))
PYEND
python=/opt/renpy/lib/py3-linux-x86_64/python
rm -f "$work/bin/Xvfb"  # the real server from here on
guard_end
guard_begin
# E47: the output came out empty once, with the status and stderr thrown away. Both are kept, and the launcher's phase log, so the next
# failure says where it stopped.
: > "$work/auth.log"
out=$(XVFB_EXEC_LOG="$work/auth.log" XVFB_TEST_TAG="$tag" sh "$exec_script" 64x64x24 "$python" -I "$work/connect.py" both 2> "$work/auth.err") && status=0 || status=$?
[ "$out" = "with:True without:False" ] && pass "a client with the run's cookie connects and one without it is refused" \
  || fail "authorisation: '$out' (status $status)
-- stderr
$(cat "$work/auth.err")
-- launcher log
$(cat "$work/auth.log")"

guard_end

# 10. The watchdog itself: a launcher that ignores every stop and never ends must fail the test within the bound, not hang it. This
# test is run again with such a launcher put under the same checks and a 3 s watchdog; the outer `timeout` is the only other bound.
if [ -z "${XVFB_TEST_SELF:-}" ] && [ -z "${XVFB_EXEC_UNDER_TEST:-}" ]; then
  printf '#!/bin/sh\ntrap "" TERM INT HUP\nwhile :; do sleep 1; done\n' > "$work/hang-launcher.sh"
  started=$(date +%s)
  hang_mark=hang-$$-$(date +%s)
  nested_marks="$nested_marks $hang_mark"
  hang_out=$(XVFB_TEST_MARK="$hang_mark" XVFB_TEST_SELF=1 XVFB_EXEC_UNDER_TEST="$work/hang-launcher.sh" XVFB_TEST_LIMIT=3 timeout 60 sh "$here/test-xvfb-exec.sh" 2>&1)
  hang_status=$?
  elapsed=$(($(date +%s) - started))
  [ "$hang_status" = 1 ] && [ "$elapsed" -le 30 ] && printf '%s' "$hang_out" | grep -q "killed by the watchdog" \
    && pass "a launcher that never ends fails the test within the bound (${elapsed} s), it does not hang it" \
    || fail "the watchdog: a launcher that never ends gave status $hang_status after ${elapsed} s"
fi

nested_case

driver_case

# 13. Regression test "a_stop_before_the_driver_starts_its_child_leaves_no_child" (CodeRabbit, PR #46): the outer run of test 12 is stopped
# when its driver is up but has not started its child (held by XVFB_TEST_GATE). The cleanup's first mark is reaped, then the gate is
# touched and the cleanup waits 1 s, so the driver, if it is still alive, starts its child in that window. With the child's mark scanned
# first and the driver killed after it, the child appeared in the window and outlived the driver (killed with SIGKILL, no trap); the
# driver's mark first and full passes leave nothing.
if [ -z "${XVFB_TEST_SELF:-}" ] && [ -z "${XVFB_EXEC_UNDER_TEST:-}" ] && [ -z "${XVFB_TEST_NESTED_ONLY:-}" ] && [ -z "${XVFB_TEST_C12_ONLY:-}" ]; then
  rmark=stop-$$-$(date +%s)
  nested_marks="$nested_marks $rmark $rmark-c12-driver $rmark-c12"
  rm -f "$work/gate" "$work/gate.ready" "$work/gate.child"
  launching=1
  XVFB_TEST_MARK="$rmark" XVFB_TEST_C12_ONLY=1 XVFB_TEST_C12_EARLY=1 XVFB_TEST_C12_MARK="$rmark-c12" XVFB_TEST_GATE="$work/gate" sh "$here/test-xvfb-exec.sh" > /dev/null 2>&1 &
  outer=$!
  nested_pids="$nested_pids $outer:$(proc_start "$outer")"
  launching=0
  [ "$pending" != 1 ] || watchdog_fired
  ticks=0
  up=0
  while [ "$up" = 0 ] && [ "$ticks" -lt 300 ]; do
    sleep 0.1
    ticks=$((ticks + 1))
    up=$(marked_count "$rmark-c12-driver")
  done
  if [ "$up" != 0 ]; then
    wait_file "$work/gate.ready" 30 || fail "case 13: the driver never reached its gate (setup error)"  # then the outer run holds in its wait
    kill -TERM "$outer"
    wait "$outer" 2> /dev/null
    nested_pids=
    ticks=0
    left=$(($(marked_count "$rmark-c12-driver") + $(marked_count "$rmark-c12")))
    while [ "$left" != 0 ] && [ "$ticks" -lt 50 ]; do
      sleep 0.1
      ticks=$((ticks + 1))
      left=$(($(marked_count "$rmark-c12-driver") + $(marked_count "$rmark-c12")))
    done
    [ -s "$work/gate.child" ] || fail "case 13: the child never started during the cleanup (setup error; the zero below proves nothing)"
    [ "$left" = 0 ] && [ -s "$work/gate.child" ] && pass "a stop before the driver starts its child leaves no child (gate released during the cleanup, nothing alive)" \
      || fail "the stopped run left $left process(es) of its driver or child alive (gate touched: $([ -e "$work/gate" ] && echo yes || echo no))"
  else
    kill -TERM "$outer" 2> /dev/null
    wait "$outer" 2> /dev/null
    nested_pids=
    fail "case 13: the driver was not up within 30 s (setup error)"
  fi
  reap_all "XVFB_TEST_MARK=$rmark-c12-driver"
  reap_all "XVFB_TEST_MARK=$rmark-c12"
  reap_all "XVFB_TEST_MARK=$rmark"
fi

if [ -z "${XVFB_TEST_SELF:-}" ] && [ -z "${XVFB_TEST_NESTED_ONLY:-}" ] && [ -z "${XVFB_TEST_C12_ONLY:-}" ]; then
  # 14. Regression test "a_reused_pid_is_not_killed" (CodeRabbit, PR #46): a recorded pid whose start time differs is another process
  # now (the pid was reaped and reused) and is left alone; with the right start time the process is killed (the control).
  fm=fixture-14-$$-$(date +%s)
  fixture_marks="$fixture_marks $fm"  # the fixtures own record, apart from nested_marks (the state under test): a stop anywhere reaps them
  nested_marks=
  launch_fixture "$fm" sleep 60
  wrong=$fixture_last
  launch_fixture "$fm" sleep 60
  right=$fixture_last
  nested_pids="$wrong:1 $right:$(proc_start "$right")"
  reap_nested
  nested_pids=
  sleep 0.3
  proc_running "$wrong" && pass "a pid recorded with another start time is left alone (a reused pid is not killed)" \
    || fail "a pid with a wrong start time was killed"
  proc_running "$right" && fail "a pid with the right start time was not killed (the control)" \
    || pass "and one with the right start time is killed"
  kill -KILL "$wrong" "$right" 2> /dev/null || true
  wait "$right" 2> /dev/null
  wait "$wrong" 2> /dev/null

  # 15. Regression test "a_process_started_during_the_cleanup_by_a_parent_not_yet_killed_is_caught": the marks are listed child first,
  # so the first pass finds no child; the hook (run after the first reap) lets the parent start the child, and only a second pass finds
  # it. A single pass would leave it.
  cm=reap-child-$$-$(date +%s)
  pm=reap-parent-$$-$(date +%s)
  fixture_marks="$fixture_marks $cm $pm"  # before the parent starts
  rm -f "$work/p-go" "$work/p-child"
  child_exec=
  # the parent's own child forks with the parent's mark in its environment (the scan of $pm finds it before its exec), so the registry
  # of the parent plus the marks cover the child too
  launch_fixture "$pm" sh -c 'n=0; while [ ! -e "$1/p-go" ] && [ "$n" -lt 300 ]; do sleep 0.05; n=$((n + 1)); done; [ -e "$1/p-go" ] || exit 1; XVFB_TEST_MARK="$2" sleep 60 & echo $! > "$1/p-child"; wait' sh "$work" "$cm"
  parent=$fixture_last
  # the parent must carry its mark before the first pass (a scan of its environment), so wait for it
  ticks=0
  while [ "$(marked_count "$pm")" = 0 ] && [ "$ticks" -lt 100 ]; do
    sleep 0.1
    ticks=$((ticks + 1))
  done
  reap_hook() {
    if [ "$1" = "XVFB_TEST_MARK=$cm" ] && [ ! -e "$work/p-go" ]; then
      : > "$work/p-go"
      wait_file "$work/p-child" 10 || true
      # the pid file proves the fork, not the exec: until the child carries its own mark it is still marked as the parent, and the parent
      # scan would kill it, so a single pass would pass. Require the child's mark (bounded).
      t=0
      while [ "$(marked_count "$cm")" = 0 ] && [ "$t" -lt 100 ]; do
        sleep 0.1
        t=$((t + 1))
      done
      [ "$(marked_count "$cm")" = 0 ] || child_exec=1
    fi
  }
  nested_marks="$cm $pm"
  XVFB_TEST_REAP_HOOK=reap_hook
  reap_marks
  XVFB_TEST_REAP_HOOK=
  nested_marks=
  left=$(marked_count "$cm")
  [ -n "$child_exec" ] || fail "case 15: the child never carried its own mark during the cleanup (setup error; the result below proves nothing)"
  [ -s "$work/p-child" ] && [ "$left" = 0 ] && pass "a process started during the cleanup by a parent not yet killed is caught by the next pass" \
    || fail "case 15: the child started during the cleanup was left alive ($left process(es); child pid file: $([ -s "$work/p-child" ] && echo yes || echo no))"
  reap_all "XVFB_TEST_MARK=$cm"
  reap_all "XVFB_TEST_MARK=$pm"
  wait "$parent" 2> /dev/null

  # 16. Regression test "a_term_between_a_fixture_fork_and_its_exec_leaves_no_fixture" (CodeRabbit, PR #48): a run of this test (the
  # XVFB_TEST_FIXTURE_ONLY run above) gets a TERM after a fixture's fork and before its exec, inside the fork-to-registration window, whether or not the child has already exec'd. The
  # fixture waits for a go file and only then execs `sleep` with the exec mark (xm); the launch mark (lm) it carries after the exec is
  # unknown to the nested run's cleanup. When the run is gone the go file is written, and a fixture that outlived the run shows by xm.
  # So this case proves the pid registry of launch_fixture: without it the run's cleanup cannot find the fixture.
  xm=fixture-exec-$$-$(date +%s)
  lm=fixture-launch-$$-$(date +%s)
  fixture_marks="$fixture_marks $xm $lm"
  rm -rf "$work/f16"
  mkdir -p "$work/f16"
  status=0
  XVFB_TEST_FIXTURE_ONLY="$work/f16" XVFB_TEST_FIXTURE_EXEC_MARK="$xm" XVFB_TEST_FIXTURE_LAUNCH_MARK="$lm" timeout 60 sh "$here/test-xvfb-exec.sh" > /dev/null 2>&1 || status=$?
  frec=$(cat "$work/f16/fixture-pid" 2> /dev/null)
  fpid=${frec%%:*}
  fstart=${frec#*:}
  # f16_running: the fixture of this case is alive (not a zombie) and still has its start time, so a reused pid is another process
  f16_running() { [ "$(proc_start "$fpid")" = "$fstart" ] && proc_running "$fpid"; }
  : > "$work/f16/go"
  sleep 1
  if [ -z "$fpid" ] || [ -z "$fstart" ]; then
    fail "case 16: the run never started its fixture (setup error; the result proves nothing)"
  elif [ "$status" != 1 ]; then
    fail "case 16: the run ended with status $status instead of 1 (the TERM was lost or the run broke; setup error)"
  else
    left=$(marked_count "$xm")
    if [ "$left" = 0 ] && ! f16_running; then
      pass "a TERM between a fixture's fork and its exec leaves no fixture (the pid registry reaps it)"
    else
      fail "a fixture started before a TERM outlived the stopped run ($left process(es) with its mark; pid $fpid running: $(f16_running && echo yes || echo no))"
    fi
  fi
  reap_all "XVFB_TEST_MARK=$xm"
  reap_all "XVFB_TEST_MARK=$lm"
  [ -z "$fpid" ] || kill_recorded "$fpid:$fstart"
fi

if [ "$failures" != 0 ]; then
  echo "test-xvfb-exec: $failures check(s) failed" >&2
  exit 1
fi
echo "test-xvfb-exec: ok"
