# Static analysis of the backend (task X6): SpotBugs with the Find Security Bugs plugin, run over the
# classes of the backend's own fast-jar (app/) with its libraries as the auxiliary class path.
#
# The base is the JDK image of the backend build (docs/testing.md "Tools"); the JDK, not the JRE, so that
# `make security-selftest` can compile a vulnerable class and prove the analysis finds it. The application
# comes from `shipcheck-backend:dev`, the image of the `backend` service that `make security-sast-java` builds
# just before this one (the lane's own Dockerfile, BuildKit cache), so the scan is always of the current
# sources and a stale image cannot pass for them. It is read from the local image store: nothing is pulled.
#
# SpotBugs: LGPL-2.1-or-later. Find Security Bugs: LGPL-3.0. Both are tools run in a container, never
# linked into or shipped with ShipCheck. The versions and digests are pinned: the downloads are checked
# with SHA-256 (the tarball digest equals the one GitHub shows for the release asset; the plugin's SHA-1
# equals the one Maven Central publishes).

FROM shipcheck-backend:dev AS app

FROM eclipse-temurin:27.0.1.1_4-jdk-resolute@sha256:3240edc68020ae7017f807988f1cae752b5d083879a351c1f28dc6b270a084a2

ARG SPOTBUGS_VERSION=4.10.5
ARG SPOTBUGS_SHA256=cce3244900cc215ccd9f5a8db29ed9468fc47824faf662f4fad005343d96007e
ARG FINDSECBUGS_VERSION=1.14.0
ARG FINDSECBUGS_SHA256=6fa340344fa433ff46c2985dab1010e8bc739f9395c983594a5240095e92abc8

# Downloads go through Fetch.java, a single-file Java program (the JDK is the only tool of the base image):
# retry with backoff, mirrors, pinned SHA-256 on the bytes kept. `ADD --checksum` has no retry, and Maven Central
# answers GitHub runners with HTTP 429 now and then (task X6e).
COPY Fetch.java /opt/Fetch.java

RUN set -eux; \
    java /opt/Fetch.java "${SPOTBUGS_SHA256}" /tmp/spotbugs.tgz \
        "https://github.com/spotbugs/spotbugs/releases/download/${SPOTBUGS_VERSION}/spotbugs-${SPOTBUGS_VERSION}.tgz"; \
    java /opt/Fetch.java "${FINDSECBUGS_SHA256}" /opt/findsecbugs-plugin.jar \
        "https://repo1.maven.org/maven2/com/h3xstream/findsecbugs/findsecbugs-plugin/${FINDSECBUGS_VERSION}/findsecbugs-plugin-${FINDSECBUGS_VERSION}.jar" \
        "https://repo.maven.apache.org/maven2/com/h3xstream/findsecbugs/findsecbugs-plugin/${FINDSECBUGS_VERSION}/findsecbugs-plugin-${FINDSECBUGS_VERSION}.jar" \
        "https://maven-central.storage-download.googleapis.com/maven2/com/h3xstream/findsecbugs/findsecbugs-plugin/${FINDSECBUGS_VERSION}/findsecbugs-plugin-${FINDSECBUGS_VERSION}.jar"; \
    chmod 0444 /opt/findsecbugs-plugin.jar; \
    mkdir -p /opt/spotbugs; \
    tar -xzf /tmp/spotbugs.tgz -C /opt/spotbugs --strip-components=1; \
    rm /tmp/spotbugs.tgz; \
    chmod -R a+rX /opt/spotbugs

COPY --from=app /app/app /scan/app
COPY --from=app /app/lib /scan/lib

# run.sh and the filter are mounted at run time (docker-compose.security.yml), so changing them never
# rebuilds the image.
ENV SPOTBUGS_HOME=/opt/spotbugs HOME=/tmp
WORKDIR /scan
