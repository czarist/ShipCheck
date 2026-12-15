# Backend images (lane B). JDK 27.0.1.1 (DECISIONS.md #6) and Maven, nothing else baked in: Quarkus, the
# JDBC driver, Flyway and every other library come from Maven Central through the pom.
#
#   build-tools  JDK + Maven for `make test-backend`; the sources are mounted at run time, the Maven cache
#                lives in the named volume mounted at /home/build/.m2 (backend/docker-compose.backend.yml)
#   package      the application built from pom.xml and src/ (fast-jar)
#   runtime      JRE + the fast-jar: the backend of the Docker development environment (profile dev).
#                Not the packaged app: that one gets a jlink'd JRE and embedded PostgreSQL in D3/B12.

FROM eclipse-temurin:27.0.1.1_4-jdk-resolute AS build-tools

ARG MAVEN_VERSION=3.10.3
# SHA-512 as published by Apache (downloads.apache.org) and Maven Central; SHA-256 computed from the same file.
ARG MAVEN_SHA512=7d3df2acfb4fd2a6e0e2bd19509e336484cc7c205e6c26bdba4cf5656a6513ee64d97e8de0350eb484b8e905c9b4b0058b9a14086293fed788599b593a3c16ff
ARG MAVEN_SHA256=b1700e1b386c37af31b844749c33b478b7074646af6bd7f399eede47538176a1

# The base image has no curl or wget: BuildKit downloads the archive (ADD verifies SHA-256 only;
# the RUN below verifies SHA-512 as well).
ADD --checksum=sha256:${MAVEN_SHA256} \
    https://repo1.maven.org/maven2/org/apache/maven/apache-maven/${MAVEN_VERSION}/apache-maven-${MAVEN_VERSION}-bin.tar.gz \
    /tmp/maven.tar.gz

RUN set -eux; \
    echo "${MAVEN_SHA512}  /tmp/maven.tar.gz" | sha512sum -c -; \
    mkdir -p /opt/maven; \
    tar -xzf /tmp/maven.tar.gz -C /opt/maven --strip-components=1; \
    rm /tmp/maven.tar.gz; \
    ln -s /opt/maven/bin/mvn /usr/local/bin/mvn; \
    useradd --create-home --uid 10001 --shell /usr/sbin/nologin build; \
    mkdir -p /work /home/build/.m2; \
    chown -R build:build /work /home/build

USER build
WORKDIR /work
ENV MAVEN_OPTS="-Dmaven.repo.local=/home/build/.m2/repository"
# No entrypoint: backend/docker-compose.backend.yml mounts backend/docker/ and runs its scripts, so
# changing a script never rebuilds the image.

FROM build-tools AS package
COPY --chown=build:build pom.xml /work/pom.xml
COPY --chown=build:build src /work/src
RUN --mount=type=cache,target=/home/build/.m2,uid=10001,gid=10001 \
    mvn --batch-mode --no-transfer-progress -Dmaven.test.skip=true -Djacoco.skip=true package

FROM eclipse-temurin:27.0.1.1_4-jre-resolute AS runtime
RUN useradd --uid 10001 --no-create-home --shell /usr/sbin/nologin shipcheck \
    && mkdir /work && chown 10001:10001 /work
COPY --from=package --chown=10001:10001 /work/target/quarkus-app /app
USER 10001
WORKDIR /app
# The port comes from SHIPCHECK_PORT (8080 in the dev profile); the session token and the rest of the
# configuration from the environment (backend/README.md). Nothing is baked in.
ENTRYPOINT ["java", "-jar", "/app/quarkus-run.jar"]
