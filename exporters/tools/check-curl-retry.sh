#!/bin/sh
# E34: every `curl` invocation in a Dockerfile under the given root (default: the exporters folder) must carry a real
# `--retry N` option. The Unreal image downloaded doctest without it and a transient HTTP 503 failed CI twice.
#   check-curl-retry.sh [root]   scan; prints each offender, exits 1 if any
#   check-curl-retry.sh selftest plants Dockerfiles and requires each verdict (red and green); exits 1 on a wrong one
# How a line is read: backslash continuations are joined and comment lines skipped. The logical line is split into
# words by a small shell tokenizer (single and double quotes and backslash escapes respected; an unquoted # at the start
# of a word starts a comment). An unquoted ; & | ( ) or backtick ends a command, so `$( ... )` and `` ` ... ` `` start
# one too. In a command, the leading words RUN, if, then, do, else, elif, while, until, !, {, time are skipped; when the
# next word is curl (or a path ending in /curl), the command needs `--retry N` or `--retry=N` as its own words with N
# a positive integer (--retry-delay, --retry-all-errors and the like do not count). A package list such as
# `apt-get install ... curl unzip` starts with another word and is not a curl invocation. A curl option that takes a
# value consumes the next word, so that word is never read as --retry (`curl -o --retry 3 url` has no retry): short
# letters oHduAeXwTFmCrxKbczEUYy (a cluster whose last letter is one of them consumes the next word, `-ofile` carries its
# value), long options in the longval list, and `--opt=value` consumes nothing.
# The check FAILS CLOSED: two lists are known, value-taking options (shortval, longval) and boolean flags (shortbool,
# longbool). Any curl option in neither list, long or one letter of a short cluster, makes that curl red with "curl option
# not known to this check", even when --retry is present, because the check cannot tell which word is a value. A new
# option is added to one of the two lists. The lists are NOT curl full list of
# options; extend them when a Dockerfile uses another one.
# Leading NAME=value words and the words env, exec, command, nohup, sudo are skipped, and `timeout` with its duration word.
# A JSON exec-form RUN (also after --mount style flags) is red ("exec-form RUN with curl is not checked") when its first
# element is curl, or when it starts with one of those wrappers and any element is curl; `RUN ["echo", "curl"]` is green.
# Not handled: curl inside `["sh", "-c", "..."]`, options of env/sudo/timeout (`env -i`, `timeout -k 5 60`),
# here-documents, a comment that continues over a backslash line.

scan() {
  list="$(mktemp)"
  find "$1" -type f -name 'Dockerfile*' | sort > "$list"
  bad=0
  while IFS= read -r f; do
    out="$(awk '
      function unk(o) { print FILENAME ": curl option not known to this check: " o "; add it to the lists in tools/check-curl-retry.sh" }
      function endword() { if (inw) { nw++; w[nw] = buf; buf = ""; inw = 0 } }
      function endcmd(   k, i, j, c, o, ok, txt, skipv) {
        endword()
        if (nw > 0) {
          k = 1
          while (k <= nw) {
            if (w[k] == "timeout") k += 2
            else if ((w[k] in skip) || w[k] ~ /^[A-Za-z_][A-Za-z0-9_]*=/) k++
            else break
          }
          if (k <= nw && (w[k] == "curl" || w[k] ~ /\/curl$/)) {
            ok = 0; txt = ""
            skipv = 0
            for (i = k; i <= nw; i++) {
              txt = txt " " w[i]
              if (i == k) continue
              if (skipv) { skipv = 0; continue }
              if (w[i] ~ /^--retry=[1-9][0-9]*$/) { ok = 1; continue }
              if (w[i] == "--retry") { if (w[i + 1] ~ /^[1-9][0-9]*$/) ok = 1; i++; txt = txt " " w[i]; continue }
              if (w[i] ~ /^--/) {
                o = substr(w[i], 3); sub(/=.*/, "", o)
                if (o in longval) { if (w[i] !~ /=/) skipv = 1 }
                else if (!(o in longbool)) unk(w[i])
                continue
              }
              if (w[i] ~ /^-[^-]/) {
                for (j = 2; j <= length(w[i]); j++) {
                  c = substr(w[i], j, 1)
                  if (index(shortval, c) > 0) { if (j == length(w[i])) skipv = 1; break }
                  if (index(shortbool, c) == 0) { unk("-" c); break }
                }
              }
            }
            if (!ok) print FILENAME ": curl without --retry:" substr(txt, 1, 100)
          }
        }
        split("", w); nw = 0
      }
      BEGIN {
        n = split("RUN if then do else elif while until ! { time env exec command nohup sudo", sk, " ")
        for (i = 1; i <= n; i++) skip[sk[i]] = 1
        shortval = "oHduAeXwTFmCrxKbczEUYy"
        shortbool = "fsSLkvIiOJgNq#46"
        n = split("fail fail-with-body silent show-error location insecure compressed remote-name remote-header-name create-dirs http1.1 http2 ipv4 ipv6 globoff no-progress-meter verbose head include retry-all-errors retry-connrefused location-trusted", bv, " ")
        for (i = 1; i <= n; i++) longbool[bv[i]] = 1
        n = split("output header data data-ascii data-binary data-raw data-urlencode user user-agent referer request write-out upload-file form form-string max-time connect-timeout retry-delay retry-max-time continue-at range proxy config cookie cookie-jar stderr proto proto-redir cacert capath cert key url output-dir resolve time-cond proxy-user limit-rate interface json", lv, " ")
        for (i = 1; i <= n; i++) longval[lv[i]] = 1
        sq = sprintf("%c", 39); dq = sprintf("%c", 34); bq = sprintf("%c", 96)
      }
      /^[ \t]*#/ { next }
      { line = $0
        while (line ~ /\\[ \t]*$/ && (getline nxt) > 0) { sub(/\\[ \t]*$/, " ", line); line = line nxt }
        s = line; sub(/^[ \t]*RUN[ \t]+/, "", s)
        while (s ~ /^--[^ \t]+[ \t]+/) sub(/^--[^ \t]+[ \t]+/, "", s)
        if (line ~ /^[ \t]*RUN[ \t]/ && s ~ /^\[/) {
          m = split(s, parts, dq); anyc = 0
          for (e = 2; e <= m; e += 2) if (parts[e] == "curl" || parts[e] ~ /\/curl$/) anyc = 1
          first = parts[2]
          if (first == "curl" || first ~ /\/curl$/ || ((first in skip || first == "timeout") && anyc))
            print FILENAME ": exec-form RUN with curl is not checked; use the shell form"
          next
        }
        q = ""; buf = ""; inw = 0; nw = 0; L = length(line)
        for (p = 1; p <= L; p++) {
          c = substr(line, p, 1)
          if (q != "") {
            if (c == q) q = ""
            else if (q == dq && c == "\\") { buf = buf substr(line, p + 1, 1); p++ }
            else buf = buf c
            continue
          }
          if (c == "\\") { buf = buf substr(line, p + 1, 1); inw = 1; p++; continue }
          if (c == sq || c == dq) { q = c; inw = 1; continue }
          if (c == "#" && !inw) break
          if (c == " " || c == "\t") { endword(); continue }
          if (c == ";" || c == "&" || c == "|" || c == "(" || c == ")" || c == bq) { endcmd(); continue }
          buf = buf c; inw = 1
        }
        endcmd()
      }' "$f")"
    if [ -n "$out" ]; then printf '%s\n' "$out"; bad=1; fi
  done < "$list"
  rm -f "$list"
  return $bad
}

if [ "${1:-}" = "selftest" ]; then
  tmp="$(mktemp -d)"; fails=0
  # name, expected (red = scan fails, green = scan passes), Dockerfile body (printf %b)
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
  # 1. separators inside quotes are not separators
  try "single-quoted ; in url"   green "RUN curl -fsSL 'https://example.test/a;b' --retry 3 -o x"
  try "double-quoted ; in url"   green 'RUN curl -fsSL "https://example.test/a;b" --retry 3 -o x'
  try "curl text inside quotes"  green 'RUN echo "a; curl -o x url"'
  try "quoted ; then bare curl"  red   "RUN echo 'a;b' && curl -fsSL -o x url"
  # 2. curl after control keywords and substitutions
  try "after then, no retry"     red   'RUN if true; then curl -fsSL -o x url; fi'
  try "after then, retry"        green 'RUN if true; then curl -fsSL --retry 3 -o x url; fi'
  try "after do and !"           red   'RUN for i in 1 2; do ! curl -o x url; done'
  try "after time"               red   'RUN time curl -o x url'
  try "dollar substitution"      red   'RUN x=$(curl -fsSL url)'
  try "dollar substitution ok"   green 'RUN x=$(curl -fsSL --retry 3 url)'
  try "backtick substitution"    red   'RUN x=`curl -fsSL url`'
  # 3. a real --retry option
  try "retry-delay only"         red   'RUN curl --retry-delay 2 -o x url'
  try "retry-all-errors only"    red   'RUN curl --retry-all-errors -o x url'
  try "retry in a comment"       red   'RUN curl -o x url # --retry 3'
  try "retry and retry-delay"    green 'RUN curl --retry 3 --retry-delay 2 -o x url'
  try "retry=N form"             green 'RUN curl --retry=3 -o x url'
  try "retry 0"                  red   'RUN curl --retry 0 -o x url'
  try "retry without number"     red   'RUN curl --retry -o x url'
  # 4. a value-taking option consumes the next word
  try "output eats retry=3"      red   'RUN curl --output --retry=3 file:///dev/null'
  try "-o eats retry word"       red   'RUN curl -o --retry 3 url'
  try "cluster eats retry word"  red   'RUN curl -fsSLo --retry 3 url'
  try "cluster with file"        green 'RUN curl -fsSLo x --retry 3 url'
  try "output=x form"            green 'RUN curl --output=x --retry 3 url'
  try "-H with quoted value"     green "RUN curl -H 'A: b' --retry 3 url"
  # 5. fail closed: an unknown option makes the command red
  try "stderr eats retry=3"      red   'RUN curl --stderr --retry=3 file:///dev/null'
  try "unknown long option"      red   'RUN curl --frobnicate --retry 3 url'
  try "unknown cluster letter"   red   'RUN curl -fsSZ --retry 3 url'
  try "stderr with file"         green 'RUN curl --stderr err.txt --retry 3 url'
  # 6. leading assignments and wrappers, JSON exec form
  try "assignment prefix"        red   'RUN X=1 curl -o x url'
  try "env prefix"               red   'RUN env A=b curl -o x url'
  try "timeout prefix"           red   'RUN timeout 60 curl -o x url'
  try "assignment with retry"    green 'RUN X=1 curl --retry 3 -o x url'
  try "exec form curl"           red   'RUN ["curl", "--retry", "3", "-o", "x", "url"]'
  try "exec form with flag"      red   'RUN --mount=type=cache,target=/c ["/usr/bin/curl", "-o", "x", "url"]'
  try "exec form env curl"       red   'RUN ["env", "A=b", "curl", "url"]'
  try "exec form echo curl"      green 'RUN ["echo", "curl"]'
  rm -rf "$tmp"
  exit $fails
fi

scan "${1:-.}"
