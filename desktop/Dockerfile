# syntax=docker/dockerfile:1
#
# Test image of the desktop lane: Node, Xvfb and the shared libraries Electron's Chromium needs,
# with the lane's npm dependencies (Electron included) installed from package-lock.json.
# Built once per lockfile change (`make -C desktop image`); the source is mounted at run time.
# Versions are recorded in docs/testing.md "Tools" (DECISIONS.md #6).
FROM node:26.15.0-trixie-slim

ARG DEBIAN_FRONTEND=noninteractive

# Xvfb (headless display) and the libraries of the Chromium inside Electron (Debian 13 names).
RUN apt-get update \
 && apt-get install -y --no-install-recommends \
      xvfb xauth ca-certificates fonts-liberation xdg-utils procps \
      libasound2t64 libatk-bridge2.0-0t64 libatk1.0-0t64 libatspi2.0-0t64 libcairo2 libcups2t64 \
      libdbus-1-3 libdrm2 libgbm1 libglib2.0-0t64 libgtk-3-0t64 libnotify4 libnspr4 libnss3 \
      libpango-1.0-0 libsecret-1-0 libx11-6 libx11-xcb1 libxcb1 libxcomposite1 libxdamage1 \
      libxext6 libxfixes3 libxkbcommon0 libxrandr2 libxss1 libxtst6 \
 && rm -rf /var/lib/apt/lists/* \
 && mkdir -p /tmp/.X11-unix \
 && chmod 1777 /tmp/.X11-unix

ENV PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD=1 \
    NPM_CONFIG_UPDATE_NOTIFIER=false \
    NPM_CONFIG_FUND=false \
    NPM_CONFIG_AUDIT=false

RUN mkdir -p /opt/desktop && chown node:node /opt/desktop
USER node
WORKDIR /opt/desktop

# Dependencies only: this layer is rebuilt when package.json or package-lock.json change.
COPY --chown=node:node package.json package-lock.json ./
RUN npm ci

# Electron 45 no longer fetches its binary when it is installed, only the first time something
# requires it. The test container has no network, so download it now; install.js verifies the
# archive against the SHA-256 sums in node_modules/electron/checksums.json.
RUN node node_modules/electron/install.js && test -x node_modules/electron/dist/electron

COPY --chmod=0755 scripts/container-run.sh /usr/local/bin/desktop-run

ENV HOME=/home/node \
    SHIPCHECK_REPO_ROOT=/repo

ENTRYPOINT ["desktop-run"]
CMD ["test"]
