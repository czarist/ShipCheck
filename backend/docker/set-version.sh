#!/bin/sh
# `make version` (backend/Makefile): writes the root VERSION into the marker line of pom.xml, so the
# Maven version has all four parts (MAJOR.MINOR.PATCH.BUILD). Runs in a throwaway container with the
# one file mounted writable; it writes through the existing file, so the owner on the host is kept.
#
# SHIPCHECK_POM is only for the test of this script (tooling/SetVersionScriptTest); the container
# never sets it, so the default is the one mounted file.
set -eu

version="${1:-}"

reject() {
  printf "backend: SHIPCHECK_VERSION must have four numeric parts, got '%s'\n" "$version" >&2
  exit 2
}

# The whole value is judged here, with `case` (which sees newlines as characters; grep works line by
# line and would accept "1.2.3.4" followed by a newline and anything). Digits and dots only, no
# leading, trailing or doubled dot, and exactly three dots: four numeric parts.
case "$version" in
  "" | *[!0-9.]* | .* | *. | *..*) reject ;;
esac
dots=$(printf '%s' "$version" | tr -cd . | wc -c)
if [ "$dots" -ne 3 ]; then
  reject
fi

pom="${SHIPCHECK_POM:-/pom/pom.xml}"
tmp=$(mktemp)
sed -E "s#^( *<version>)[^<]*(</version> <!-- shipcheck:version -->)\$#\\1${version}\\2#" "$pom" > "$tmp"
if ! grep -q "^ *<version>${version}</version> <!-- shipcheck:version -->\$" "$tmp"; then
  echo "backend: the line marked 'shipcheck:version' was not found in pom.xml" >&2
  rm -f "$tmp"
  exit 1
fi
cat "$tmp" > "$pom"
rm -f "$tmp"
echo "backend: pom.xml version is now ${version}" >&2
