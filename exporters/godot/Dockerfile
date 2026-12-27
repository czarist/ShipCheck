# Exporters lane (E1): the pinned Godot 4 headless image that runs the GDScript unit tests and the
# coverage counter (docs/exporters.md 6.2). Built once (testing doctrine item 4); nothing of it ships.
#
# Godot: the official Linux x86_64 build of the 4.8-stable release (MIT), downloaded from the
# godotengine/godot GitHub release and checked twice: the SHA-256 below (equal to GitHub's digest of the
# asset) and the SHA-512 line of the release's own SHA512-SUMS.txt. No account, no export templates.
# Base: Debian 13 (trixie) slim, pinned by tag and digest. The download stage needs curl and unzip
# from Debian apt; the final stage holds the Godot binary only.

ARG DEBIAN_IMAGE=debian:trixie-20261218-slim@sha256:00c35bfc1a290d7051b4578277483e0d386a7e89d18490173875d510fb2688cb

FROM ${DEBIAN_IMAGE} AS download
ARG GODOT_VERSION=4.8-stable
ARG GODOT_SHA256=df6cc1aa1dab73ae61bfe9607a4cbcd8e9d8312f1c2792bc7234c2c3bb3b8893
ARG GODOT_SHA512=3b56f9fe8f0ea24c9af9ed820d6f7897664aef4aa0fba5fa8cfc2ed6022782bba1a7a1ca69b940e680b0e942b3e154c651db1609c9eb9c96f31f2fad8352193b
RUN apt-get update \
 && apt-get install -y --no-install-recommends ca-certificates curl unzip \
 && rm -rf /var/lib/apt/lists/*
RUN curl -fsSL --retry 6 --retry-max-time 120 -o /tmp/godot.zip \
      "https://github.com/godotengine/godot/releases/download/${GODOT_VERSION}/Godot_v${GODOT_VERSION}_linux.x86_64.zip" \
 && echo "${GODOT_SHA256}  /tmp/godot.zip" | sha256sum -c - \
 && echo "${GODOT_SHA512}  /tmp/godot.zip" | sha512sum -c - \
 && unzip -q /tmp/godot.zip -d /tmp/godot \
 && install -m 0755 "/tmp/godot/Godot_v${GODOT_VERSION}_linux.x86_64" /usr/local/bin/godot

FROM ${DEBIAN_IMAGE}
COPY --from=download /usr/local/bin/godot /usr/local/bin/godot
# Godot writes its user data and caches under HOME; the tests run as an unprivileged user.
RUN useradd --create-home --uid 1000 godot
USER godot
ENV HOME=/home/godot
WORKDIR /home/godot
ENTRYPOINT ["/usr/local/bin/godot"]
