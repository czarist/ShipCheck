#!/bin/sh
# E34, E36: every `curl` command in a RUN instruction of a Dockerfile under the given root (default: the exporters folder)
# must carry an effective `--retry N` option. The Unreal image downloaded doctest without it and a transient HTTP 503
# failed CI twice.
#   check-curl-retry.sh [root]   scan; prints each offender, exits 1 if any, also when the scan itself was incomplete
#                                (find failed, a Dockerfile could not be read)
#   check-curl-retry.sh selftest plants Dockerfiles and requires each verdict (red and green); exits 1 on a wrong one
#
# Design: FAIL CLOSED ON AN ALLOWLISTED PLAIN FORM. Shell grammar is too wide to parse safely, and every attempt to decide
# first which RUN "mentions curl" was beaten by another spelling. So there is no trigger: EVERY RUN instruction of every
# Dockerfile must be in the plain form below, and anything else is red BY DESIGN ("RUN is not in the plain form this check
# reads: <reason>"), whether or not it mentions curl.
#
# What is scanned. Only RUN instructions (any case, `ONBUILD RUN` included, `--flag=value` words such as `--mount=...`
# stripped from the start). A physical line whose last character (trailing blanks allowed) is a backslash continues; the
# lines are joined, comment and blank lines inside a continuation are dropped, as Docker does. A line ending in a quote
# (`'a \'`) does not continue. LABEL, ENV, CMD, ENTRYPOINT and every other instruction are never scanned.
# The plain form. Shell form (not JSON); separators && || ; | only; words made of [A-Za-z0-9_./:=@%+,~^*-] (the * is for
# `rm -rf /var/lib/apt/lists/*`); single-quoted literals holding any character but a single quote (backslashes included);
# double-quoted strings whose only special content is $NAME or ${NAME} (no $( , backtick or backslash); output redirection
# `>` or `>>` followed by one word. Nothing else: no here-document or any other `<`, no $( or backtick, no ( ) { } ! #
# or a single &, no backslash outside single quotes.
# Inside the plain form the RUN is split into simple commands at the separators. In each, the word curl (or */curl, after
# quote removal), and any word containing curl as a whole word, may appear in only two places: (a) as the first word, the
# command name (no wrapper or prefix is read: `env curl`, `sudo curl`, `X=1 curl`, `sh -c '...'`, `eval`, `xargs`, `echo
# curl` are all red, "curl used other than as a command or a package name"); (b) as an argument of a package install
# (apt-get/apt/dnf/yum/microdnf install, apk add).
# A curl command. A value-taking option consumes the next word, so that word is never read as --retry (`curl -o --retry
# 3 url` has no retry): short letters oHduAeXwTFmCrxKbczEUYy (a cluster whose last letter is one of them consumes the next
# word, `-ofile` carries its value), long options in the longval list, `--opt=value` consumes nothing. The check also
# fails closed on options: any option in neither the value-taking lists (shortval, longval) nor the boolean lists
# (shortbool, longbool) is red ("curl option not known to this check"), even with --retry present, because the check
# cannot tell which word is a value; a new option is added to one of the lists (they are NOT curl's full list). curl uses
# the LAST --retry, so `--retry 3 --retry 0` is red; the value must be a literal positive integer (`--retry 3` or
# `--retry=3`, not quoted, not a variable).
# Every word is normalized before the look for curl (quotes, backslashes and the glob characters * ? [ ] removed): a word
# that then holds curl as a whole word must be exactly the command name curl or */curl, or a package to install, so
# `sh -c 'cu\rl url'`, `cu*rl` and even `echo https://curl.se/x` are red BY DESIGN. A command name must be a literal
# word (no quote, glob character, backslash or $): `"curl"`, `c'u'rl`, `/usr/bin/cu*rl` are red. A redirection must start a
# word (`> f`, `>f`, `>> f`): `3>f`, `2>/dev/null` and `a>f` are red (no fd redirections).
# Also red, by design: a Dockerfile path that is a symlink or not a regular file ("Dockerfile is not a regular file"); a
# redirection target is checked like any other word (`> curl` is red); on a curl command -K, --config and a cluster with K are
# red ("curl --config is not checked", a config file can override --retry); a parser directive `# escape=` (leading block,
# any case) other than a backslash ("escape directive other than \ is not read", the line joining would differ); an unquoted
# `<<` on any instruction that is not RUN ("here-document in COPY is not read"): the reviewer asked for the payload to be
# skipped, the delimiter is deliberately not parsed (that road does not end), so such a file is red.
# The scan root may not be a symlink ("scan root is a symlink"). Parser directives are read as Docker does: only syntax, escape
# and check, case-insensitive, and the block ends at the first other line (unknown key=value, plain comment, blank line,
# instruction). CRLF line ends and a UTF-8 BOM are stripped first. A continuation joins exactly as Docker does (the backslash
# and the newline are removed, nothing inserted: `cu\` + `rl` is curl).
# A symlinked directory under the root is red ("symlinked directory under the scan root is not read"): find does not enter it.
# After a here-document is reported the rest of that file is not read (it is red, and the payload is never dispatched).
# A newline in any path under the root is red ("a path under the scan root has a newline in its name", checked first), so the
# line-based loops below can only ever see complete paths.
# On a curl command a positional word (not consumed as the value of a value-taking option) whose first character is $ or *
# is red ("curl argument can expand to an option"): `"$OPT"` can become --retry at build time, `*` can match a file named so.
# On a curl command any word with an UNQUOTED * is red wherever it sits, a consumed option value included (`-o *`, `-fsSLo *`,
# `--output=*`, `-o*`, `-o x/*`, `--retry *`): found in one pass over all words before the option loop, so no branch can bypass
# it; the glob can expand to a file named like an option. A * inside quotes is literal and allowed.
# Known limit by design: a RUN written in any other form must be rewritten in the plain form or moved to a script.

scan() {
  root="$1"; while [ "${root%/}" != "$root" ] && [ -n "${root%/}" ]; do root="${root%/}"; done
  if [ -L "$root" ]; then echo "scan root is a symlink: $1"; return 1; fi
  list="$(mktemp)"; raw="$(mktemp)"; clean="$(mktemp)"; bom="$(printf '\357\273\277')"
  bad=0
  nl="$(printf '\nx')"; nl="${nl%x}"
  find "$1" -name "*${nl}*" > "$raw" || bad=1
  if [ -s "$raw" ]; then echo "a path under the scan root has a newline in its name"; rm -f "$list" "$raw" "$clean"; return 1; fi
  find "$1" -name 'Dockerfile*' ! -type d > "$raw" || bad=1
  sort "$raw" > "$list" || bad=1
  find "$1" -type l ! -name 'Dockerfile*' > "$clean" || bad=1
  while IFS= read -r f; do
    if [ -d "$f" ]; then echo "symlinked directory under the scan root is not read: $f"; bad=1; fi
  done < "$clean"
  while IFS= read -r f; do
    if [ -L "$f" ] || [ ! -f "$f" ]; then echo "Dockerfile is not a regular file: $f"; bad=1; continue; fi
    sed "1s/^$bom//" "$f" > "$clean" || { echo "Dockerfile could not be read: $f"; bad=1; continue; }
    out="$(awk -v fname="$f" '
      function red(why) { print fname ": RUN is not in the plain form this check reads: " why }
      function unk(o) { print fname ": curl option not known to this check: " o "; add it to the lists in tools/check-curl-retry.sh" }
      function hasc(x) { return x ~ "(^|[^A-Za-z0-9_])curl([^A-Za-z0-9_]|$)" }
      function norm(x) { gsub("[*?" sq dq "]", "", x); gsub(/\\/, "", x); gsub(/\[/, "", x); gsub(/\]/, "", x); return x }
      function hasn(x) { return hasc(norm(x)) }
      function hasheredoc(text,   p, L, c, q) {
        L = length(text); q = ""
        for (p = 1; p <= L; p++) {
          c = substr(text, p, 1)
          if (q != "") { if (c == "\\" && q == dq) p++; else if (c == q) q = ""; continue }
          if (c == "\\") { p++; continue }
          if (c == sq || c == dq) { q = c; continue }
          if (c == "<" && substr(text, p + 1, 1) == "<") return 1
        }
        return 0
      }
      function directive(l,   nm, val) {
        if (tolower(l) !~ /^[ \t]*#[ \t]*(syntax|escape|check)[ \t]*=/) { inhdr = 0; return }
        nm = l; sub(/^[ \t]*#[ \t]*/, "", nm); val = nm
        sub(/[ \t]*=.*$/, "", nm); sub(/^[^=]*=[ \t]*/, "", val); sub(/[ \t]+$/, "", val)
        if (tolower(nm) == "escape" && val != "\\") print fname ": escape directive other than \\ is not read"
      }
      function addword() {
        if (!inw) return
        if (redir) { nt++; TG[nt] = buf; redir = 0 }
        else { N[nc]++; W[nc, N[nc]] = buf; Q[nc, N[nc]] = wq; US[nc, N[nc]] = ustar }
        buf = ""; inw = 0; wq = 0; ustar = 0
      }
      function newcmd() { addword(); nc++; N[nc] = 0 }
      # returns "" when text is in the plain form (commands left in N, W, Q), else the reason
      function plain(text,   p, L, c, d, e, rest) {
        split("", N); split("", W); split("", Q); split("", US); split("", TG); nt = 0; ustar = 0
        nc = 1; N[1] = 0; buf = ""; inw = 0; wq = 0; redir = 0; L = length(text)
        for (p = 1; p <= L; p++) {
          c = substr(text, p, 1)
          if (c == " " || c == "\t") { addword(); continue }
          if ((c == ";" || c == "&" || c == "|") && redir && !inw) return "a redirection without a target"
          if (c == ";") { newcmd(); continue }
          if (c == "&") { if (substr(text, p + 1, 1) == "&") { p++; newcmd(); continue } return "a single &" }
          if (c == "|") { if (substr(text, p + 1, 1) == "|") p++; newcmd(); continue }
          if (c == ">") { if (inw) return "a redirection glued to a word (no fd redirections)"; if (redir) return "a redirection without a target"; if (substr(text, p + 1, 1) == ">") p++; redir = 1; continue }
          if (c == sq) {
            e = index(substr(text, p + 1), sq)
            if (e == 0) return "an unterminated single quote"
            buf = buf substr(text, p + 1, e - 1); p = p + e; inw = 1; wq = 1; continue
          }
          if (c == dq) {
            p++
            while (p <= L && (d = substr(text, p, 1)) != dq) {
              if (d == "\\") return "a backslash"
              if (d == bq) return "a backtick"
              if (d == "$") {
                rest = substr(text, p + 1)
                if (match(rest, /^\{[A-Za-z_][A-Za-z0-9_]*\}/) || match(rest, /^[A-Za-z_][A-Za-z0-9_]*/)) { buf = buf d substr(rest, 1, RLENGTH); p += RLENGTH }
                else return "a $ that is not $NAME or ${NAME}"
              } else buf = buf d
              p++
            }
            if (p > L) return "an unterminated double quote"
            inw = 1; wq = 1; continue
          }
          if (index(allowed, c) > 0) { if (c == "*") ustar = 1; buf = buf c; inw = 1; continue }
          if (c == "\\") return "a backslash outside single quotes"
          return "the character " c
        }
        addword()
        if (redir) return "a redirection without a target"
        return ""
      }
      function hasword(c, x,   i) { for (i = 2; i <= N[c]; i++) if (W[c, i] == x) return 1; return 0 }
      function evalcmds(   c, n, first, i, j, k, ok, v, o, wd, txt, skipv, isinst) {
        for (i = 1; i <= nt; i++) if (hasn(TG[i])) { print fname ": curl used other than as a command or a package name: " substr(TG[i], 1, 60); return }
        for (c = 1; c <= nc; c++) {
          n = N[c]; if (n == 0) continue
          first = W[c, 1]
          if (Q[c, 1] || first ~ /\*/) { print fname ": command name is not a literal word: " substr(first, 1, 60); return }
          if (first == "curl" || first ~ /\/curl$/) {
            for (i = 2; i <= n; i++) if (hasn(W[c, i])) { print fname ": curl used other than as a command or a package name: " substr(W[c, i], 1, 60); return }
            for (i = 2; i <= n; i++) if (US[c, i]) { print fname ": curl argument can expand to an option: " substr(W[c, i], 1, 60); return }
            ok = 0; txt = ""; skipv = 0; cfg = 0
            for (i = 1; i <= n; i++) {
              wd = W[c, i]; txt = txt " " wd
              if (i == 1) continue
              if (skipv) { skipv = 0; continue }
              if (wd ~ /^--retry=/) { v = substr(wd, 9); ok = (!Q[c, i] && v ~ /^[1-9][0-9]*$/); continue }
              if (wd == "--retry") { v = W[c, i + 1]; ok = (!Q[c, i] && !Q[c, i + 1] && v ~ /^[1-9][0-9]*$/); i++; txt = txt " " W[c, i]; continue }
              if (substr(wd, 1, 1) == "$" || substr(wd, 1, 1) == "*") { print fname ": curl argument can expand to an option: " substr(wd, 1, 60); continue }
              if (wd ~ /^--/) {
                o = substr(wd, 3); sub(/=.*/, "", o)
                if (o == "config") cfg = 1
                if (o in longval) { if (wd !~ /=/) skipv = 1 }
                else if (!(o in longbool)) unk(wd)
                continue
              }
              if (wd ~ /^-[^-]/) {
                for (j = 2; j <= length(wd); j++) {
                  k = substr(wd, j, 1)
                  if (k == "K") cfg = 1
                  if (index(shortval, k) > 0) { if (j == length(wd)) skipv = 1; break }
                  if (index(shortbool, k) == 0) { unk("-" k); break }
                }
              }
            }
            if (cfg) print fname ": curl --config is not checked: " substr(txt, 1, 100)
            if (!ok) print fname ": curl without --retry:" substr(txt, 1, 100)
          } else {
            isinst = ((first ~ /^(apt-get|apt|dnf|yum|microdnf)$/ && hasword(c, "install")) || (first == "apk" && hasword(c, "add")))
            for (i = 1; i <= n; i++) {
              if (!hasn(W[c, i])) continue
              if (isinst && i > 1 && W[c, i] ~ "^curl(=[A-Za-z0-9_.:+~-]+)?$") continue
              print fname ": curl used other than as a command or a package name: " substr(W[c, i], 1, 60); return
            }
          }
        }
      }
      BEGIN {
        shortval = "oHduAeXwTFmCrxKbczEUYy"
        shortbool = "fsSLkvIiOJgNq#46"
        n = split("fail fail-with-body silent show-error location insecure compressed remote-name remote-header-name create-dirs http1.1 http2 ipv4 ipv6 globoff no-progress-meter verbose head include retry-all-errors retry-connrefused location-trusted", bv, " ")
        for (i = 1; i <= n; i++) longbool[bv[i]] = 1
        n = split("output header data data-ascii data-binary data-raw data-urlencode user user-agent referer request write-out upload-file form form-string max-time connect-timeout retry-delay retry-max-time continue-at range proxy config cookie cookie-jar stderr proto proto-redir cacert capath cert key url output-dir resolve time-cond proxy-user limit-rate interface json", lv, " ")
        for (i = 1; i <= n; i++) longval[lv[i]] = 1
        allowed = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_./:=@%+,~^*-"
        sq = sprintf("%c", 39); dq = sprintf("%c", 34); bq = sprintf("%c", 96)
        inhdr = 1
      }
      { sub(/\r$/, "") }
      /^[ \t]*#/ { if (inhdr) directive($0); next }
      { inhdr = 0; line = $0
        while (line ~ /(^|[^\\])\\[ \t]*$/ && (getline nxt) > 0) {
          sub(/\\[ \t]*$/, "", line); sub(/\r$/, "", nxt)
          while (nxt ~ /^[ \t]*(#.*)?\r?$/ && (getline nxt) > 0) { sub(/\r$/, "", nxt) }
          line = line nxt
        }
        t = line; sub(/^[ \t]+/, "", t)
        if (toupper(substr(t, 1, 7)) == "ONBUILD" && substr(t, 8, 1) ~ /[ \t]/) { t = substr(t, 8); sub(/^[ \t]+/, "", t) }
        if (!(toupper(substr(t, 1, 3)) == "RUN" && substr(t, 4, 1) ~ /[ \t]/)) {
          if (hasheredoc(t)) { match(t, /^[A-Za-z]*/); print fname ": here-document in " toupper(substr(t, 1, RLENGTH)) " is not read"; exit }
          next
        }
        s = substr(t, 5); sub(/^[ \t]+/, "", s)
        while (s ~ /^--[^ \t]+[ \t]+/) { sub(/^--[^ \t]+[ \t]+/, "", s) }
        if (s ~ /^\[/) { red("JSON exec form"); next }
        why = plain(s)
        if (why == "the character <") { red(why); exit }
        if (why != "") { red(why); next }
        evalcmds()
      }' "$clean")" || bad=1
    if [ -n "$out" ]; then printf '%s\n' "$out"; bad=1; fi
  done < "$list"
  rm -f "$list" "$raw" "$clean"
  return $bad
}

if [ "${1:-}" = "selftest" ]; then
  tmp="$(mktemp -d)"; fails=0; sqt="'"
  # name, expected (red = scan fails, green = scan passes), Dockerfile body (printf %b)
  try() {
    printf 'FROM x\n%b\n' "$3" > "$tmp/Dockerfile"
    if scan "$tmp" > /dev/null; then got=green; else got=red; fi
    if [ "$got" != "$2" ]; then echo "exporters: check-curl-retry selftest '$1': expected $2, got $got"; fails=1; fi
  }
  # trymsg name expected-substring forbidden-substring input: the diagnostic, not only the verdict
  trymsg() {
    printf 'FROM x\n%b\n' "$4" > "$tmp/Dockerfile"
    msg="$(scan "$tmp" 2>&1)"
    case "$msg" in *"$2"*) ;; *) echo "exporters: check-curl-retry selftest '$1': output lacks '$2'"; fails=1 ;; esac
    case "$msg" in *"$3"*) echo "exporters: check-curl-retry selftest '$1': output has '$3'"; fails=1 ;; esac
  }
  tryraw() {
    printf '%b\n' "$3" > "$tmp/Dockerfile"
    if scan "$tmp" > /dev/null; then got=green; else got=red; fi
    if [ "$got" != "$2" ]; then echo "exporters: check-curl-retry selftest '$1': expected $2, got $got"; fails=1; fi
  }
  # the plain form that must stay green, and the plain curl rules
  try "bare curl"                red   'RUN curl -fsSL -o x url'
  try "continuation lines"       red   'RUN set -eu; \\\n    curl -fsSL -o x \\\n      "url"'
  try "with retry"               green 'RUN curl -fsSL --retry 3 -o x url'
  try "commented out"            green '# RUN curl -fsSL -o x url'
  try "apt package list"         green 'RUN apt-get install -y --no-install-recommends ca-certificates curl unzip'
  try "apt install -y curl"      green 'RUN apt-get install -y curl'
  try "apk add curl"             green 'RUN apk add curl'
  try "dnf install curl"         green 'RUN dnf install -y curl'
  try "url before options"       red   'RUN curl url -o x'
  try "two chained, one retry"   red   'RUN curl -fsSL --retry 3 -o a u1 && curl -fsSL -o b u2'
  try "real download line"       green 'RUN set -eu; mkdir -p /a; curl -fsSL --retry 3 -o x "https://a/${V}/b"; echo "${S}  x" | sha256sum -c -; chmod -R a+rX /a'
  try "retry, variable in url"   green 'RUN curl -fsSL --retry 3 -o x "https://a/${V}/b"'
  try "apt then rm glob"         green 'RUN apt-get update \\\n && apt-get install -y --no-install-recommends ca-certificates curl unzip \\\n && rm -rf /var/lib/apt/lists/*'
  try "single-quoted ; in url"   green "RUN curl -fsSL ${sqt}https://example.test/a;b${sqt} --retry 3 -o x"
  try "double-quoted ; in url"   green 'RUN curl -fsSL "https://example.test/a;b" --retry 3 -o x'
  try "quoted ; then bare curl"  red   "RUN echo ${sqt}a;b${sqt} && curl -fsSL -o x url"
  # --retry: the real option, the last one, a literal integer
  try "retry-delay only"         red   'RUN curl --retry-delay 2 -o x url'
  try "retry-all-errors only"    red   'RUN curl --retry-all-errors -o x url'
  try "retry in a comment"       red   'RUN curl -o x url # --retry 3'
  try "retry and retry-delay"    green 'RUN curl --retry 3 --retry-delay 2 -o x url'
  try "retry=N form"             green 'RUN curl --retry=3 -o x url'
  try "retry 0"                  red   'RUN curl --retry 0 -o x url'
  try "retry without number"     red   'RUN curl --retry -o x url'
  try "last retry 0"             red   'RUN curl --retry 3 --retry 0 -fsSL url'
  try "last retry=0"             red   'RUN curl --retry=3 --retry=0 -fsSL url'
  try "last retry 3"             green 'RUN curl --retry 0 --retry 3 -fsSL url'
  try "quoted retry value"       red   'RUN curl --retry "3" url'
  try "variable retry value"     red   'RUN curl --retry "$N" url'
  # value-taking options consume the next word; unknown options fail closed
  try "output eats retry=3"      red   'RUN curl --output --retry=3 file:///dev/null'
  try "-o eats retry word"       red   'RUN curl -o --retry 3 url'
  try "cluster eats retry word"  red   'RUN curl -fsSLo --retry 3 url'
  try "cluster with file"        green 'RUN curl -fsSLo x --retry 3 url'
  try "output=x form"            green 'RUN curl --output=x --retry 3 url'
  try "-H with quoted value"     green "RUN curl -H ${sqt}A: b${sqt} --retry 3 url"
  try "stderr eats retry=3"      red   'RUN curl --stderr --retry=3 file:///dev/null'
  try "unknown long option"      red   'RUN curl --frobnicate --retry 3 url'
  try "unknown cluster letter"   red   'RUN curl -fsSZ --retry 3 url'
  try "stderr with file"         green 'RUN curl --stderr err.txt --retry 3 url'
  # instructions: only RUN, any case; continuation, flags
  try "comment in continuation"  green 'RUN curl -fsSL \\\n# Retry transient download failures.\n    --retry 3 -o /tmp/header url'
  try "comment in cont, none"    red   'RUN curl -fsSL \\\n# Retry transient download failures.\n    -o /tmp/header url'
  try "lowercase run"            red   'run curl -fsSL url'
  try "mixed-case Run"           red   'Run curl -fsSL url'
  try "lowercase run, retry"     green 'run curl -fsSL --retry 3 url'
  try "ONBUILD RUN"              red   'ONBUILD RUN curl -fsSL url'
  try "ONBUILD run, retry"       green 'ONBUILD run curl -fsSL --retry 3 url'
  try "mount flag, retry"        green 'RUN --mount=type=cache,target=/c curl -fsSL --retry 3 -o /c/x url'
  try "mount flag, none"         red   'RUN --mount=type=cache,target=/c curl -fsSL -o /c/x url'
  try "LABEL is not scanned"     green 'LABEL example="$(curl url)"'
  try "LABEL continued"          green 'LABEL a=b \\\n  c="curl url"'
  try "ENV, CMD not scanned"     green 'ENV X=curl\nCMD curl url\nENTRYPOINT ["curl", "url"]'
  try "RUN x=substitution"       red   'RUN x="$(curl url)"'
  # FLIPPED to red: curl anywhere but as the first word (or a package) is outside the plain form
  try "echo with curl text"      red   'RUN echo "a; curl -o x url"'
  try "after then, no retry"     red   'RUN if true; then curl -fsSL -o x url; fi'
  try "after then, retry"        red   'RUN if true; then curl -fsSL --retry 3 -o x url; fi'
  try "after do and !"           red   'RUN for i in 1 2; do ! curl -o x url; done'
  try "after time"               red   'RUN time curl -o x url'
  try "dollar substitution"      red   'RUN x=$(curl -fsSL url)'
  try "dollar subst, retry"      red   'RUN x=$(curl -fsSL --retry 3 url)'
  try "backtick substitution"    red   'RUN x=`curl -fsSL url`'
  try "assignment prefix"        red   'RUN X=1 curl -o x url'
  try "assignment with retry"    red   'RUN X=1 curl --retry 3 -o x url'
  try "env prefix"               red   'RUN env A=b curl -o x url'
  try "timeout prefix"           red   'RUN timeout 60 curl -o x url'
  try "env -i with retry"        red   'RUN env -i curl -fsSL --retry 3 url'
  try "sudo -n with retry"       red   'RUN sudo -n curl -fsSL --retry 3 url'
  try "timeout -k with retry"    red   'RUN timeout -k 5 60 curl -fsSL --retry 3 url'
  try "sudo -u USER --"          red   'RUN sudo -u root -- curl -fsSL --retry 3 url'
  try "command -p"               red   'RUN command -p curl --retry 3 url'
  try "dq substitution"          red   'RUN x="$(curl -fsSL url)"'
  try "dq subst, retry"          red   'RUN x="$(curl -fsSL --retry 3 url)"'
  try "dq backtick"              red   'RUN x="`curl -fsSL url`"'
  try "sq text is not a command" red   "RUN echo ${sqt}\$(curl url)${sqt}"
  try "echo curl"                red   'RUN echo curl'
  try "find -name curl"          red   'RUN find . -name curl'
  try "eval curl"                red   'RUN eval curl -o x url'
  try "xargs curl"               red   'RUN echo url | xargs curl -o x'
  try "find -exec curl"          red   'RUN find . -exec curl {} \\;'
  try "sh -c single, retry"      red   "RUN sh -c ${sqt}curl --retry 3 -o x url${sqt}"
  try "sh -c single, none"       red   "RUN sh -c ${sqt}curl -o x url${sqt}"
  try "bash -c double, none"     red   'RUN bash -c "curl -o x url"'
  try "bash -c double, retry"    red   'RUN bash -c "curl --retry 3 -o x url"'
  try "sudo sh -c"               red   "RUN sudo sh -c ${sqt}curl -o x url${sqt}"
  # JSON exec form is outside the plain form
  try "exec form curl"           red   'RUN ["curl", "--retry", "3", "-o", "x", "url"]'
  try "exec form with flag"      red   'RUN --mount=type=cache,target=/c ["/usr/bin/curl", "-o", "x", "url"]'
  try "exec form env curl"       red   'RUN ["env", "A=b", "curl", "url"]'
  try "exec form echo curl"      red   'RUN ["echo", "curl"]'
  try "exec sh -c curl"          red   'RUN ["sh", "-c", "curl -fsSL url"]'
  try "exec sh -c retry"         red   'RUN ["/bin/sh", "-c", "curl -fsSL --retry 3 url"]'
  try "exec form without curl"   red   'RUN ["echo", "hello"]'
  try "exec heredoc in sh -c"    red   'RUN ["sh", "-c", "cat <<EOF\\ncurl -o x url\\nEOF"]'
  # here-documents: the body belongs to its RUN
  try "heredoc RUN"              red   'RUN <<EOF\ncurl -fsSL --retry 3 url\nEOF'
  try "heredoc without curl"     red   'RUN cat <<EOF > /x\nhello\nEOF'
  try "<<1 delimiter, curl"      red   'RUN <<1\ncurl -fsSL url\n1'
  try "<<1 delimiter, no curl"   red   'RUN <<1\necho hi\n1'
  try "quoted << then retry ok"  green 'RUN echo "a<<b"\nRUN curl --retry 3 url'
  try "quoted << then no retry"  red   'RUN echo "a<<b"\nRUN curl url'
  try "<<'EOF' quoted delim"   red   "RUN cat <<${sqt}EOF${sqt}\ncurl -o x url\nEOF"
  try "quoted << is text"        green 'RUN echo "a<<b"'
  # curl written so that the whole-word trigger does not see it
  try "backslash in the name"    red   'RUN c\\url -o x url'
  try "cu\\rl shell escape"     red   'RUN cu\\rl -fsSL url'
  try "quotes in the name"       red   "RUN cu${sqt}${sqt}rl -fsSL url"
  try "quotes in the name, retry" red   "RUN cu${sqt}${sqt}rl -fsSL --retry 3 url"
  try "json unicode escape"      red   'RUN ["c\\u0075rl", "x"]'
  # the six findings of the review of PR #35
  try "sh -ce"                   red   "RUN sh -ce ${sqt}curl -fsSL url${sqt}"
  try "exec sh -ce"              red   'RUN ["sh", "-ce", "curl -fsSL url"]'
  try "quoting inside \$(...)"   red   "RUN echo \"\$(printf ${sqt}(${sqt})\" && curl url"
  try "retry built by subst"     red   'RUN curl --retry"$(printf %s -delay)" 3 url'
  try "heredoc inside sh -c"     red   "RUN sh -c ${sqt}cat <<EOF; curl url${sqt}"
  try "exec string with \\\\n"   red   'RUN ["sh", "-c", "true\\ncurl -o x url"]'
  try "exec string with \\\\t"   red   'RUN ["sh", "-c", "curl\\t-o x url"]'
  # E36 step 3: no trigger, every RUN must be plain (the findings on fc9c220)
  try "0<<EOF empty body"        red   'RUN sh 0<<EOF\nEOF'
  try "quoted delimiter, space"  red   "RUN sh <<${sqt}END MARK${sqt}\nEND\ncurl url\nEND MARK"
  try "two heredocs, one line"   red   'RUN sh <<A && sh <<B\necho a\nA\ncurl url\nB'
  try "mount flag, JSON sh -c"   red   'RUN --mount=type=cache,target=/x ["sh","-c","curl url"]'
  try "JSON \\n and cu quotes"   red   "RUN [\"sh\", \"-c\", \"true\\\\ncu${sqt}${sqt}rl -fsSL url\"]"
  try "printf, single-quoted \\\\" green "RUN printf ${sqt}%s\\\\n${sqt} ${sqt}a \\\\${sqt} > /tmp/x"
  try "single-quoted \\ no join" green "RUN echo ${sqt}a \\\\${sqt}\nRUN curl --retry 3 url"
  try "redirect > and >>"        green 'RUN echo hi > /tmp/x && echo ho >> /tmp/x'
  try "redirect without target"  red   'RUN echo hi >'
  try "redirect before ;"        red   'RUN echo hi > ; echo ho'
  try "input redirection"        red   'RUN cat < /x'
  try "plain RUN without curl"   green 'RUN useradd --create-home --uid 1000 godot'
  try "non-plain RUN, no curl"   red   'RUN echo $(date)'
  try "backslash outside quotes" red   'RUN echo a\\ b'
  # E36 step 4: fd redirections, normalized words, literal command names
  try "fd redirection 3>"        red   'RUN curl --retry 3>/dev/null 0 https://example.test/f'
  try "fd redirection 2>"        red   'RUN echo a 2>/dev/null'
  try "redirect with space"      green 'RUN echo a > /tmp/x'
  try "redirect without space"   green 'RUN printf x >/tmp/x'
  try "redirect glued to word"   red   'RUN echo a>/tmp/x'
  try "fd redirection 3>>"       red   'RUN curl --retry 3>>/dev/null 0 https://example.test/f'
  try "curl redirect, retry"     green 'RUN curl --retry 3 -o x https://example.test/f > /tmp/log'
  try "curl redirect, no retry"  red   'RUN curl -o x https://example.test/f > /tmp/log'
  try "cu\\rl in sh -c"          red   "RUN sh -c ${sqt}cu\\\\rl url${sqt}"
  try "cu*rl in sh -c"           red   "RUN sh -c ${sqt}cu*rl url${sqt}"
  try "curl in a url"            red   'RUN echo https://curl.se/x'
  try "glob command name"        red   'RUN /usr/bin/cu*rl https://example.test/file'
  try "variable command name"    red   'RUN $CURL -o x url'
  try "quoted command name"      red   'RUN "curl" -o x url'
  try "split-quoted name"        red   "RUN c${sqt}u${sqt}rl -o x url"
  try "path command name"        green 'RUN /usr/bin/curl --retry 3 -o x url'
  # E37: more ways past the scan
  try "redirect target curl"     red   'RUN echo x > curl'
  try "redirect target path"     red   'RUN echo x > /usr/bin/curl'
  try "redirect target plain"    green 'RUN echo x >> /tmp/x'
  try "config file overrides"    red   "RUN printf ${sqt}retry = 0\\\\n${sqt} > /tmp/cfg && curl --retry 3 --config /tmp/cfg url"
  try "-K config"                red   'RUN curl -K /tmp/cfg --retry 3 url'
  try "--config=file"            red   'RUN curl --config=/tmp/cfg --retry 3 url'
  try "cluster with K"           red   'RUN curl -fsSK /tmp/cfg --retry 3 url'
  try "no config, retry"         green 'RUN curl -fsSL --retry 3 -o x url'
  tryraw "escape backtick"       red   '# escape=`\nFROM x\nENV X=1\\\nRUN curl -fsSL -o /tmp/d https://example.test/d'
  tryraw "escape other, spaces"  red   '#  ESCAPE = `\nFROM x\nRUN curl --retry 3 -o x url'
  tryraw "escape backslash"      green '# escape=\\\nFROM x\nRUN curl --retry 3 -o x url'
  tryraw "syntax directive"      green '# syntax=docker/dockerfile:1\nFROM x\nRUN curl --retry 3 -o x url'
  tryraw "escape after FROM"     green 'FROM x\n# escape=`\nRUN curl --retry 3 -o x url'
  try "COPY heredoc"             red   'COPY <<EOF /example.txt\nRUN curl --retry 3 url\nEOF'
  try "ADD heredoc"              red   'ADD <<EOF /example.txt\nhello\nEOF'
  try "ONBUILD COPY heredoc"     red   'ONBUILD COPY <<EOF /x\nhello\nEOF'
  try "COPY quoted <<"           green 'COPY "a<<b" /x'
  try "COPY without heredoc"     green 'COPY a /b'
  # E37 step 2: parser directives as Docker reads them, CRLF, BOM, exact continuation
  tryraw "note then escape"      green '# note=value\n# escape=`\nFROM x\nRUN curl --retry 3 url'
  tryraw "escape then note"      red   '# escape=`\n# note=value\nFROM x\nRUN curl -o x url'
  tryraw "blank before escape"   green '# syntax=x\n\n# escape=`\nFROM x\nRUN curl --retry 3 url'
  tryraw "CRLF escape backslash" green '# escape=\\\r\nFROM x\r\nRUN curl --retry 3 -o x url\r'
  tryraw "CRLF, no retry"        red   'FROM x\r\nRUN curl -fsSL -o x url\r'
  tryraw "BOM and escape"        red   '\0357\0273\0277# escape=`\nFROM x\nENV X=1\\\nRUN curl -fsSL -o /tmp/d https://example.test/d'
  tryraw "BOM, plain file"       green '\0357\0273\0277FROM x\nRUN curl --retry 3 url'
  try "COPY << joined"           red   'COPY <\\\n<EOF /x\nhello\nEOF'
  try "cu\\ then rl joined"      red   'RUN cu\\\nrl -o x url'
  try "continued, spaces kept"   green 'RUN curl -fsSL \\\n    --retry 3 -o x url'
  try "continued, no space"    red   'RUN curl -fsSL\\\n--retry 3 -o x url'
  # continuation as BuildKit reads it: an odd final backslash only
  try "ENV two backslashes"      red   'ENV A=x\\\\\nRUN curl -fsSL url'
  try "ENV three backslashes"    red   'ENV A=x\\\\\\\nRUN curl -fsSL url'
  try "LABEL two backslashes"    green 'LABEL a=b\\\\\nRUN curl --retry 3 url'
  try "ENV one backslash joins"  green 'ENV A=x\\\nRUN curl -fsSL url'
  # E38: the payload of a here-document is never read; symlinked directories; appended redirection target
  trymsg "COPY heredoc message"  "here-document in COPY is not read" "curl without --retry" 'COPY <<EOF /example.txt\nRUN curl -fsSL url\nEOF'
  trymsg "RUN heredoc message"   "the character <" "curl without --retry" 'RUN <<EOF\nRUN curl -fsSL url\nEOF'
  try "append target curl"       red   'RUN echo x >> curl'
  sdir3="$(mktemp -d)"; ext3="$(mktemp -d)"; printf 'FROM x\nRUN curl url\n' > "$ext3/Dockerfile"; printf 'FROM x\nRUN curl --retry 3 url\n' > "$sdir3/Dockerfile"
  ln -s "$ext3" "$sdir3/sub" 2> /dev/null
  if [ -L "$sdir3/sub" ]; then
    if scan "$sdir3" > /dev/null; then echo "exporters: check-curl-retry selftest 'symlinked subdirectory': expected a failure"; fails=1; fi
  fi
  rm -rf "$sdir3" "$ext3"
  # a newline in a path would split the line-based loops: red (only where the file system allows such a name)
  nl="$(printf '\nx')"; nl="${nl%x}"
  sdir4="$(mktemp -d)"; ext4="$(mktemp -d)"; printf 'FROM x\nRUN curl --retry 3 url\n' > "$sdir4/Dockerfile"
  ln -s "$ext4" "$sdir4/sub${nl}line" 2> /dev/null
  if [ -L "$sdir4/sub${nl}line" ]; then
    if scan "$sdir4" > /dev/null; then echo "exporters: check-curl-retry selftest 'newline in a symlink name': expected a failure"; fails=1; fi
  fi
  rm -f "$sdir4/sub${nl}line"; mkdir "$sdir4/a${nl}b" 2> /dev/null
  if [ -d "$sdir4/a${nl}b" ]; then
    if scan "$sdir4" > /dev/null; then echo "exporters: check-curl-retry selftest 'newline in a directory name': expected a failure"; fails=1; fi
  fi
  rm -rf "$sdir4" "$ext4"
  # E39: an argument that can expand to an option (ARG OPT=--retry; a file named --retry)
  try "expansion hides retry 0"  red   'RUN curl --retry 1 "$OPT" 0 https://example.test/file'
  try "unquoted variable arg"    red   'RUN curl --retry 3 $OPT url'
  try "glob argument"            red   'RUN curl --retry 3 * url'
  try "braced variable arg"      red   'RUN curl --retry 3 "${OPT}" url'
  try "variable as -o value"     green 'RUN curl --retry 3 -o "${DEST}" https://example.test/f'
  try "variable inside the url"  green 'RUN curl --retry 3 "https://example.test/${V}/f"'
  try "real download shape"      green 'RUN curl -fsSL --retry 3 -o /tmp/x "https://a/${V}/b"'
  # E40: an unquoted * anywhere in a curl word (a consumed value too) can expand to an option
  try "glob as -o value"         red   'RUN curl --retry 1 -o * https://example.test/f'
  try "glob as cluster value"    red   'RUN curl --retry 3 -fsSLo * url'
  try "glob as --output value"   red   'RUN curl --retry 3 --output * url'
  try "glob in --output=*"       red   'RUN curl --retry 3 --output=* url'
  try "glob attached to -o"      red   'RUN curl --retry 3 -o* url'
  try "glob in a path value"     red   'RUN curl --retry 3 -o x/* url'
  try "variable as -o value"     green 'RUN curl --retry 3 -o "${DEST}" url'
  try "quoted glob is literal"   green "RUN curl --retry 3 -o ${sqt}*${sqt} url"
  try "plain -o value"           green 'RUN curl --retry 3 -o /tmp/x url'
  try "glob as --retry value"    red   'RUN curl --retry * --retry 3 url'
  try "glob in --retry=*"        red   'RUN curl --retry=* --retry 3 url'
  try "quoted glob, -o value"    green "RUN curl --retry 3 -o ${sqt}*${sqt} url"
  # a Dockerfile that is not a regular file is red (only where ln -s makes a symlink)
  sdir="$(mktemp -d)"; printf 'FROM x\n' > "$sdir/Recipe"
  if ln -s Recipe "$sdir/Dockerfile" 2> /dev/null && [ -L "$sdir/Dockerfile" ]; then
    if scan "$sdir" > /dev/null; then echo "exporters: check-curl-retry selftest 'symlinked Dockerfile': expected a failure"; fails=1; fi
  fi
  if [ -L "$sdir/Dockerfile" ]; then
    real="$(mktemp -d)"; printf 'FROM x\nRUN curl --retry 3 url\n' > "$real/Dockerfile"; ln -s "$real" "$sdir/rootlink" 2> /dev/null
    if [ -L "$sdir/rootlink" ] && scan "$sdir/rootlink//" > /dev/null; then echo "exporters: check-curl-retry selftest 'symlinked scan root, trailing slashes': expected a failure"; fails=1; fi
    if [ -L "$sdir/rootlink" ] && scan "$sdir/rootlink" > /dev/null; then echo "exporters: check-curl-retry selftest 'symlinked scan root': expected a failure"; fails=1; fi
    rm -rf "$real"
  fi
  rm -rf "$sdir"
  # a scan that cannot read its root, or a file, is not a pass
  rm -f "$tmp/Dockerfile"
  if sh "$0" "$tmp/no-such-dir" > /dev/null 2>&1; then echo "exporters: check-curl-retry selftest 'missing root': expected a failure"; fails=1; fi
  printf 'FROM x\nRUN curl --retry 3 url\n' > "$tmp/Dockerfile"; chmod 000 "$tmp/Dockerfile"
  if [ ! -r "$tmp/Dockerfile" ]; then
    if sh "$0" "$tmp" > /dev/null 2>&1; then echo "exporters: check-curl-retry selftest 'unreadable Dockerfile': expected a failure"; fails=1; fi
  fi
  chmod 644 "$tmp/Dockerfile"
  rm -rf "$tmp"
  exit $fails
fi

scan "${1:-.}"
