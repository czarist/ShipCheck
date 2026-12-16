#!/bin/sh
# `make e2e` (task X8): the real Electron app, headless, drives every screen against the real backend of the integrated stack
# (infra/e2e/tests, infra/e2e/run.sh in the container `infra-e2e`).
#
# What it does, in this order:
#   1. preconditions, each with a message that names the fix (exit 3): a valid environment with the session token, the frontend
#      production build, the desktop image, the stack running and healthy with the override of docker-compose.external.yml (origin
#      app://shipcheck, Host name backend), the network of the stack, the samples volume with its index
#   2. runs the service `infra-e2e` through Docker Compose, in the network of the stack, as a one-off container with a name of its own;
#      its output is shown as it comes and kept
#   3. scans that output for the secrets (exit 5 when one is in it), and compares the stack with how it was found (exit 6 when a
#      container of it changed)
#
# The exit status is the one of the tests (0 only when every step passed) or one of 3 (precondition), 5, 6. It starts, stops and
# recreates nothing of the stack; the only container it removes is its own, by name. The session token is read by Compose from the
# environment file or the shell; it is never an argument, never written to a file and never printed. POSIX sh.
#
# Environment (set by `make e2e`, infra/e2e.mk):
#   E2E_STACK      the Compose command of the stack: project, environment file, stack files
#   E2E_PREFLIGHT  the command that validates the environment (token, ports)
#   E2E_COMPOSE    the Compose command of infra/e2e/docker-compose.yml
# Optional (set in the shell): E2E_SLOWMO (ms after each step; make e2e sets 1000), E2E_VIDEO (0: no video),
#   SHIPCHECK_EXTERNAL_NETWORK (another network to join), E2E_SAMPLES_VOLUME (another samples volume).

set -u

stack=${E2E_STACK:-}
preflight=${E2E_PREFLIGHT:-}
compose=${E2E_COMPOSE:-}
reports=infra/reports/e2e
image_base=shipcheck-desktop-test
packaged_origin=app://shipcheck
dev_origin=http://localhost:4200
backend_host=backend
export COMPOSE_IGNORE_ORPHANS=true

if [ -z "$stack" ] || [ -z "$preflight" ] || [ -z "$compose" ]; then
    echo "e2e: run this through make e2e (E2E_STACK, E2E_PREFLIGHT and E2E_COMPOSE are not set)" >&2
    exit 64
fi

project=
previous=
for word in $stack; do
    [ "$previous" = -p ] && project=$word
    previous=$word
done
[ -n "$project" ] || { echo "e2e: the stack command has no -p <project>" >&2; exit 64; }

refuse() { # $1 what is wrong, $2 how to fix it
    printf 'e2e: precondition failed: %s\n' "$1" >&2
    printf 'e2e: fix: %s\n' "$2" >&2
    exit 3
}

has_item() { # $1 a comma separated list, $2 an item
    case ",$1," in *",$2,"*) return 0 ;; esac
    return 1
}

# --- 1. preconditions ---------------------------------------------------------------------------------------

$preflight || refuse "the environment is not valid (see above)" "make env (once), then make up EXTERNAL=1, make samples, make e2e"
[ -f frontend/dist/shipcheck/browser/index.html ] || refuse "the frontend production build is missing" "make frontend-build"
docker image inspect "$image_base" >/dev/null 2>&1 || refuse "the desktop image $image_base does not exist" "make desktop-image"

backend_id=$($stack ps -q backend 2>/dev/null | head -n 1)
[ -n "$backend_id" ] || refuse "the backend of project $project is not running" "make up EXTERNAL=1"
backend_state=$(docker inspect -f '{{.State.Status}} {{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}}' "$backend_id" 2>/dev/null)
[ "$backend_state" = "running healthy" ] || refuse "the backend is '$backend_state', not 'running healthy'" "make up EXTERNAL=1, or look at the logs of the backend"

backend_env() { # one variable of the container by name; the other lines of the environment (the token) are never selected
    docker inspect -f '{{range .Config.Env}}{{println .}}{{end}}' "$backend_id" 2>/dev/null | sed -n "s/^$1=//p"
}
origins=$(backend_env SHIPCHECK_ALLOWED_ORIGINS)
hosts=$(backend_env SHIPCHECK_ALLOWED_HOSTS)
for wanted in "$dev_origin" "$packaged_origin"; do
    has_item "$origins" "$wanted" || refuse "the running backend does not allow the origin $wanted (SHIPCHECK_ALLOWED_ORIGINS is '$origins')" "make up EXTERNAL=1"
done
has_item "$hosts" "$backend_host" || refuse "the running backend does not accept the Host name $backend_host (SHIPCHECK_ALLOWED_HOSTS is '$hosts')" "make up EXTERNAL=1"

if [ -n "${SHIPCHECK_EXTERNAL_NETWORK:-}" ]; then
    network=$SHIPCHECK_EXTERNAL_NETWORK
else
    found=$(docker network ls --filter "label=com.docker.compose.project=$project" --filter "label=com.docker.compose.network=default" --format '{{.Name}}' 2>/dev/null | tr -d '\r')
    [ "$(printf '%s\n' "$found" | grep -c .)" -eq 1 ] || refuse "no single default network of project $project was found (got '$found')" "make up EXTERNAL=1"
    network=$found
fi
docker inspect -f '{{range $name, $net := .NetworkSettings.Networks}}{{println $name}}{{end}}' "$backend_id" 2>/dev/null | tr -d '\r' | grep -qx "$network" \
    || refuse "the backend is not attached to the network $network" "make up EXTERNAL=1"

if [ -n "${E2E_SAMPLES_VOLUME:-}" ]; then
    samples=$E2E_SAMPLES_VOLUME
else
    samples=$(docker volume ls -q --filter "label=com.docker.compose.project=$project" --filter "label=com.docker.compose.volume=samples" 2>/dev/null | tr -d '\r')
    [ "$(printf '%s\n' "$samples" | grep -c .)" -eq 1 ] || refuse "no single samples volume of project $project was found (got '$samples')" "make samples"
fi
# The backend must have it mounted, or the paths of the run mean nothing to it.
docker inspect -f '{{range .Mounts}}{{if eq .Destination "/samples"}}{{.Name}}{{end}}{{end}}' "$backend_id" 2>/dev/null | tr -d '\r' | grep -qx "$samples" \
    || refuse "the backend does not mount the samples volume $samples at /samples" "make samples, then make up EXTERNAL=1"

echo "e2e: preconditions ok: backend healthy, origins and Host name as docker-compose.external.yml sets them, network $network, samples volume $samples"

# --- 2. the run ---------------------------------------------------------------------------------------------

snapshot() { # one line per container of the stack: id, state, start time; a restart or a replacement changes it
    for id in $($stack ps -q postgres postgres-e2e backend frontend-dev 2>/dev/null); do
        docker inspect -f '{{.Id}} {{.State.Status}} {{.State.StartedAt}}' "$id" 2>/dev/null
    done | sort
}

mkdir -p "$reports" || refuse "$reports cannot be made" "check the permissions of infra/reports"
# Only what this run writes: the screenshots, the video and the report of an earlier run.
rm -f "$reports"/*.png "$reports"/*.webm "$reports"/*.json 2>/dev/null

name="shipcheck-infra-e2e-$$-$(date +%s)"
umask 077
scratch=$(mktemp -d "${TMPDIR:-/tmp}/shipcheck-e2e.XXXXXX") || refuse "no scratch folder could be made" "check TMPDIR"
launched=
cleanup() {
    [ -n "$launched" ] && docker rm -f "$name" >/dev/null 2>&1
    rm -rf "$scratch"
}
trap cleanup EXIT
trap 'exit 130' INT TERM

before=$(snapshot)
E2E_UID=${E2E_UID:-$(id -u 2>/dev/null || echo 1000)}
E2E_GID=${E2E_GID:-$(id -g 2>/dev/null || echo 1000)}
export E2E_UID E2E_GID
launched=1
SHIPCHECK_EXTERNAL_NETWORK=$network E2E_SAMPLES_VOLUME=$samples $compose run -T --no-deps --quiet-pull --name "$name" infra-e2e 2>&1 | tee "$scratch/run.log"
rc=$(docker inspect -f '{{.State.ExitCode}}' "$name" 2>/dev/null || echo 1)
[ -n "$rc" ] || rc=1

# --- 3. the output and the stack as it was found --------------------------------------------------------------

$stack run --rm -T infra-smoke output <"$scratch/run.log" >"$scratch/scan.txt" 2>&1
scan_rc=$?
cat "$scratch/scan.txt"

after=$(snapshot)
stack_rc=0
if [ "$before" = "$after" ]; then
    echo "ok   stack.unchanged: the containers of the stack are the ones found, none started, stopped or recreated"
else
    echo "FAIL stack.unchanged: a container of the stack changed during the run"
    stack_rc=1
fi

if [ -d "$reports" ]; then
    echo "e2e: reports in $reports:"
    ls -1 "$reports" | sed 's/^/  /'
fi

if [ "$rc" -ne 0 ]; then
    echo "e2e: the tests exited $rc" >&2
    exit "$rc"
fi
if [ "$scan_rc" -ne 0 ]; then
    echo "e2e: the output of the run held a secret or none was read (exit 5)" >&2
    exit 5
fi
if [ "$stack_rc" -ne 0 ]; then
    echo "e2e: the stack was changed by the run (exit 6)" >&2
    exit 6
fi
echo "e2e: ok"
exit 0
