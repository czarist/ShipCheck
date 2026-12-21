#!/bin/sh
# E11 regression check ("a service that uses a locally built image must say how to build it"). On a cold machine
# (the v0.7.0.0 release runner) `docker compose run` of a service with `image: shipcheck-*` and no `build:` failed
# with "pull access denied": only another service built that image. Reads the normalized `docker compose config`
# on stdin; prints the offenders and exits 1, or exits 0 when every shipcheck-* image has a build source.
awk '
function flush() { if (svc != "" && img ~ /^shipcheck-/ && !built) { print "exporters: service " svc " uses the locally built image " img " but has no build section"; bad = 1 } }
/^services:/ { insvc = 1; next }
/^[a-z]/ { insvc = 0 }
insvc && /^  [A-Za-z0-9_.-]+:[ ]*$/ { flush(); svc = $1; sub(/:$/, "", svc); img = ""; built = 0; n++; next }
insvc && /^    build:/ { built = 1 }
insvc && /^    image:/ { img = $2 }
END { flush(); if (n == 0) { print "exporters: no service found in the compose configuration"; exit 1 } exit bad }
'
