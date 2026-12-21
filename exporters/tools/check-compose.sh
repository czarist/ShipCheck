#!/bin/sh
# Reads the normalized `docker compose config` on stdin (exporters/Makefile target check-compose).
#   no argument  E11 regression check ("a service that uses a locally built image must say how to build it"). On a
#                cold machine (the v0.7.0.0 release runner) `docker compose run` of a service with `image: shipcheck-*`
#                and no `build:` failed with "pull access denied": only another service built that image. Prints the
#                offenders and exits 1, or exits 0 when every shipcheck-* image has a build source.
#   hardening    E13: every service runs with `network_mode: none`, `read_only: true`, `cap_drop: [ALL]` and
#                `no-new-privileges:true`. Prints each missing property and exits 1.
if [ "${1:-}" = "hardening" ]; then
awk '
function flush(   p) {
  if (svc == "") return
  if (net != "none") { print "exporters: service " svc " does not run with network_mode none"; bad = 1 }
  if (!ro) { print "exporters: service " svc " does not run with a read-only root file system"; bad = 1 }
  if (!capall) { print "exporters: service " svc " does not drop every capability (cap_drop ALL)"; bad = 1 }
  if (!nnp) { print "exporters: service " svc " does not set no-new-privileges"; bad = 1 }
}
/^services:/ { insvc = 1; next }
/^[a-z]/ { insvc = 0 }
insvc && /^  [A-Za-z0-9_.-]+:[ ]*$/ { flush(); svc = $1; sub(/:$/, "", svc); net = ""; ro = 0; capall = 0; nnp = 0; sect = ""; n++; next }
insvc && /^    [a-z_]+:/ { sect = $1; sub(/:$/, "", sect) }
insvc && /^    network_mode:/ { net = $2 }
insvc && /^    read_only:[ ]+true/ { ro = 1 }
insvc && sect == "cap_drop" && /^      - ALL[ ]*$/ { capall = 1 }
insvc && sect == "security_opt" && /^      - no-new-privileges:true[ ]*$/ { nnp = 1 }
END { flush(); if (n == 0) { print "exporters: no service found in the compose configuration"; exit 1 } exit bad }
'
exit $?
fi
awk '
function flush() { if (svc != "" && img ~ /^shipcheck-/ && !built) { print "exporters: service " svc " uses the locally built image " img " but has no build section"; bad = 1 } }
/^services:/ { insvc = 1; next }
/^[a-z]/ { insvc = 0 }
insvc && /^  [A-Za-z0-9_.-]+:[ ]*$/ { flush(); svc = $1; sub(/:$/, "", svc); img = ""; built = 0; n++; next }
insvc && /^    build:/ { built = 1 }
insvc && /^    image:/ { img = $2 }
END { flush(); if (n == 0) { print "exporters: no service found in the compose configuration"; exit 1 } exit bad }
'
