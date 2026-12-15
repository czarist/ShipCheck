# ShipCheck frontend toolchain image (lane F). Everything the lane runs (Angular CLI, Vitest,
# Playwright, the i18n check, the inventory) runs in this image; nothing is installed on the host.
# Only the toolchain lives here. Dependencies are installed into the `frontend_node_modules`
# volume from package-lock.json (npm ci), sources are bind-mounted, so the image is built once.
# Versions are pinned and recorded in docs/testing.md "Tools".
FROM node:26.15.0-trixie-slim

# Must equal the exact `@playwright/test` version in package.json; scripts/run.sh checks it.
ARG PLAYWRIGHT_VERSION=1.66.0
ENV PLAYWRIGHT_VERSION=${PLAYWRIGHT_VERSION} \
    PLAYWRIGHT_BROWSERS_PATH=/ms-playwright \
    NPM_CONFIG_CACHE=/npm-cache \
    NPM_CONFIG_UPDATE_NOTIFIER=false \
    NPM_CONFIG_FUND=false \
    NPM_CONFIG_AUDIT=false \
    NG_CLI_ANALYTICS=false \
    TZ=UTC \
    HOME=/tmp/home

# Chromium headless shell and its system libraries for the CSP, accessibility and e2e tests.
RUN npx --yes playwright@${PLAYWRIGHT_VERSION} install --with-deps --only-shell chromium \
    && rm -rf /var/lib/apt/lists/* /root/.npm /tmp/* \
    && chmod -R a+rX /ms-playwright

# The container runs as the host user's uid (FRONTEND_UID), which can be any number, so every
# mount point is world-writable (sticky). A named volume copies these permissions when created.
RUN mkdir -p /app/node_modules /app/.angular /npm-cache /tmp/home \
    && chmod 1777 /app /app/node_modules /app/.angular /npm-cache /tmp/home

# The Playwright install above ran with NPM_CONFIG_CACHE=/npm-cache and left root-owned files there;
# empty it so that the npm cache volume starts clean and writable for any uid.
RUN rm -rf /npm-cache/* /npm-cache/.[!.]*

WORKDIR /app
