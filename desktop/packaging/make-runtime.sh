#!/bin/sh
# The jlink'd Java runtime of the packages (task D3; DECISIONS.md #16, docs/desktop.md 14.3).
# Runs in the JDK image of the backend (eclipse-temurin 27.0.1.1_4) as a plain Linux container, with no
# network; the JDK that does the work is the Zulu one of cache/jdk-linux:
#   /build   the lane's build folder (read-write): the backend app in stage/backend-app, the
#            Windows JDK's jmods in cache/jdk-windows (packaging/stage.mjs fetch)
#
# The module list is what jdeps finds in the application's jars plus a short list of modules that the
# libraries load by name (reflection and the service loader), which no static analysis sees. The
# Windows runtime is made from Linux with the jmods of the Windows JDK (Azul Zulu 27.0.1.1, the same
# OpenJDK update as Temurin; Temurin 27 ships no jmods): jlink reads the target platform from them. Both
# runtimes get the same modules.
set -eu

APP=/build/stage/backend-app
OUT=/build/stage
JDK=$(echo /build/cache/jdk-linux/*)
JMODS_WINDOWS=$(echo /build/cache/jdk-windows/*/jmods)
PATH="$JDK/bin:$PATH"
export PATH

if [ ! -f "$APP/quarkus-run.jar" ]; then
  echo "make-runtime: $APP/quarkus-run.jar is missing: build the backend first" >&2
  exit 2
fi
if [ ! -f "$JDK/jmods/java.base.jmod" ]; then
  echo "make-runtime: the Linux JDK is missing: run stage.mjs fetch first" >&2
  exit 2
fi
if [ ! -f "$JMODS_WINDOWS/java.base.jmod" ]; then
  echo "make-runtime: the Windows JDK's jmods are missing: run stage.mjs fetch first" >&2
  exit 2
fi

java -version 2>&1 | head -1

# 1. What the application uses, followed through every jar of the fast-jar (-R) as a class path: handing
#    the library jars to jdeps as modules fails on their module descriptors (a jar that requires a module
#    that is not there). --multi-release 27 reads the version-specific classes; missing dependencies
#    (optional libraries that are not shipped) are ignored, as at run time.
CLASS_PATH=$(find "$APP" -name '*.jar' | sort | tr '\n' ':' | sed 's/:$//')
# shellcheck disable=SC2086
DETECTED=$(jdeps -R --multi-release 27 --ignore-missing-deps --print-module-deps --class-path "$CLASS_PATH" "$APP/quarkus-run.jar" $APP/app/*.jar)
echo "jdeps: $DETECTED"

# 2. Modules that are loaded by name or as services at run time (checked by the packaged smoke run):
#    jdk.unsupported (sun.misc.Unsafe: Netty, Quarkus), jdk.crypto.ec and jdk.crypto.cryptoki (TLS
#    to the AI endpoint), jdk.zipfs (zip file systems), jdk.naming.dns (DNS name resolution through
#    JNDI), java.management and jdk.management (JMX beans of the JVM and of Quarkus), java.sql and
#    java.naming (JDBC), java.net.http (the AI client), java.security.jgss and java.security.sasl
#    (the PostgreSQL JDBC driver's optional authentication), jdk.charsets (non-UTF-8 zip entry names and
#    file names are decoded through the extended charsets), jdk.localedata (formatting and parsing for
#    languages other than English), jdk.net (extended socket options of the HTTP stack).
#    jdk.httpserver is not needed.
EXTRA="jdk.unsupported,jdk.crypto.ec,jdk.crypto.cryptoki,jdk.zipfs,jdk.naming.dns,java.management,jdk.management,java.sql,java.naming,java.net.http,java.security.jgss,java.security.sasl,java.logging,java.xml,jdk.charsets,jdk.localedata,jdk.net"
[ -n "$DETECTED" ] || { echo "make-runtime: jdeps found no modules" >&2; exit 3; }
MODULES=$(printf '%s,%s' "$DETECTED" "$EXTRA" | tr ',' '\n' | grep -v '^$' | sort -u | tr '\n' ',' | sed 's/,$//')
echo "modules: $MODULES"

link() {
  platform=$1
  module_path=$2
  target="$OUT/jre-$platform"
  rm -rf "$target"
  jlink --module-path "$module_path" --add-modules "$MODULES" \
    --strip-debug --no-header-files --no-man-pages --compress zip-6 \
    --output "$target"
  echo "jlink: $platform runtime $(du -sm "$target" | cut -f1) MB"
}

link linux "$JDK/jmods"
link windows "$JMODS_WINDOWS"

printf '%s\n' "$MODULES" > "$OUT/jre-modules.txt"
"$OUT/jre-linux/bin/java" --list-modules | sed 's/@.*//' | sort > "$OUT/jre-linux-modules.txt"
echo "done"
