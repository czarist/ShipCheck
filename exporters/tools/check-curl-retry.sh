#!/bin/sh
# E34, E36: every `curl` invocation in a Dockerfile under the given root (default: the exporters folder) must carry an
# effective `--retry N` option. The Unreal image downloaded doctest without it and a transient HTTP 503 failed CI twice.
#   check-curl-retry.sh [root]   scan; prints each offender, exits 1 if any, also when the scan itself was incomplete
#                                (find failed, a Dockerfile could not be read)
#   check-curl-retry.sh selftest plants Dockerfiles and requires each verdict (red and green); exits 1 on a wrong one
# How a line is read. Backslash continuations are joined (comment and blank lines inside one are dropped, as Docker
# does). The instruction name is case-insensitive (`run`, `Run`; `ONBUILD` is stripped) and `RUN --flag=x ...` flags are
# removed, so the normalized command is what is tokenized. The command is split into words by a small shell tokenizer
# (single and double quotes and backslash escapes respected; an unquoted # at the start of a word starts a comment). An
# unquoted ; & | ( ) or backtick ends a command, so `$( ... )` and backtick substitutions start one too; inside double
# quotes `$( ... )` and backticks are scanned as commands of their own, in single quotes they are literal.
# In a command, the leading words RUN, if, then, do, else, elif, while, until, !, {, time and NAME=value words are
# skipped. The wrappers env, sudo, timeout, exec, command and nohup are followed: their known options (and values) are
# consumed (env -i -0 -v -u NAME -C DIR --, sudo -n -E -H -S -b -P ... -u USER -g GROUP --, timeout -k D -s SIG -v
# --foreground --preserve-status, then the duration word); exec, command and nohup take no options. Any other wrapper
# option is red ("wrapper option not known to this check"), so is `env -S`. When the next word is curl (or a path ending
# in /curl), the command needs `--retry N` or `--retry=N` as its own words with N a positive integer; curl uses the
# LAST --retry, so `--retry 3 --retry 0` is red and `--retry 0 --retry 3` is green. --retry-delay, --retry-all-errors
# and the like do not count. A package list such as `apt-get install ... curl unzip` starts with another word and is
# not a curl invocation.
# A curl option that takes a value consumes the next word, so that word is never read as --retry (`curl -o --retry 3
# url` has no retry): short letters oHduAeXwTFmCrxKbczEUYy (a cluster whose last letter is one of them consumes the next
# word, `-ofile` carries its value), long options in the longval list, and `--opt=value` consumes nothing.
# The check FAILS CLOSED: two lists are known, value-taking options (shortval, longval) and boolean flags (shortbool,
# longbool). Any curl option in neither list, long or one letter of a short cluster, makes that curl red with "curl option
# not known to this check", even when --retry is present, because the check cannot tell which word is a value. A new
# option is added to one of the two lists. The lists are NOT curl full list of options; extend them when a Dockerfile
# uses another one.
# JSON exec-form RUN (also after --mount style flags): `["sh", "-c", "..."]` (sh, bash, dash, ash, zsh) has its command
# string scanned like a shell form; red ("exec-form RUN with curl is not checked") when the first element is curl, or a
# wrapper and any element is curl; `RUN ["echo", "curl"]` is green. A JSON element with an escaped quote is not parsed.
# Here-documents: the rule picked is the simplest one, any unquoted `<<` in a RUN line is red ("here-document in RUN is
# not checked"); the lines of a body are scanned like any other line.
# Shell form `sh|bash|dash|ash|zsh ... -c STRING` (also after wrappers) has STRING scanned like a command. `eval`, `xargs`,
# `parallel`, `watch` and `find ... -exec|-execdir|-ok|-okdir` with a later word curl are red ("curl run through <name> is
# not checked").
# Not handled: a
# variable used as the command (`$CURL`), curl reached through an alias or a script, and the escaped quote inside a
# JSON exec-form element.

scan() {
  list="$(mktemp)"; raw="$(mktemp)"
  bad=0
  find "$1" -type f -name 'Dockerfile*' > "$raw" || bad=1
  sort "$raw" > "$list" || bad=1
  while IFS= read -r f; do
    out="$(awk '
      function unk(o) { print FILENAME ": curl option not known to this check: " o "; add it to the lists in tools/check-curl-retry.sh" }
      function unkw(o) { print FILENAME ": wrapper option not known to this check: " o "; add it to the lists in tools/check-curl-retry.sh" }
      function endword() { if (inw) { nw++; w[nw] = buf; buf = ""; inw = 0 } }
      function wopts(kind, k,   a, o, j, c, lastv) {
        while (k <= nw && w[k] ~ /^-/) {
          a = w[k]
          if (a == "--") return k + 1
          if (a == "-") { k++; continue }
          if (a ~ /^--/) {
            o = substr(a, 3); sub(/=.*/, "", o)
            if ((kind ":" o) in wlb) { k++; continue }
            if ((kind ":" o) in wlv) { if (a ~ /=/) k++; else k += 2; continue }
            unkw(a); return -1
          }
          lastv = 0
          for (j = 2; j <= length(a); j++) {
            c = substr(a, j, 1)
            if (index(wsv[kind], c) > 0) { if (j == length(a)) lastv = 1; break }
            if (index(wsb[kind], c) == 0) { unkw("-" c); return -1 }
          }
          k += 1 + lastv
        }
        return k
      }
      function endcmd(   k, i, j, c, o, v, ok, txt, skipv, kind, base, hasx) {
        endword()
        if (nw > 0) {
          k = 1
          while (k > 0 && k <= nw) {
            if (w[k] == "env" || w[k] == "sudo" || w[k] == "timeout" || w[k] == "exec" || w[k] == "command" || w[k] == "nohup") {
              kind = w[k]; k = wopts(kind, k + 1)
              if (k > 0 && kind == "timeout") k++
            }
            else if ((w[k] in skip) || w[k] ~ /^[A-Za-z_][A-Za-z0-9_]*=/) k++
            else break
          }
          if (k > 0 && k <= nw) {
            base = w[k]; sub(/^.*\//, "", base)
            if (base ~ /^(sh|bash|dash|ash|zsh)$/) {
              for (j = k + 1; j < nw; j++) if (w[j] ~ /^-[A-Za-z]*c$/) { np++; pend[np] = w[j + 1]; break }
            } else if (base ~ /^(eval|xargs|find|parallel|watch)$/) {
              hasx = (base != "find")
              for (j = k + 1; j <= nw; j++) if (w[j] ~ /^-(exec|execdir|ok|okdir)$/) hasx = 1
              if (hasx) for (j = k + 1; j <= nw; j++) if (w[j] == "curl" || w[j] ~ /\/curl$/) { print FILENAME ": curl run through " base " is not checked"; break }
            }
          }
          if (k > 0 && k <= nw && (w[k] == "curl" || w[k] ~ /\/curl$/)) {
            ok = 0; txt = ""
            skipv = 0
            for (i = k; i <= nw; i++) {
              txt = txt " " w[i]
              if (i == k) continue
              if (skipv) { skipv = 0; continue }
              if (w[i] ~ /^--retry=/) { v = substr(w[i], 9); ok = (v ~ /^[0-9]+$/ && v + 0 > 0); continue }
              if (w[i] == "--retry") { v = w[i + 1]; ok = (v ~ /^[0-9]+$/ && v + 0 > 0); i++; txt = txt " " w[i]; continue }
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
      function tok(text, isrun,   q, p, L, c, d, depth, st, e, inner) {
        q = ""; buf = ""; inw = 0; nw = 0; L = length(text)
        for (p = 1; p <= L; p++) {
          c = substr(text, p, 1)
          if (q != "") {
            if (c == q) q = ""
            else if (q == dq && c == "\\") { buf = buf substr(text, p + 1, 1); p++ }
            else if (q == dq && c == "$" && substr(text, p + 1, 1) == "(") {
              depth = 1; st = p + 2
              for (p = st; p <= L && depth > 0; p++) { d = substr(text, p, 1); if (d == "(") depth++; else if (d == ")") depth-- }
              if (depth == 0) { inner = substr(text, st, p - 1 - st); p = p - 1 } else { inner = substr(text, st); p = L }
              np++; pend[np] = inner
            }
            else if (q == dq && c == bq) {
              st = p + 1; e = index(substr(text, st), bq)
              if (e == 0) { inner = substr(text, st); p = L } else { inner = substr(text, st, e - 1); p = st + e - 1 }
              np++; pend[np] = inner
            }
            else buf = buf c
            continue
          }
          if (c == "\\") { buf = buf substr(text, p + 1, 1); inw = 1; p++; continue }
          if (c == sq || c == dq) { q = c; inw = 1; continue }
          if (c == "#" && !inw) break
          if (c == " " || c == "\t") { endword(); continue }
          if (c == "<" && isrun && substr(text, p + 1, 1) == "<") hd = 1
          if (c == ";" || c == "&" || c == "|" || c == "(" || c == ")" || c == bq) { endcmd(); continue }
          buf = buf c; inw = 1
        }
        endcmd()
      }
      function drain() { while (qi <= np) { tok(pend[qi], 0); qi++ } }
      BEGIN {
        n = split("RUN if then do else elif while until ! { time", sk, " ")
        for (i = 1; i <= n; i++) skip[sk[i]] = 1
        shortval = "oHduAeXwTFmCrxKbczEUYy"
        shortbool = "fsSLkvIiOJgNq#46"
        n = split("fail fail-with-body silent show-error location insecure compressed remote-name remote-header-name create-dirs http1.1 http2 ipv4 ipv6 globoff no-progress-meter verbose head include retry-all-errors retry-connrefused location-trusted", bv, " ")
        for (i = 1; i <= n; i++) longbool[bv[i]] = 1
        n = split("output header data data-ascii data-binary data-raw data-urlencode user user-agent referer request write-out upload-file form form-string max-time connect-timeout retry-delay retry-max-time continue-at range proxy config cookie cookie-jar stderr proto proto-redir cacert capath cert key url output-dir resolve time-cond proxy-user limit-rate interface json", lv, " ")
        for (i = 1; i <= n; i++) longval[lv[i]] = 1
        wsb["env"] = "i0v"; wsv["env"] = "uC"
        wsb["sudo"] = "nEHSbPkKA"; wsv["sudo"] = "ugDprtTUhC"
        wsb["timeout"] = "v"; wsv["timeout"] = "ks"
        n = split("env:ignore-environment env:null env:debug sudo:non-interactive sudo:preserve-env sudo:set-home sudo:stdin sudo:background timeout:preserve-status timeout:foreground timeout:verbose", lb, " ")
        for (i = 1; i <= n; i++) wlb[lb[i]] = 1
        n = split("env:unset env:chdir sudo:user sudo:group sudo:chdir sudo:prompt sudo:role sudo:type sudo:host timeout:kill-after timeout:signal", lw, " ")
        for (i = 1; i <= n; i++) wlv[lw[i]] = 1
        sq = sprintf("%c", 39); dq = sprintf("%c", 34); bq = sprintf("%c", 96)
      }
      /^[ \t]*#/ { next }
      { line = $0
        while (line ~ /\\[ \t]*$/ && (getline nxt) > 0) {
          sub(/\\[ \t]*$/, " ", line)
          while (nxt ~ /^[ \t]*(#.*)?$/ && (getline nxt) > 0) { }
          line = line nxt
        }
        isrun = 0; s = line; t = line; sub(/^[ \t]+/, "", t)
        if (toupper(substr(t, 1, 7)) == "ONBUILD" && substr(t, 8, 1) ~ /[ \t]/) { t = substr(t, 8); sub(/^[ \t]+/, "", t) }
        if (toupper(substr(t, 1, 3)) == "RUN" && substr(t, 4, 1) ~ /[ \t]/) {
          isrun = 1; s = substr(t, 5); sub(/^[ \t]+/, "", s)
          while (s ~ /^--[^ \t]+[ \t]+/) { sub(/^--[^ \t]+[ \t]+/, "", s) }
        }
        np = 0; qi = 1; hd = 0
        if (isrun && s ~ /^\[/) {
          m = split(s, parts, dq); anyc = 0; found = 0
          for (e = 2; e <= m; e += 2) if (parts[e] == "curl" || parts[e] ~ /\/curl$/) anyc = 1
          first = parts[2]
          if (first ~ /^(\/(usr\/)?bin\/)?(sh|bash|dash|ash|zsh)$/) {
            for (e = 4; e <= m; e += 2) if (parts[e] ~ /^-[A-Za-z]*c$/) { np = 1; pend[1] = parts[e + 2]; found = 1; break }
          }
          if (!found && (first == "curl" || first ~ /\/curl$/ || (((first in skip) || first == "env" || first == "sudo" || first == "timeout" || first == "exec" || first == "command" || first == "nohup") && anyc)))
            print FILENAME ": exec-form RUN with curl is not checked; use the shell form"
          drain()
          next
        }
        tok(s, isrun)
        drain()
        if (hd) print FILENAME ": here-document in RUN is not checked; use a script file or a shell form without <<"
      }' "$f")" || bad=1
    if [ -n "$out" ]; then printf '%s\n' "$out"; bad=1; fi
  done < "$list"
  rm -f "$list" "$raw"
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
  # E36
  sqt="'"
  try "env -i wrapper"           red   'RUN env -i curl -fsSL url'
  try "sudo -n wrapper"          red   'RUN sudo -n curl -fsSL url'
  try "timeout -k wrapper"       red   'RUN timeout -k 5 60 curl -fsSL url'
  try "env -i with retry"        green 'RUN env -i curl -fsSL --retry 3 url'
  try "sudo -n with retry"       green 'RUN sudo -n curl -fsSL --retry 3 url'
  try "timeout -k with retry"    green 'RUN timeout -k 5 60 curl -fsSL --retry 3 url'
  try "sudo -u USER --"          green 'RUN sudo -u root -- curl -fsSL --retry 3 url'
  try "env -u NAME"              red   'RUN env -u A curl -fsSL url'
  try "env -S unknown"           red   'RUN env -S x curl --retry 3 url'
  try "sudo unknown option"      red   'RUN sudo -Z curl --retry 3 url'
  try "command -p unknown"       red   'RUN command -p curl --retry 3 url'
  try "last retry 0"             red   'RUN curl --retry 3 --retry 0 -fsSL url'
  try "last retry=0"             red   'RUN curl --retry=3 --retry=0 -fsSL url'
  try "last retry 3"             green 'RUN curl --retry 0 --retry 3 -fsSL url'
  try "comment in continuation"  green 'RUN curl -fsSL \\\n# Retry transient download failures.\n    --retry 3 -o /tmp/header url'
  try "comment in cont, none"    red   'RUN curl -fsSL \\\n# Retry transient download failures.\n    -o /tmp/header url'
  try "lowercase run"            red   'run curl -fsSL url'
  try "mixed-case Run"           red   'Run curl -fsSL url'
  try "lowercase run, retry"     green 'run curl -fsSL --retry 3 url'
  try "exec sh -c curl"          red   'RUN ["sh", "-c", "curl -fsSL url"]'
  try "exec sh -c retry"         green 'RUN ["/bin/sh", "-c", "curl -fsSL --retry 3 url"]'
  try "mount flag, retry"        green 'RUN --mount=type=cache,target=/c curl -fsSL --retry 3 -o /c/x url'
  try "mount flag, none"         red   'RUN --mount=type=cache,target=/c curl -fsSL -o /c/x url'
  try "dq substitution"          red   'RUN x="$(curl -fsSL url)"'
  try "dq substitution, retry"   green 'RUN x="$(curl -fsSL --retry 3 url)"'
  try "dq backtick"              red   'RUN x="`curl -fsSL url`"'
  try "sq is literal"            green "RUN echo ${sqt}\$(curl url)${sqt}"
  try "heredoc RUN"              red   'RUN <<EOF\ncurl -fsSL --retry 3 url\nEOF'
  try "heredoc in shell form"    red   'RUN cat <<EOF > /x\nhello\nEOF'
  try "quoted << is text"        green 'RUN echo "a<<b"'
  try "sh -c single, retry"      green "RUN sh -c ${sqt}curl --retry 3 -o x url${sqt}"
  try "sh -c single, none"       red   "RUN sh -c ${sqt}curl -o x url${sqt}"
  try "bash -c double, none"     red   'RUN bash -c "curl -o x url"'
  try "bash -c double, retry"    green 'RUN bash -c "curl --retry 3 -o x url"'
  try "sudo sh -c, none"         red   "RUN sudo sh -c ${sqt}curl -o x url${sqt}"
  try "eval curl"                red   'RUN eval curl -o x url'
  try "xargs curl"               red   'RUN echo url | xargs curl -o x'
  try "find -exec curl"          red   'RUN find . -exec curl {} \;'
  try "find -name curl"          green 'RUN find . -name curl'
  # a scan that cannot read its root, or a file, is not a pass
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
