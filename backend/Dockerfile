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
ARG PGDG_KEY_SHA256=0144068502a1eddd2a0280ede10ef607d1ec592ce819940991203941564e8e76
ARG MAVEN_SHA256=b1700e1b386c37af31b844749c33b478b7074646af6bd7f399eede47538176a1

# The base image has no curl or wget, and a single mirror sometimes serves other bytes on CI: the JDK itself
# downloads (java single-file source, with retries) over a list of mirrors of the same file, keeps the first
# download whose SHA-256 matches, and fails only when every try on every mirror fails. The checksum is never
# weakened; the RUN below verifies SHA-512 as well.
RUN <<'DOWNLOAD'
set -eux
cat > /tmp/Fetch.java <<'JAVA'
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Timer;
import java.util.TimerTask;

public class Fetch {
    public static void main(String[] args) throws Exception {
        String expected = args[0];
        Path target = Path.of(args[1]);
        HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(Duration.ofSeconds(20)).build();
        for (int round = 1; round <= 3; round++) {
            for (int i = 2; i < args.length; i++) {
                try {
                    HttpRequest request = HttpRequest.newBuilder(URI.create(args[i])).timeout(Duration.ofMinutes(3))
                            .header("Cache-Control", "no-cache").build();
                    HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
                    MessageDigest digest = MessageDigest.getInstance("SHA-256");
                    InputStream body = response.body();
                    // a stalled body must not hang the build: past the deadline the stream is closed, the read fails,
                    // and the next mirror is tried
                    Timer deadline = new Timer(true);
                    deadline.schedule(new TimerTask() {
                        public void run() {
                            try {
                                body.close();
                            } catch (Exception ignored) {
                                // the read fails anyway
                            }
                        }
                    }, 5 * 60 * 1000L);
                    try (InputStream in = body) {
                        byte[] buffer = new byte[65536];
                        Files.deleteIfExists(target);
                        try (var out = Files.newOutputStream(target)) {
                            int n;
                            while ((n = in.read(buffer)) > 0) {
                                digest.update(buffer, 0, n);
                                out.write(buffer, 0, n);
                            }
                        }
                    } finally {
                        deadline.cancel();
                    }
                    String actual =HexFormat.of().formatHex(digest.digest());
                    if (response.statusCode() == 200 && actual.equals(expected)) {
                        System.out.println("downloaded from " + args[i]);
                        return;
                    }
                    System.err.println(args[i] + ": HTTP " + response.statusCode() + ", sha256 " + actual);
                } catch (Exception e) {
                    System.err.println(args[i] + ": " + e);
                }
            }
            Thread.sleep(round * 3000L);
        }
        System.err.println("no mirror served the expected file");
        System.exit(1);
    }
}
JAVA
V="${MAVEN_VERSION}"
java /tmp/Fetch.java "${MAVEN_SHA256}" /tmp/maven.tar.gz \
    "https://repo1.maven.org/maven2/org/apache/maven/apache-maven/${V}/apache-maven-${V}-bin.tar.gz" \
    "https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/${V}/apache-maven-${V}-bin.tar.gz" \
    "https://dlcdn.apache.org/maven/maven-3/${V}/binaries/apache-maven-${V}-bin.tar.gz" \
    "https://archive.apache.org/dist/maven/maven-3/${V}/binaries/apache-maven-${V}-bin.tar.gz" \
    "https://downloads.apache.org/maven/maven-3/${V}/binaries/apache-maven-${V}-bin.tar.gz"
# The PostgreSQL project's signing key for the test-tools stage (one source: retries only; SHA-256 pinned).
java /tmp/Fetch.java "${PGDG_KEY_SHA256}" /usr/share/keyrings/pgdg.asc https://www.postgresql.org/media/keys/ACCC4CF8.asc
chmod 0644 /usr/share/keyrings/pgdg.asc
rm -f /tmp/Fetch.java
DOWNLOAD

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

#   test-tools   build-tools plus PostgreSQL 19 binaries (initdb, pg_ctl, postgres) for the tests of the embedded
#                database of the desktop profile (B12). The packaged app does not use this image: it bundles
#                its own binaries (D3). The server is installed from the PostgreSQL project's apt repository
#                (PGDG, signed; the key is pinned by SHA-256), no cluster is created and nothing is started.
#                The binaries are in /usr/lib/postgresql/19/bin (PostgreSQL License).
FROM build-tools AS test-tools

ARG PG_PACKAGE_VERSION=19.0-2.pgdg26.04+1

USER root
# /usr/share/keyrings/pgdg.asc comes from build-tools (downloaded and verified there with the same downloader).
# apt's own retry and timeouts (mirror hiccups made the index update exit 100 on CI); written before the first call.
# apt's own retry does not cover a mirror that is mid-sync (size or hash mismatch of an index, exit 100 on CI), so every
# apt-get update and install also runs in apt_retry: 5 attempts, sleeps of 15, 30, 45 and 60 s, the partial downloads
# (and, after a failed update, the lists) cleared between attempts, a clear error naming the step after the last one.
# The "no longer in the repository" check below is not an apt download, so it is never retried.
RUN set -eux; \
    printf '%s\n' 'Acquire::Retries "5";' 'Acquire::http::Timeout "30";' 'Acquire::https::Timeout "30";' \
        > /etc/apt/apt.conf.d/80-retries; \
    apt_retry() { \
        step="$1"; shift; attempt=1; \
        while :; do \
            rm -rf /var/lib/apt/lists/partial/*; \
            if "$@"; then return 0; fi; \
            case "$step" in "apt-get update"*) rm -rf /var/lib/apt/lists/*; mkdir -p /var/lib/apt/lists/partial;; esac; \
            if [ "$attempt" -ge 5 ]; then \
                echo "ERROR: ${step} failed after ${attempt} attempts (mirror unreachable or mid-sync?)." >&2; \
                return 1; \
            fi; \
            echo "WARNING: ${step} failed (attempt ${attempt} of 5), retrying in $((attempt * 15)) s." >&2; \
            sleep $((attempt * 15)); \
            attempt=$((attempt + 1)); \
        done; \
    }; \
    apt_retry "apt-get update" apt-get update; \
    apt_retry "apt-get install ca-certificates" apt-get install -y --no-install-recommends ca-certificates; \
    mkdir -p /etc/postgresql-common; \
    echo 'create_main_cluster = false' > /etc/postgresql-common/createcluster.conf; \
    echo 'deb [signed-by=/usr/share/keyrings/pgdg.asc] https://apt.postgresql.org/pub/repos/apt resolute-pgdg main' \
        > /etc/apt/sources.list.d/pgdg.list; \
    apt_retry "apt-get update (PGDG)" apt-get update; \
    if ! apt-cache madison postgresql-19 | grep -F " | ${PG_PACKAGE_VERSION} | " > /dev/null; then \
        echo "ERROR: postgresql-19 ${PG_PACKAGE_VERSION} is not in the PostgreSQL apt repository any more (it keeps the current build only)." >&2; \
        echo "Bump PG_PACKAGE_VERSION here, the image tag in backend/docker-compose.backend.yml and the row of docs/testing.md" >&2; \
        echo "(backend/README.md, 'Updating the PostgreSQL of the tests'). The repository offers:" >&2; \
        apt-cache madison postgresql-19 >&2; \
        exit 1; \
    fi; \
    apt_retry "apt-get install postgresql-19" apt-get install -y --no-install-recommends \
        "postgresql-19=${PG_PACKAGE_VERSION}" "postgresql-client-19=${PG_PACKAGE_VERSION}"; \
    rm -rf /var/lib/apt/lists/*; \
    /usr/lib/postgresql/19/bin/postgres --version
USER build

FROM build-tools AS package
COPY --chown=build:build pom.xml /work/pom.xml
# Resolver retry for Maven Central 429/5xx (B12d); the same file the test container uses.
COPY --chown=build:build .mvn/maven.config /work/.mvn/maven.config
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
