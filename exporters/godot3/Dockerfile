# Exporters lane (E15): the pinned Godot 3.6.3 headless image that runs the GDScript 1 unit tests and the
# coverage counter of the Godot 3.x port (docs/exporters.md 12.5). Built once (testing doctrine item 4);
# nothing of it ships.
#
# Godot: the official Linux headless build of the 3.6.3-stable release (MIT), downloaded from the
# godotengine/godot GitHub release and checked twice: the SHA-256 below (equal to GitHub's digest of the
# asset) and the SHA-512 line of the release's own SHA512-SUMS.txt (docs/exporters.md 12.1). The 3.x headless
# build is the editor (tools) build with a dummy display, one binary. No account, no export templates.
# Base: the same Debian 13 (trixie) slim, tag and digest, as the Godot 4 image.

ARG DEBIAN_IMAGE=debian:trixie-20261218-slim@sha256:00c35bfc1a290d7051b4578277483e0d386a7e89d18490173875d510fb2688cb

FROM ${DEBIAN_IMAGE} AS download
ARG GODOT_VERSION=3.6.3-stable
ARG GODOT_SHA256=5164849c9a5942a952720f3f9232506c590b10cca880591a1c1081acb617ebe4
ARG GODOT_SHA512=c4247ef560cfc36c69906bcbe34eccc9d620d21874db80698cb39bd3849ff5b4dd4d4382fec2bd963ffa52fb58c9dd595b98e64d260532a090210df8a34510db
RUN apt-get update \
 && apt-get install -y --no-install-recommends ca-certificates curl unzip \
 && rm -rf /var/lib/apt/lists/*
RUN curl -fsSL --retry 6 --retry-max-time 120 -o /tmp/godot.zip \
      "https://github.com/godotengine/godot/releases/download/${GODOT_VERSION}/Godot_v${GODOT_VERSION}_linux_headless.64.zip" \
 && echo "${GODOT_SHA256}  /tmp/godot.zip" | sha256sum -c - \
 && echo "${GODOT_SHA512}  /tmp/godot.zip" | sha512sum -c - \
 && unzip -q /tmp/godot.zip -d /tmp/godot \
 && install -m 0755 "/tmp/godot/Godot_v${GODOT_VERSION}_linux_headless.64" /usr/local/bin/godot

FROM ${DEBIAN_IMAGE}
COPY --from=download /usr/local/bin/godot /usr/local/bin/godot
# Godot writes its user data and caches under HOME; the tests run as an unprivileged user.
RUN useradd --create-home --uid 1000 godot
USER godot
ENV HOME=/home/godot
WORKDIR /home/godot
ENTRYPOINT ["/usr/local/bin/godot"]
