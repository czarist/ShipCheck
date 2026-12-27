# Exporters lane (E20): the pinned C++ toolchain that builds and tests the engine-free Unreal core and applies the
# coverage gate (docs/exporters.md 13, EX-29). Built once (testing doctrine item 4); nothing of it ships.
#
# Compiler: the official `gcc` image, GCC 16.2.0 on Debian trixie, pinned by tag and by the digest of the multi-arch
# index. GCC is GPL-3.0-or-later with the runtime library exception: it is a build tool that is never shipped and
# never linked into a shipped file (the EX-29 exception to "no GPL"); the exporter itself carries no GCC code.
# Test framework: doctest 2.5.3 (MIT), one header fetched here by SHA-256 and never vendored in the repository. The
# test run has no network; the header is already in /opt/doctest.

ARG GCC_IMAGE=gcc:16.2.0-trixie@sha256:e2338072078aed0635b9e06de17d9fe2692adbd6d86515523e9f7cb635dc2e34

FROM ${GCC_IMAGE}
ARG DOCTEST_VERSION=2.5.3
ARG DOCTEST_SHA256=cfd518a3ef90f67e1f3ba514df23fb3627437de1a2feeba78cf5062a40021421

RUN set -eu; \
    mkdir -p /opt/doctest/doctest; \
    curl -fsSL --retry 6 --retry-max-time 120 -o /opt/doctest/doctest/doctest.h \
      "https://raw.githubusercontent.com/doctest/doctest/v${DOCTEST_VERSION}/doctest/doctest.h"; \
    echo "${DOCTEST_SHA256}  /opt/doctest/doctest/doctest.h" | sha256sum -c -; \
    chmod -R a+rX /opt/doctest

ENV HOME=/home/shipcheck \
    LC_ALL=C.UTF-8
WORKDIR /tmp
