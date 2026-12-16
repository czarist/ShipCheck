#!/bin/sh
# Entry point of the backend build container (backend/docker-compose.backend.yml, service backend-test).
#
# Copies the backend sources from the read-only mount /src into the build volume /work and runs
# Maven there, so the container never writes to the repository and never depends on the uid that
# owns the bind mount. Only pom.xml, src/ and .mvn/ are copied; /work/target is kept between runs so
# compilation stays incremental.
#
#   verify     every layer (unit, integration, functional, acceptance, process tests), then the coverage gate
#   coverage   the layers that run in the Quarkus test JVM, then the coverage gate (no process tests)
#   layer      Maven verify with the given options and no coverage gate (one layer: -Dgroups=<tag>)
#   licenses   the dependency inventory of what ships, on stdout and nothing else (infra/README.md)
#   <other>    handed to Maven as it is
set -eu

cd /work
rm -rf /work/src /work/pom.xml /work/.mvn
# .mvn/maven.config: resolver retry for Maven Central 429/5xx (B12d); Maven reads it from the project folder.
cp -a /src/pom.xml /src/src /src/.mvn /work/

MVN="mvn --batch-mode --no-transfer-progress"
# Coverage of the plain tests (JaCoCo agent) and of the Quarkus tests (quarkus-jacoco) is merged
# into one report; old data never leaks into a new run.
MERGE="org.jacoco:jacoco-maven-plugin:merge@merge org.jacoco:jacoco-maven-plugin:report@report"
GATE="java -cp target/test-classes io.shipcheck.backend.tooling.CoverageGate target/site/jacoco/jacoco.xml"
clean_coverage() {
  rm -rf target/jacoco.exec target/jacoco-quarkus.exec target/jacoco-merged.exec target/jacoco-report target/site/jacoco
}

command="${1:-}"
case "$command" in
  verify)
    shift
    clean_coverage
    $MVN verify $MERGE "$@"
    exec $GATE
    ;;
  coverage)
    shift
    clean_coverage
    $MVN test $MERGE "$@"
    exec $GATE
    ;;
  layer)
    shift
    exec $MVN verify "$@"
    ;;
  licenses)
    # Maven talks to stderr here: stdout is the inventory only.
    $MVN --quiet test-compile org.cyclonedx:cyclonedx-maven-plugin:makeBom >&2
    exec java -cp target/test-classes io.shipcheck.backend.tooling.Inventory target/bom.xml
    ;;
  *)
    exec $MVN "$@"
    ;;
esac
