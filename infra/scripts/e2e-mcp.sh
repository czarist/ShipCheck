#!/bin/sh
# `make e2e-mcp` and `make e2e-mcp-down` (task X9): a TEST-ONLY way to drive the real screens through the official Playwright MCP
# server (infra/e2e/docker-compose.mcp.yml, infra/e2e/mcp.json).
#
#   up    checks what the stack must have (exit 3 names the fix), then starts ONLY the service `e2e-app` (Xvfb and the real Electron app
#         with Chromium remote debugging inside the container, nothing published) and waits until it is healthy. The MCP server is
#         started by the MCP client, per session, as `docker compose run --rm -i -T e2e-mcp` (see infra/e2e/mcp.json).
#   down  stops and removes only the containers of that Compose file (e2e-app and any e2e-mcp left behind); the stack is not touched.
#
# Environment (set by `make`, infra/e2e.mk): E2E_STACK (Compose command of the stack), E2E_PREFLIGHT (validates the environment),
# E2E_MCP_COMPOSE (Compose command of docker-compose.mcp.yml). The token is read by Compose from the environment file; it is never an
# argument and never printed. POSIX sh.

set -u

mode=${1:-}
stack=${E2E_STACK:-}
preflight=${E2E_PREFLIGHT:-}
compose=${E2E_MCP_COMPOSE:-}
reports=infra/reports/e2e-mcp
image_base=shipcheck-desktop-test
image_e2e=shipcheck-infra-e2e:playwright-1
image_mcp=shipcheck-infra-e2e-mcp:playwright-mcp-0.0.87
packaged_origin=app://shipcheck
dev_origin=http://localhost:4200
backend_host=backend
export COMPOSE_IGNORE_ORPHANS=true

if [ -z "$compose" ] || { [ "$mode" = up ] && { [ -z "$stack" ] || [ -z "$preflight" ]; }; } || { [ "$mode" != up ] && [ "$mode" != down ]; }; then
    echo "e2e-mcp: run this through make e2e-mcp or make e2e-mcp-down" >&2
    exit 64
fi

if [ "$mode" = down ]; then
    $compose down --timeout 10
    exit $?
fi

refuse() { # $1 what is wrong, $2 how to fix it
    printf 'e2e-mcp: precondition failed: %s\n' "$1" >&2
    printf 'e2e-mcp: fix: %s\n' "$2" >&2
    exit 3
}

has_item() { # $1 a comma separated list, $2 an item
    case ",$1," in *",$2,"*) return 0 ;; esac
    return 1
}

project=
previous=
for word in $stack; do
    [ "$previous" = -p ] && project=$word
    previous=$word
done
[ -n "$project" ] || { echo "e2e-mcp: the stack command has no -p <project>" >&2; exit 64; }

$preflight || refuse "the environment is not valid (see above)" "make env (once), then make up FRONTEND=0 EXTERNAL=1 E2E_DB=1, make samples, make e2e-mcp FRONTEND=0 EXTERNAL=1 E2E_DB=1"
[ -f frontend/dist/shipcheck/browser/index.html ] || refuse "the frontend production build is missing" "make frontend-build"
docker image inspect "$image_base" >/dev/null 2>&1 || refuse "the desktop image $image_base does not exist" "make desktop-image"
docker image inspect "$image_e2e" >/dev/null 2>&1 || refuse "the image $image_e2e does not exist" "make e2e-image"
docker image inspect "$image_mcp" >/dev/null 2>&1 || refuse "the image $image_mcp does not exist" "make e2e-mcp-image"

backend_id=$($stack ps -q backend 2>/dev/null | head -n 1)
[ -n "$backend_id" ] || refuse "the backend of project $project is not running" "make up FRONTEND=0 EXTERNAL=1 E2E_DB=1"
backend_state=$(docker inspect -f '{{.State.Status}} {{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}}' "$backend_id" 2>/dev/null)
[ "$backend_state" = "running healthy" ] || refuse "the backend is '$backend_state', not 'running healthy'" "make up FRONTEND=0 EXTERNAL=1 E2E_DB=1, or look at the logs of the backend"

backend_env() { # one variable of the container by name; the other lines of the environment (the token) are never selected
    docker inspect -f '{{range .Config.Env}}{{println .}}{{end}}' "$backend_id" 2>/dev/null | sed -n "s/^$1=//p"
}
origins=$(backend_env SHIPCHECK_ALLOWED_ORIGINS)
hosts=$(backend_env SHIPCHECK_ALLOWED_HOSTS)
has_item "$origins" "$packaged_origin" || refuse "the running backend does not allow the origin $packaged_origin (SHIPCHECK_ALLOWED_ORIGINS is '$origins')" "make up EXTERNAL=1"
has_item "$hosts" "$backend_host" || refuse "the running backend does not accept the Host name $backend_host (SHIPCHECK_ALLOWED_HOSTS is '$hosts')" "make up EXTERNAL=1"
: "$dev_origin"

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
docker inspect -f '{{range .Mounts}}{{if eq .Destination "/samples"}}{{.Name}}{{end}}{{end}}' "$backend_id" 2>/dev/null | tr -d '\r' | grep -qx "$samples" \
    || refuse "the backend does not mount the samples volume $samples at /samples" "make samples, then make up EXTERNAL=1"

echo "e2e-mcp: preconditions ok: backend healthy, network $network, samples volume $samples"

mkdir -p "$reports" || refuse "$reports cannot be made" "check the permissions of infra/reports"
chmod a+rwx "$reports" 2>/dev/null # the MCP client may run the stdio container as another user than this one
E2E_UID=${E2E_UID:-$(id -u 2>/dev/null || echo 1000)}
E2E_GID=${E2E_GID:-$(id -g 2>/dev/null || echo 1000)}
export E2E_UID E2E_GID SHIPCHECK_EXTERNAL_NETWORK=$network E2E_SAMPLES_VOLUME=$samples

if ! $compose up -d --no-deps --quiet-pull --wait --wait-timeout 180 e2e-app; then
    echo "e2e-mcp: the app did not become healthy; its log:" >&2
    $compose logs --no-color --tail 40 e2e-app >&2
    exit 1
fi

echo "e2e-mcp: the app is up with remote debugging inside its container (never published)."
echo "e2e-mcp: live view (view only): http://127.0.0.1:6080/"
echo "e2e-mcp: use it with:  claude --mcp-config infra/e2e/mcp.json"
echo "e2e-mcp: scenario:     infra/e2e/scenarios/full-flow.md"
echo "e2e-mcp: reports in:   $reports"
echo "e2e-mcp: stop with:    make e2e-mcp-down"
