#!/bin/sh
# E34: every `curl` invocation in a Dockerfile under the given root (default: the exporters folder) must carry
# `--retry`. The Unreal image downloaded doctest without it and a transient HTTP 503 failed CI twice.
#   check-curl-retry.sh [root]   scan; prints each offender, exits 1 if any
#   check-curl-retry.sh selftest plants seven Dockerfiles and requires each verdict (red and green); exits 1 on a wrong one
# Backslash continuations are joined, comment lines skipped, each logical line is split at ; && || | into commands,
# and a command whose first word (after RUN) is `curl` needs `--retry` in its own text. A package list such as
# `apt-get install ... curl unzip` starts with another word and is not a curl invocation.

scan() {
  list="$(mktemp)"
  find "$1" -type f -name 'Dockerfile*' | sort > "$list"
  bad=0
  while IFS= read -r f; do
    out="$(awk '
      /^[ \t]*#/ { next }
      { line = $0
        while (line ~ /\\[ \t]*$/ && (getline nxt) > 0) { sub(/\\[ \t]*$/, " ", line); line = line nxt }
        gsub(/&&|\|\||[;|]/, "\001", line)
        n = split(line, seg, "\001")
        for (i = 1; i <= n; i++) {
          s = seg[i]; sub(/^[ \t]+/, "", s); sub(/^RUN[ \t]+/, "", s)
          if (s ~ /^curl([ \t]|$)/ && s !~ /--retry/) print FILENAME ": curl without --retry: " substr(s, 1, 100)
        }
      }' "$f")"
    if [ -n "$out" ]; then printf '%s\n' "$out"; bad=1; fi
  done < "$list"
  rm -f "$list"
  return $bad
}

if [ "${1:-}" = "selftest" ]; then
  tmp="$(mktemp -d)"; fails=0
  # name|expected (red = scan fails, green = scan passes)|Dockerfile body
  try() {
    printf 'FROM x\n%b\n' "$3" > "$tmp/Dockerfile"
    if scan "$tmp" > /dev/null; then got=green; else got=red; fi
    if [ "$got" != "$2" ]; then echo "exporters: check-curl-retry selftest '$1': expected $2, got $got"; fails=1; fi
  }
  try "bare curl"                red   'RUN curl -fsSL -o x url'
  try "continuation lines"       red   'RUN set -eu; \\\n    curl -fsSL -o x \\\n      "url"'
  try "with retry"               green 'RUN curl -fsSL --retry 3 -o x url'
  try "commented out"            green '# RUN curl -fsSL -o x url'
  try "apt package list"         green 'RUN apt-get install -y --no-install-recommends ca-certificates curl unzip'
  try "url before options"       red   'RUN curl url -o x'
  try "two chained, one retry"   red   'RUN curl -fsSL --retry 3 -o a u1 && curl -fsSL -o b u2'
  rm -rf "$tmp"
  exit $fails
fi

scan "${1:-.}"
