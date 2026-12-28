#!/bin/sh
# xvfb-exec.sh <WIDTHxHEIGHTxDEPTH> <command> [arguments...]  (E42)
# Runs a command on its own Xvfb display and returns the command's exit status. It replaces `xvfb-run -a`, which hung once on GitHub
# (run 51834110827: the engine printed nothing for the whole 100 s). `xvfb-run` starts Xvfb with SIGUSR1 ignored, so that Xvfb signals
# the script when it is ready, and then `wait`s for that signal; a signal that arrives before the `wait` starts is lost and the wait
# lasts for ever (the shell's `wait` returns early only for a trapped signal that arrives while it waits). Here readiness is read from
# `-displayfd`, a file the server writes the display number to: a number written early is still there when it is read, and the wait for
# it is bounded and retried with a fresh server.
#   XVFB_EXEC_TRIES       servers tried before giving up (default 3)
#   XVFB_EXEC_TICKS       0.2 s polls per try (default 150, 30 s)
#   XVFB_EXEC_LOG         a file that gets one line per phase (server up on :N, command started and ended), so a timeout names the phase
#   XVFB_EXEC_SIGNAL_LOG  test only, off by default: a file that gets one line per `kill` this script runs ("kill <arguments>"), so a test sees where each
#                         signal goes
#   XVFB_EXEC_ABORT_DUMP  when set and the script is told to stop (a `timeout` around it), the command first gets SIGABRT, which
#                         the engine's faulthandler (PYTHONFAULTHANDLER=1) answers with the stack of every thread, then SIGKILL. Run it
#                         under `timeout --foreground`: plain `timeout` also signals the whole process group, and the command would
#                         die of the SIGTERM before it saw the SIGABRT
# Like xvfb-run, the display has an X11 authorisation cookie of its own (`-auth`, a random MIT-MAGIC-COOKIE-1 in a file of the run's
# private folder, handed to the command as XAUTHORITY and never printed): a process that cannot read the file is refused. The number
# of the display is known only after the start, so the server's file is written first with a placeholder entry (the server reads the
# cookie and ignores the display number of an entry) and the entry for the real number is added once it is known, for the clients.
# The command is started in a session and process group of its own (`setsid`), so a stop ends its descendants too (SIGTERM, then
# SIGKILL to the group). Descendants that leave the group themselves, and any left after the command has ended on its own, are
# stopped only by the end of the container.
# Status 125: no server came up. A stop request (TERM, INT, HUP) ends with 143.
set -u

screen=${1:?usage: xvfb-exec.sh WIDTHxHEIGHTxDEPTH command [arguments...]}
shift
[ "$#" -gt 0 ] || { echo "xvfb-exec: no command" >&2; exit 2; }

dir=$(mktemp -d)
server=0
child=0
log() {
  [ -z "${XVFB_EXEC_LOG:-}" ] || echo "xvfb-exec: $*" >> "$XVFB_EXEC_LOG"
}
# XVFB_EXEC_SIGNAL_LOG (test hook, off by default): a file that gets one line per `kill` this script runs ("kill <arguments>"), so a
# test can see where each signal goes (dash's `kill` is a builtin, which a wrapper on the PATH never sees). The call is unchanged.
if [ -n "${XVFB_EXEC_SIGNAL_LOG:-}" ]; then
  kill() {
    echo "kill $*" >> "$XVFB_EXEC_SIGNAL_LOG"
    command kill "$@"
  }
fi

stop_pid() {
  [ "$1" != 0 ] || return 0
  kill "$1" 2>/dev/null || return 0
  count=0
  while kill -0 "$1" 2>/dev/null && [ "$count" -lt 25 ]; do
    sleep 0.2
    count=$((count + 1))
  done
  kill -KILL "$1" 2>/dev/null || true
  wait "$1" 2>/dev/null || true
}

# stop_group <leader> [reaped]: ends the command started with `setsid`, every wait bounded (5 s after SIGTERM, then SIGKILL, then a
# reap that cannot block because the process is killed). The leader's pid is the group's id once `setsid` has run; a stop that
# arrives before that (between the fork and the `setsid` call) finds no group, so each signal goes to the group and to the pid.
# Recycled ids: while the leader is not reaped (`wait` has not returned for it) its pid cannot be given to another process, and a
# group id in use cannot be given to a new process either, so every signal above lands on our own. Once `wait` has reaped the leader
# (`reaped` given) the pid is never signalled again and only the group is, which exists only while a descendant lives; `child` and
# `server` are set to 0 after they are stopped, so the EXIT trap's second cleanup signals nothing.
stop_group() {
  [ "$1" != 0 ] || return 0
  kill -s TERM -- "-$1" 2> /dev/null || true
  [ -n "${2:-}" ] || kill -s TERM "$1" 2> /dev/null || true
  count=0
  while { kill -s 0 -- "-$1" 2> /dev/null || { [ -z "${2:-}" ] && kill -s 0 "$1" 2> /dev/null; }; } && [ "$count" -lt 25 ]; do
    sleep 0.2
    count=$((count + 1))
  done
  kill -s KILL -- "-$1" 2> /dev/null || true
  if [ -z "${2:-}" ]; then
    kill -s KILL "$1" 2> /dev/null || true
    wait "$1" 2> /dev/null || true
  fi
}

reaped=
cleanup() {
  if [ "$child" != 0 ]; then
    if [ -n "${XVFB_EXEC_ABORT_DUMP:-}" ] && [ -z "$reaped" ] && kill -0 "$child" 2>/dev/null; then
      log "told to stop: the command gets SIGABRT for a stack dump"
      kill -ABRT "$child" 2>/dev/null || true
      sleep 3
    fi
    stop_group "$child" "$reaped"
    child=0
  fi
  stop_pid "$server"
  server=0
  rm -rf "$dir"
}
# A stop request that arrives between starting the server and recording its pid would find no pid to stop and leave the server
# running: while `launching` is set the request is only noted, and acted on right after the pid is recorded.
launching=0
pending=0
stopping=0
on_stop() {
  if [ "$launching" = 1 ]; then
    pending=1
    return 0
  fi
  # a second request during the cleanup (the dump waits 3 s) must not start it over
  if [ "$stopping" != 0 ]; then
    log "stop ignored: cleanup already running"
    return 0
  fi
  stopping=1
  cleanup
  exit 143
}
trap on_stop TERM INT HUP
trap cleanup EXIT

cookie=$(mcookie 2> /dev/null) || cookie=
[ -n "$cookie" ] || cookie=$(od -An -tx1 -N16 /dev/urandom | tr -d ' \n')
auth=$dir/Xauthority
# add_cookie <display>: one entry of the run's file; the cookie goes in through stdin, never through an argument or the output
add_cookie() {
  xauth -f "$auth" source - > /dev/null 2>&1 << XAUTH_END
add $1 . $cookie
XAUTH_END
}
add_cookie :0 || { echo "xvfb-exec: the authorisation file could not be written" >&2; exit 125; }

tries=0
display=
while [ "$tries" -lt "${XVFB_EXEC_TRIES:-3}" ] && [ -z "$display" ]; do
  tries=$((tries + 1))
  : > "$dir/display"
  launching=1
  Xvfb -displayfd 3 -nolisten tcp -auth "$auth" -screen 0 "$screen" 3> "$dir/display" > "$dir/xvfb.log" 2>&1 &
  server=$!
  launching=0
  if [ "$pending" = 1 ]; then
    stopping=1
    cleanup
    exit 143
  fi
  ticks=0
  while [ "$ticks" -lt "${XVFB_EXEC_TICKS:-150}" ]; do
    number=
    # `read` succeeds only for a complete line: the server writes the number and a line feed in one write
    if IFS= read -r number < "$dir/display" && [ -n "$number" ]; then
      case $number in
        *[!0-9]*) number= ;;
        *) display=:$number ;;
      esac
      break
    fi
    kill -0 "$server" 2>/dev/null || break
    sleep 0.2
    ticks=$((ticks + 1))
  done
  if [ -z "$display" ]; then
    log "try $tries: no display after $ticks polls"
    echo "xvfb-exec: the server did not come up (try $tries):" >&2
    tail -n 10 "$dir/xvfb.log" >&2
    stop_pid "$server"
    server=0
  fi
done
if [ -z "$display" ]; then
  echo "xvfb-exec: no server after $tries tries" >&2
  exit 125
fi
add_cookie "$display" || { echo "xvfb-exec: the authorisation file could not be written" >&2; exit 125; }
log "server up on $display (try $tries)"

# The command runs as a background job (stdin /dev/null, SIGINT and SIGQUIT ignored), where xvfb-run ran it in the foreground.
# Started the way the server is: a stop request between the fork and `child=$!` is only noted, then acted on with the pid known.
launching=1
DISPLAY=$display XAUTHORITY=$auth setsid "$@" 3>&- &
child=$!
launching=0
if [ "$pending" = 1 ]; then
  stopping=1
  cleanup
  exit 143
fi
log "command started: $1"
status=0
wait "$child" || status=$?
reaped=1
log "command ended with status $status"
stop_group "$child" reaped
child=0
exit "$status"
