# Static analysis of the TypeScript of the frontend and desktop lanes (task X6): ESLint with the Microsoft
# SDL and eslint-plugin-security rule sets, from the infra-owned lockfile next to this file. The sources
# are mounted read-only at run time (docker-compose.security.yml, infra/security.mk); nothing of the lanes
# is installed here, so the lanes get no new dependency. Scripts of the packages do not run (--ignore-scripts).
#
# ESLint 9, not 10: @microsoft/eslint-plugin-sdl 1.1.0 declares a peer dependency on `eslint ^9`.
# typescript 6.0.3 is the version of the frontend lane, which typescript-eslint 8.76 accepts (< 6.1).

FROM node:26.15.0-trixie-slim@sha256:d1bc497dd8ceb2b022365a924f667bca16d1cfe64079911ede70f426a8346818

WORKDIR /opt/eslint
COPY package.json package-lock.json ./
RUN npm ci --ignore-scripts --no-audit --no-fund && chmod -R a+rX /opt/eslint
COPY eslint.config.mjs ./

ENV HOME=/tmp
WORKDIR /scan
ENTRYPOINT ["/opt/eslint/node_modules/.bin/eslint", "--config", "/opt/eslint/eslint.config.mjs", "--format", "json"]
