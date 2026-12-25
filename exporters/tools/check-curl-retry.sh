#!/bin/sh
# E34, E36: every `curl` command in a RUN instruction of a Dockerfile under the given root (default: the exporters folder)
# must carry an effective `--retry N` option. The Unreal image downloaded doctest without it and a transient HTTP 503
# failed CI twice.
#   check-curl-retry.sh [root]   scan; prints each offender, exits 1 if any, also when the scan itself was incomplete
#                                (find failed, a Dockerfile could not be read)
#   check-curl-retry.sh selftest plants Dockerfiles and requires each verdict (red and green); exits 1 on a wrong one
#
# Design: FAIL CLOSED ON AN ALLOWLISTED PLAIN FORM. Shell grammar is too wide to parse safely, so a RUN that mentions curl
# is read only when it is written in a small plain form; anything else is red BY DESIGN, never guessed.
#
# What is scanned. Only RUN instructions (any case, `ONBUILD RUN` included, `--flag=value` words such as `--mount=...`
# stripped from the start). Backslash continuations are joined; comment and blank lines inside one are dropped, as Docker
# does. A here-document body (the lines up to its delimiter) belongs to its RUN. LABEL, ENV, CMD, ENTRYPOINT and every
# other instruction are never scanned.
# Trigger. A RUN is in scope when its joined text contains `curl` as a whole word, regex
# (^|[^A-Za-z0-9_])curl([^A-Za-z0-9_]|$), anywhere (quotes, JSON, a URL). A RUN out of scope is never red.
# The plain form. An in-scope RUN must be: shell form (not JSON); separators && || ; | only; words made of
# [A-Za-z0-9_./:=@%+,~^*-] (the * is allowed for `rm -rf /var/lib/apt/lists/*`), double-quoted strings whose only special
# content is $NAME or ${NAME} (no $(, backtick or backslash), and single-quoted literals. Nothing else: no $( or
# backtick, < > << ( ) { } ! # a single &, or a backslash outside a continuation. Otherwise it is red:
# "RUN with curl is not in the plain form this check reads: <reason>".
# Inside the plain form. The RUN is split into simple commands at the separators. In each, the word curl (or */curl, after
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
# The trigger also reads through quotes, backslashes and JSON \n \t escapes (`c\url`, `cu''rl`), and any JSON exec form with \u,
# so a command written that way is scanned, not skipped. Not seen: curl built from variables (`cu${x}rl`).
# Known limit by design: a download written in any other form must be rewritten in the plain form (or moved to a script).

scan() {
  list="$(mktemp)"; raw="$(mktemp)"
  bad=0
  find "$1" -type f -name 'Dockerfile*' > "$raw" || bad=1
  sort "$raw" > "$list" || bad=1
  while IFS= read -r f; do
    out="$(awk '
      function red(why) { print FILENAME ": RUN with curl is not in the plain form this check reads: " why }
      function unk(o) { print FILENAME ": curl option not known to this check: " o "; add it to the lists in tools/check-curl-retry.sh" }
      function hasc(x) { return x ~ "(^|[^A-Za-z0-9_])curl([^A-Za-z0-9_]|$)" }
      function addword() { if (inw) { N[nc]++; W[nc, N[nc]] = buf; Q[nc, N[nc]] = wq; buf = ""; inw = 0; wq = 0 } }
      function newcmd() { addword(); nc++; N[nc] = 0 }
      # returns "" when text is in the plain form (commands left in N, W, Q), else the reason
      function plain(text,   p, L, c, d, e, rest) {
        split("", N); split("", W); split("", Q)
        nc = 1; N[1] = 0; buf = ""; inw = 0; wq = 0; L = length(text)
        for (p = 1; p <= L; p++) {
          c = substr(text, p, 1)
          if (c == " " || c == "\t") { addword(); continue }
          if (c == ";") { newcmd(); continue }
          if (c == "&") { if (substr(text, p + 1, 1) == "&") { p++; newcmd(); continue } return "a single &" }
          if (c == "|") { if (substr(text, p + 1, 1) == "|") p++; newcmd(); continue }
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
              if (d == "\n") return "a newline"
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
          if (index(allowed, c) > 0) { buf = buf c; inw = 1; continue }
          if (c == "\n") return "a newline"
          return "the character " c
        }
        addword()
        return ""
      }
      # the delimiter of the first unquoted here-document opener (a word starting with << or <<-), or ""
      function heredelim(text,   p, L, c, q, prev, d, st, ws) {
        L = length(text); q = ""; prev = " "
        for (p = 1; p <= L; p++) {
          c = substr(text, p, 1)
          if (q != "") { if (c == "\\" && q == dq) p++; else if (c == q) q = ""; prev = c; continue }
          if (c == "\\") { p++; prev = "x"; continue }
          if (c == sq || c == dq) { q = c; prev = c; continue }
          if (c == "<" && substr(text, p + 1, 1) == "<" && (prev == " " || prev == "\t" || prev == ";" || prev == "|" || prev == "&")) {
            p += 2; if (substr(text, p, 1) == "-") p++
            while (substr(text, p, 1) == " " || substr(text, p, 1) == "\t") p++
            d = ""
            while (p <= L) {
              c = substr(text, p, 1)
              if (c == " " || c == "\t" || c == ";" || c == "|" || c == "&" || c == "\n") break
              if (c != sq && c != dq) d = d c
              p++
            }
            return d
          }
          prev = c
        }
        return ""
      }
      function hasword(c, x,   i) { for (i = 2; i <= N[c]; i++) if (W[c, i] == x) return 1; return 0 }
      function evalcmds(   c, n, first, i, j, k, ok, v, o, wd, txt, skipv, isinst) {
        for (c = 1; c <= nc; c++) {
          n = N[c]; if (n == 0) continue
          first = W[c, 1]
          if (first == "curl" || first ~ /\/curl$/) {
            for (i = 2; i <= n; i++) if (hasc(W[c, i])) { print FILENAME ": curl used other than as a command or a package name: " substr(W[c, i], 1, 60); return }
            ok = 0; txt = ""; skipv = 0
            for (i = 1; i <= n; i++) {
              wd = W[c, i]; txt = txt " " wd
              if (i == 1) continue
              if (skipv) { skipv = 0; continue }
              if (wd ~ /^--retry=/) { v = substr(wd, 9); ok = (!Q[c, i] && v ~ /^[1-9][0-9]*$/); continue }
              if (wd == "--retry") { v = W[c, i + 1]; ok = (!Q[c, i] && !Q[c, i + 1] && v ~ /^[1-9][0-9]*$/); i++; txt = txt " " W[c, i]; continue }
              if (wd ~ /^--/) {
                o = substr(wd, 3); sub(/=.*/, "", o)
                if (o in longval) { if (wd !~ /=/) skipv = 1 }
                else if (!(o in longbool)) unk(wd)
                continue
              }
              if (wd ~ /^-[^-]/) {
                for (j = 2; j <= length(wd); j++) {
                  k = substr(wd, j, 1)
                  if (index(shortval, k) > 0) { if (j == length(wd)) skipv = 1; break }
                  if (index(shortbool, k) == 0) { unk("-" k); break }
                }
              }
            }
            if (!ok) print FILENAME ": curl without --retry:" substr(txt, 1, 100)
          } else {
            isinst = ((first ~ /^(apt-get|apt|dnf|yum|microdnf)$/ && hasword(c, "install")) || (first == "apk" && hasword(c, "add")))
            for (i = 1; i <= n; i++) {
              if (!hasc(W[c, i])) continue
              if (isinst && i > 1 && W[c, i] ~ "^curl(=[A-Za-z0-9_.:+~-]+)?$") continue
              print FILENAME ": curl used other than as a command or a package name: " substr(W[c, i], 1, 60); return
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
      }
      /^[ \t]*#/ { next }
      { line = $0
        while (line ~ /\\[ \t]*$/ && (getline nxt) > 0) {
          sub(/\\[ \t]*$/, " ", line)
          while (nxt ~ /^[ \t]*(#.*)?$/ && (getline nxt) > 0) { }
          line = line nxt
        }
        t = line; sub(/^[ \t]+/, "", t)
        if (toupper(substr(t, 1, 7)) == "ONBUILD" && substr(t, 8, 1) ~ /[ \t]/) { t = substr(t, 8); sub(/^[ \t]+/, "", t) }
        if (!(toupper(substr(t, 1, 3)) == "RUN" && substr(t, 4, 1) ~ /[ \t]/)) next
        t = substr(t, 5); sub(/^[ \t]+/, "", t)
        delim = heredelim(t)
        if (delim != "") {
          while ((getline l) > 0) { t = t "\n" l; ll = l; sub(/^\t+/, "", ll); if (ll == delim) break }
        }
        t2 = t; gsub("[" sq dq bq "$\\\\]", "", t2)
        t3 = t; gsub(/\\[nrt]/, " ", t3)
        if (!hasc(t) && !hasc(t2) && !hasc(t3) && !(t ~ /^\[/ && t ~ /\\u/)) next
        s = t
        while (s ~ /^--[^ \t]+[ \t]+/) { sub(/^--[^ \t]+[ \t]+/, "", s) }
        if (s ~ /^\[/) { red("JSON exec form"); next }
        why = plain(s)
        if (why != "") { red(why); next }
        evalcmds()
      }' "$f")" || bad=1
    if [ -n "$out" ]; then printf '%s\n' "$out"; bad=1; fi
  done < "$list"
  rm -f "$list" "$raw"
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
  try "exec form without curl"   green 'RUN ["echo", "hello"]'
  try "exec heredoc in sh -c"    red   'RUN ["sh", "-c", "cat <<EOF\\ncurl -o x url\\nEOF"]'
  # here-documents: the body belongs to its RUN
  try "heredoc RUN"              red   'RUN <<EOF\ncurl -fsSL --retry 3 url\nEOF'
  try "heredoc without curl"     green 'RUN cat <<EOF > /x\nhello\nEOF'
  try "<<1 delimiter, curl"      red   'RUN <<1\ncurl -fsSL url\n1'
  try "<<1 delimiter, no curl"   green 'RUN <<1\necho hi\n1'
  try "quoted << then retry ok"  green 'RUN echo "a<<b"\nRUN curl --retry 3 url'
  try "quoted << then no retry"  red   'RUN echo "a<<b"\nRUN curl url'
  try "<<'EOF' quoted delim"   red   "RUN cat <<${sqt}EOF${sqt}\ncurl -o x url\nEOF"
  try "quoted << is text"        green 'RUN echo "a<<b"'
  # curl written so that the whole-word trigger does not see it
  try "backslash in the name"    red   'RUN c\\url -o x url'
  try "cu\\rl shell escape"     red   'RUN cu\\rl -fsSL url'
  try "quotes in the name"       red   "RUN cu${sqt}${sqt}rl -fsSL url"
  try "quotes in the name, retry" green "RUN cu${sqt}${sqt}rl -fsSL --retry 3 url"
  try "json unicode escape"      red   'RUN ["c\\u0075rl", "x"]'
  # the six findings of the review of PR #35
  try "sh -ce"                   red   "RUN sh -ce ${sqt}curl -fsSL url${sqt}"
  try "exec sh -ce"              red   'RUN ["sh", "-ce", "curl -fsSL url"]'
  try "quoting inside \$(...)"   red   "RUN echo \"\$(printf ${sqt}(${sqt})\" && curl url"
  try "retry built by subst"     red   'RUN curl --retry"$(printf %s -delay)" 3 url'
  try "heredoc inside sh -c"     red   "RUN sh -c ${sqt}cat <<EOF; curl url${sqt}"
  try "exec string with \\\\n"   red   'RUN ["sh", "-c", "true\\ncurl -o x url"]'
  try "exec string with \\\\t"   red   'RUN ["sh", "-c", "curl\\t-o x url"]'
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
