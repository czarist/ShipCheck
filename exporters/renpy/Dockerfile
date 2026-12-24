# Exporters lane (E27): the pinned CPython that runs level 1 of the Ren'Py exporter tests, the unit, conformance and parity
# tests of the pure-Python core, and the coverage gate (docs/exporters.md 14.3, 14.8, EX-45, EX-46). Built once (testing
# doctrine item 4); nothing of it ships.
#
# Base: the official `python` image, CPython 3.12.8 on Debian 12 (PSF licence), pinned by tag and by the digest of the
# multi-arch index. 3.12 is the minor of the interpreter inside Ren'Py 8.6.2 (docs/exporters.md 14.4): the core must run on
# both. `coverage` 7.18.0 (Apache-2.0, a development tool, never shipped) is installed from a wheel pinned by hash, here, with
# the network on; the test run has none.

ARG PYTHON_IMAGE=python:3.12.8-slim-bookworm@sha256:2199a62885a12290dc9c5be3ca0681d367576ab7bf037da120e564723292a2f0

FROM ${PYTHON_IMAGE}
# The two hashes are the CPython 3.12 manylinux x86_64 wheel (with the C tracer) and the pure wheel of coverage 7.18.0, as
# PyPI prints them; pip takes the one that fits and refuses anything else.
RUN printf '%s\n' \
      'coverage==7.18.0 \' \
      '  --hash=sha256:d1a1a25e4b1090df14e09d75f6d9d72540533861ddc1c42e496aa00a92a49155 \' \
      '  --hash=sha256:b4f867fe47373534b6caed43cbe3882a0f14766aa272e448a1cfc78595538185' \
      > /tmp/requirements.txt \
 && pip install --no-cache-dir --disable-pip-version-check --require-hashes --only-binary=:all: -r /tmp/requirements.txt \
 && rm /tmp/requirements.txt

ENV HOME=/home/shipcheck \
    LC_ALL=C.UTF-8 \
    PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1
WORKDIR /tmp
