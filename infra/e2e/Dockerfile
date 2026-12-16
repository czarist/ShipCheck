# syntax=docker/dockerfile:1
#
# The image of `make e2e` (task X8): the desktop lane's test image (Node, Xvfb, the libraries of Electron's Chromium and the
# lane's npm dependencies with Electron and Playwright, `make desktop-image`) plus the ffmpeg that Playwright itself uses to write
# its video (the build named in the browsers.json of the installed Playwright: a static, VP9-only, LGPL-2.1 build with libvpx, no
# GPL parts; `playwright install ffmpeg`, nothing else is downloaded). The tests and the app come in through mounts.
# Built once (`make e2e-image`); the base is built by the desktop lane from its package-lock.json.
ARG BASE=shipcheck-desktop-test
FROM ${BASE}

USER root
ENV PLAYWRIGHT_BROWSERS_PATH=/opt/ms-playwright
RUN set -eu; \
    cd /opt/desktop; \
    node node_modules/playwright-core/cli.js install ffmpeg; \
    chmod -R a+rX /opt/ms-playwright; \
    ffmpeg_bin="$(find /opt/ms-playwright -name 'ffmpeg-linux' | head -n 1)"; \
    test -x "$ffmpeg_bin"; \
    if "$ffmpeg_bin" -version | grep -q -e '--enable-gpl' -e '--enable-nonfree'; then echo "the ffmpeg of Playwright is not LGPL-only" >&2; exit 1; fi
USER node
