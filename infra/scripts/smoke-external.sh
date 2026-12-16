#!/bin/sh
# `make smoke-external` (task X2, stage 2): the real Electron app, headless, against the real backend of the
# integrated stack, in `external` mode (docs/desktop.md, desktop/README.md).
#
# What it does, in this order:
#   1. preconditions, each with a message that names the fix (exit 3): a valid environment with the session
#      token, the frontend production build, the desktop image, the stack running and healthy, the running
#      backend configured as docker-compose.external.yml does (origin app://shipcheck, Host name backend), the
#      network of the stack
#   2. runs the desktop service `desktop-external` through Docker Compose, not through `make -C desktop external`
#      (which reports every failure as exit status 2), in the network of the stack, as a one-off container with
#      a name of its own
#   3. `docker inspect` of that container (running, or already finished: it is kept until this script removes it) is
#      checked by `infra-smoke container`: user, read-only root, capabilities, no-new-privileges, no published
#      port, only the stack's network (exit 4 when not)
#   4. the output of the run is scanned for the secrets before it is shown (exit 5 when one is in it)
#   5. the stack is compared with how it was found (exit 6 when a container of it changed)
#
# The exit status is the one of the check when it failed: 0 ok, 20 to 30 as in desktop/README.md, printed with
# its key. It starts, stops and recreates nothing of the stack; the only container it removes is its own, by
# name. The session token is read by Compose from the environment file or the shell; it is never an argument,
# never written to a file and never printed. POSIX sh.
#
# Environment (set by `make smoke-external`, infra/external.mk):
#   SMOKE_EXTERNAL_STACK      the Compose command of the stack: project, environment file, stack files
#   SMOKE_EXTERNAL_PREFLIGHT  the command that validates the environment (token, ports)
#   SMOKE_EXTERNAL_ENV_FILE   the environment file Compose is given
# Optional:
#   SHIPCHECK_EXTERNAL_NETWORK  a network to join instead of the stack's `<project>_default` (it must exist and
#                               the backend must be attached to it); set it in the shell, not in .env
#   SMOKE_EXTERNAL_POLL         seconds between two looks at the starting container, default 1
#   SMOKE_EXTERNAL_TRIES        how many looks before giving up on its start, default 180
# The Compose project is the one of the stack command (`-p <name>`), so the run joins the project it checked.

set -u

stack=${SMOKE_EXTERNAL_STACK:-}
preflight=${SMOKE_EXTERNAL_PREFLIGHT:-}
env_file=${SMOKE_EXTERNAL_ENV_FILE:-}
poll=${SMOKE_EXTERNAL_POLL:-1}
tries_max=${SMOKE_EXTERNAL_TRIES:-180}
image=shipcheck-desktop-test
build_index=frontend/dist/shipcheck/browser/index.html
packaged_origin=app://shipcheck
dev_origin=http://localhost:4200
backend_host=backend
export COMPOSE_IGNORE_ORPHANS=true

if [ -z "$stack" ] || [ -z "$preflight" ] || [ -z "$env_file" ]; then
    echo "smoke-external: run this through make smoke-external (SMOKE_EXTERNAL_STACK, SMOKE_EXTERNAL_PREFLIGHT and SMOKE_EXTERNAL_ENV_FILE are not set)" >&2
    exit 64
fi

project=
previous=
for word in $stack; do
    [ "$previous" = -p ] && project=$word
    previous=$word
done
if [ -z "$project" ]; then
    echo "smoke-external: the stack command has no -p <project> (SMOKE_EXTERNAL_STACK is '$stack')" >&2
    exit 64
fi

refuse() { # $1 what is wrong, $2 how to fix it
    printf 'smoke-external: precondition failed: %s\n' "$1" >&2
    printf 'smoke-external: fix: %s\n' "$2" >&2
    exit 3
}

has_item() { # $1 a comma separated list, $2 an item
    case ",$1," in *",$2,"*) return 0 ;; esac
    return 1
}

# The code of desktop/README.md ("Exit codes") as a key, and what the container-level codes mean.
key_of() {
    case $1 in
        0) echo ok ;;
        1) echo "internal_error (or the build step of the container failed)" ;;
        2) echo "container_not_prepared (the image is out of step with package-lock.json: make desktop-image)" ;;
        20) echo config_invalid ;;
        21) echo electron_failed ;;
        22) echo backend_unreachable ;;
        23) echo backend_not_ready ;;
        24) echo backend_mismatch ;;
        25) echo token_rejected ;;
        26) echo host_refused ;;
        27) echo origin_refused ;;
        28) echo page_call_failed ;;
        29) echo page_call_missing ;;
        30) echo preflight_mismatch ;;
        64) echo "usage (the container was started with a wrong argument)" ;;
        *) echo "no_report (a shell, system or signal status: the check did not report)" ;;
    esac
}

# --- 1. preconditions ---------------------------------------------------------------------------------------

# The same validation `make up` starts with: the token is set and well formed, the ports are numbers.
$preflight || refuse "the environment is not valid (see above)" "make env (once), then make up smoke smoke-external EXTERNAL=1"

[ -f "$build_index" ] || refuse "the frontend production build is missing ($build_index)" "make frontend-build"

docker image inspect "$image" >/dev/null 2>&1 || refuse "the desktop image $image does not exist" "make desktop-image"

backend_id=$($stack ps -q backend 2>/dev/null | head -n 1)
[ -n "$backend_id" ] || refuse "the backend of project $project is not running" "make up EXTERNAL=1"
backend_state=$(docker inspect -f '{{.State.Status}} {{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}}' "$backend_id" 2>/dev/null)
[ "$backend_state" = "running healthy" ] || refuse "the backend is '$backend_state', not 'running healthy'" "make up EXTERNAL=1, or look at the logs of the backend"

# One variable of the container, by name; the other lines of the environment (the token) are never selected.
backend_env() {
    docker inspect -f '{{range .Config.Env}}{{println .}}{{end}}' "$backend_id" 2>/dev/null | sed -n "s/^$1=//p"
}
origins=$(backend_env SHIPCHECK_ALLOWED_ORIGINS)
hosts=$(backend_env SHIPCHECK_ALLOWED_HOSTS)
for wanted in "$dev_origin" "$packaged_origin"; do
    has_item "$origins" "$wanted" || refuse "the running backend does not allow the origin $wanted (SHIPCHECK_ALLOWED_ORIGINS is '$origins')" \
        "restart it with the override of docker-compose.external.yml: make up EXTERNAL=1"
done
has_item "$hosts" "$backend_host" || refuse "the running backend does not accept the Host name $backend_host (SHIPCHECK_ALLOWED_HOSTS is '$hosts')" \
    "restart it with the override of docker-compose.external.yml: make up EXTERNAL=1"

if [ -n "${SHIPCHECK_EXTERNAL_NETWORK:-}" ]; then
    network=$SHIPCHECK_EXTERNAL_NETWORK
else
    found=$(docker network ls --filter "label=com.docker.compose.project=$project" --filter "label=com.docker.compose.network=default" --format '{{.Name}}' 2>/dev/null | tr -d '\r')
    [ "$(printf '%s\n' "$found" | grep -c .)" -eq 1 ] \
        || refuse "no single default network of project $project was found (got '$found')" "make up EXTERNAL=1, or set SHIPCHECK_EXTERNAL_NETWORK in the shell"
    network=$found
fi
docker network inspect "$network" >/dev/null 2>&1 || refuse "the Docker network $network does not exist" "make up EXTERNAL=1, or set SHIPCHECK_EXTERNAL_NETWORK in the shell"
docker inspect -f '{{range $name, $net := .NetworkSettings.Networks}}{{println $name}}{{end}}' "$backend_id" 2>/dev/null | tr -d '\r' | grep -qx "$network" \
    || refuse "the backend is not attached to the network $network" "make up EXTERNAL=1, or set SHIPCHECK_EXTERNAL_NETWORK in the shell"

echo "smoke-external: preconditions ok: backend healthy, origins and Host name as docker-compose.external.yml sets them, network $network"

# --- 2. the run ---------------------------------------------------------------------------------------------

snapshot() { # one line per container of the stack: id, state, start time; a restart or a replacement changes it
    for id in $($stack ps -q postgres backend frontend-dev 2>/dev/null); do
        docker inspect -f '{{.Id}} {{.State.Status}} {{.State.StartedAt}}' "$id" 2>/dev/null
    done | sort
}

# A name no other run shares: the process id and the time, so a leftover container of an older run (or of another
# invocation) is never the one removed here.
name="shipcheck-desktop-external-smoke-$$-$(date +%s)"
umask 077 # the scratch folder and the files in it (the output of the run before it is scanned) are for this user only
scratch=$(mktemp -d "${TMPDIR:-/tmp}/shipcheck-smoke-external.XXXXXX") || refuse "no scratch folder could be made" "check TMPDIR"
pid=
launched=
cleanup() {
    [ -n "$pid" ] && kill "$pid" 2>/dev/null
    # Only the container this invocation launched, by the name it gave it; before the launch there is nothing to remove.
    [ -n "$launched" ] && docker rm -f "$name" >/dev/null 2>&1
    rm -rf "$scratch"
}
trap cleanup EXIT
trap 'exit 130' INT TERM

before=$(snapshot)

# The token comes from the environment file (or the shell) through Compose's interpolation; `--project-directory
# desktop` makes the relative binds of the desktop files resolve as `make -C desktop external` does.
desktop="docker compose -p $project --env-file $env_file --project-directory desktop -f desktop/docker-compose.yml -f desktop/docker-compose.external.yml"
SHIPCHECK_EXTERNAL_NETWORK=$network $desktop run -T --no-deps --quiet-pull --quiet-build --name "$name" desktop-external >"$scratch/run.log" 2>&1 &
pid=$!
launched=1

# --- 3. the flags of the running container -----------------------------------------------------------------

# The one-off container is started without --rm and stays until the cleanup removes it by name, so a run that is
# over before the first look (a runner is fast: the whole check can take under a second) is still there to be
# inspected: the flags are those it was started with, whatever its state. The first look that finds it running or
# already finished (`docker inspect` keeps the configuration of an exited container) is the one that is checked.
tries=0
state=
while [ "$tries" -lt "$tries_max" ]; do
    state=$(docker inspect -f '{{.State.Status}}' "$name" 2>/dev/null)
    case $state in running | exited | dead) break ;; esac
    kill -0 "$pid" 2>/dev/null || break
    tries=$((tries + 1))
    sleep "$poll"
done
if [ "$state" != running ]; then  # the job may have ended between the last look and the check above
    state=$(docker inspect -f '{{.State.Status}}' "$name" 2>/dev/null)
fi

flags_rc=0
case $state in
    running | exited | dead)
        docker inspect "$name" | $stack run --rm -T -e SMOKE_EXTERNAL_NETWORK="$network" infra-smoke container >"$scratch/flags.txt" 2>&1
        flags_rc=$?
        ;;
    *)
        echo "smoke-external: container.started FAIL: no container named $name was started (state '${state:-none}'); its flags could not be checked" >"$scratch/flags.txt"
        flags_rc=1
        ;;
esac

wait "$pid"
rc=$?
pid=

# --- 4. the output ------------------------------------------------------------------------------------------

$stack run --rm -T infra-smoke output <"$scratch/run.log" >"$scratch/scan.txt" 2>&1
scan_rc=$?

if [ "$scan_rc" -eq 0 ]; then
    cat "$scratch/run.log"
else
    echo "smoke-external: the output of the run is withheld because the scan for secrets did not pass:"
fi
cat "$scratch/flags.txt" "$scratch/scan.txt"

# --- 5. the stack as it was found ---------------------------------------------------------------------------

after=$(snapshot)
stack_rc=0
if [ "$before" = "$after" ]; then
    echo "ok   stack.unchanged: the containers of the stack are the ones found, none started, stopped or recreated"
else
    echo "FAIL stack.unchanged: a container of the stack changed during the run"
    stack_rc=1
fi

key=$(key_of "$rc")
if [ "$rc" -eq 0 ]; then
    echo "smoke-external: the Electron external check exited 0 ($key)"
else
    echo "smoke-external: the Electron external check exited $rc ($key)" >&2
fi

if [ "$rc" -ne 0 ]; then exit "$rc"; fi
if [ "$flags_rc" -ne 0 ]; then
    echo "smoke-external: the container does not run with the flags it promises (exit 4)" >&2
    exit 4
fi
if [ "$scan_rc" -ne 0 ]; then
    echo "smoke-external: the output of the run held a secret or none was read (exit 5)" >&2
    exit 5
fi
if [ "$stack_rc" -ne 0 ]; then
    echo "smoke-external: the stack was changed by the run (exit 6)" >&2
    exit 6
fi
exit 0
