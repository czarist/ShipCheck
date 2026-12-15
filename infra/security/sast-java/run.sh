#!/bin/sh
# SpotBugs + Find Security Bugs over a folder of classes or a jar; the XML report goes to stdout and nothing
# else does (SpotBugs writes its progress to stderr). Runs as an unprivileged user on a read-only root:
# the report is written to /tmp and copied out.
#
#   run.sh                       the backend's app/ folder of the fast-jar, libraries as auxiliary classpath
#   run.sh --selftest <dir>      compiles every .java file under <dir> (JDK 27) and analyzes the result
set -eu

OUT=/tmp/spotbugs.xml
AUX=$(find /scan/lib -name '*.jar' | sort | tr '\n' ':')

if [ "${1:-}" = "--selftest" ]; then
  mkdir -p /tmp/classes
  # shellcheck disable=SC2046
  javac --release 27 -d /tmp/classes $(find "$2" -name '*.java')
  TARGET=/tmp/classes
else
  TARGET=/scan/app
fi

"$SPOTBUGS_HOME/bin/spotbugs" -textui -effort:max -low \
  -pluginList /opt/findsecbugs-plugin.jar \
  -include /opt/shipcheck/include.xml \
  -auxclasspath "$AUX" \
  -xml:withMessages -output "$OUT" "$TARGET" >&2
cat "$OUT"
