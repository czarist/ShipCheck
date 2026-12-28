#!/bin/sh
# Regression test "a_server_ready_before_the_wait_is_not_lost" and its neighbours (E42): tools/xvfb-exec.sh against fake Xvfb servers
# (a script on the PATH of the test), so the cases that decide a hang are exact and need no display. Run inside the SDK image by
# run-sdk-tests.sh, before level 4. `xvfb-run`, which this replaced, waited for a SIGUSR1 that a fast server sent before the wait
# began, and so waited for ever (GitHub run 51834110827, the `auto` run of level 4, 100 s of silence).
set -u

here=$(cd "$(dirname "$0")" && pwd)
exec_script=${XVFB_EXEC_UNDER_TEST:-$here/xvfb-exec.sh}  # another script may be put under the same checks (the E42 red run used an xvfb-run shim)
limit=${XVFB_TEST_LIMIT:-60}
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/bin"
failures=0

fail() {
  echo "  FAIL  $1" >&2
  failures=$((failures + 1))
}
pass() {
  echo "  ok    $1"
}

# fake <body>: an `Xvfb` that records its pid, then does what the body says. $3 is the file descriptor of `-displayfd`.
fake() {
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

run() {
  PATH="$work/bin:$PATH" XVFB_EXEC_LOG="$work/runner.log" timeout "$limit" sh "$exec_script" "$@"
}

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
[ "$bad" = 0 ] && pass "a server ready at once is used: 40 runs, the command's status and DISPLAY each time" || fail "a server ready at once was lost in $bad of 40 runs"
sleep 1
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
sleep 1
[ "$bad" = 0 ] && pass "a stop during the server start ends with 143 (30 runs)" || fail "a stop during the server start ended otherwise in $bad of 30 runs"
[ "$(alive_servers)" = 0 ] && pass "and leaves no server running" || fail "a stop during the server start left $(alive_servers) server(s) running"

# 6. A stop request ends the command and the server, and with XVFB_EXEC_ABORT_DUMP the command gets SIGABRT first.
fake 'echo 7 >&3; exec sleep 60'
rm -f "$work/aborted"
PATH="$work/bin:$PATH" XVFB_EXEC_LOG="$work/runner.log" XVFB_EXEC_ABORT_DUMP=1 timeout --foreground 3 sh "$exec_script" 64x64x24 \
  sh -c 'trap "echo yes > '"$work"'/aborted; exit 9" ABRT; echo $$ > '"$work"'/child; while :; do sleep 0.1; done'
status=$?
sleep 1
[ "$status" = 124 ] && pass "a run past its limit ends with the status 124 of timeout" || fail "stop: status $status, expected 124"
[ -f "$work/aborted" ] && pass "the command got SIGABRT first (the engine's faulthandler writes every stack then)" || fail "the command was not sent SIGABRT"
[ "$(alive_servers)" = 0 ] && ! kill -0 "$(cat "$work/child")" 2>/dev/null && pass "and neither the command nor the server is left" || fail "something is left running after a stop"
grep -q "told to stop" "$work/runner.log" && grep -q "command started" "$work/runner.log" && pass "the log names the phases" || fail "the phase log: $(cat "$work/runner.log")"

# 7. Regression test "a_second_stop_during_cleanup_does_not_restart_it": a second TERM that arrives while the cleanup waits for the
# stack dump is ignored. Without the `stopping` guard the handler runs the cleanup again inside the first, and the run lasts twice as
# long and logs "told to stop" twice.
fake 'echo 8 >&3; exec sleep 60'
: > "$work/runner.log"
PATH="$work/bin:$PATH" XVFB_EXEC_LOG="$work/runner.log" XVFB_EXEC_ABORT_DUMP=1 sh "$exec_script" 64x64x24 \
  sh -c 'trap "" ABRT; echo $$ > '"$work"'/child2; while :; do sleep 0.1; done' &
launcher=$!
sleep 1.5
started=$(date +%s)
kill -TERM "$launcher"
sleep 1
kill -TERM "$launcher"
wait "$launcher"
status=$?
elapsed=$(($(date +%s) - started))
told=$(grep -c "told to stop" "$work/runner.log")
sleep 1
[ "$status" = 143 ] && [ "$elapsed" -le 8 ] && [ "$told" = 1 ] && pass "a second stop during the cleanup does not restart it (status 143 in ${elapsed} s, one dump)" \
  || fail "second stop: status $status, ${elapsed} s, 'told to stop' logged $told time(s); expected 143, at most 8 s, once"
[ "$(alive_servers)" = 0 ] && ! kill -0 "$(cat "$work/child2")" 2>/dev/null && pass "and neither the server nor the command is left" || fail "something is left after the second stop"

# 8. A stop ends the descendants of the command too (its process group), not only the command.
fake 'echo 9 >&3; exec sleep 60'
rm -f "$work/grandchild"
PATH="$work/bin:$PATH" timeout --foreground 2 sh "$exec_script" 64x64x24 sh -c 'sleep 300 & echo $! > '"$work"'/grandchild; wait'
sleep 1
[ -s "$work/grandchild" ] && ! kill -0 "$(cat "$work/grandchild")" 2>/dev/null && pass "a stop ends a descendant of the command" || fail "a descendant of the command is left running"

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
out=$(timeout 60 sh "$exec_script" 64x64x24 "$python" -I "$work/connect.py" both 2>/dev/null) || true
[ "$out" = "with:True without:False" ] && pass "a client with the run's cookie connects and one without it is refused" || fail "authorisation: '$out'"

if [ "$failures" != 0 ]; then
  echo "test-xvfb-exec: $failures check(s) failed" >&2
  exit 1
fi
echo "test-xvfb-exec: ok"
