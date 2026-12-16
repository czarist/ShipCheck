#!/bin/sh
# Entry of the container `e2e-mcp` (task X9): the official Playwright MCP server on stdio (stdout is the protocol, so everything
# else goes to stderr), attached to the running app of `e2e-app` over the Chrome DevTools Protocol on loopback. POSIX sh.
# It keeps the server on the app only:
#   --cdp-endpoint        attaches to the app; no browser is launched (none is installed)
#   --allowed-origins     the app and its backend are the only origins the page may request. A URL with a custom scheme has no origin, so
#                         the app is listed as the bare host `shipcheck` (the MCP turns it into the pattern *://shipcheck/**, which
#                         matches app://shipcheck/...); the backend is the other. The MCP says this is no security boundary
#                         (redirects are not covered): the network of the stack is.
#   --ignore-roots        the workspace root is this folder (infra/reports/e2e-mcp), so a file upload can only name a file there
#                         (the MCP refuses any other path and file:// pages unless --allow-unrestricted-file-access is given)
#   no --caps             the optional tool groups (vision, pdf, devtools) stay off
#   --no-webmcp           the page registers no tools of its own
set -u

cd /reports || { echo "e2e-mcp: /reports is not mounted" >&2; exit 2; }
backend=${SHIPCHECK_DESKTOP_BACKEND_URL:-http://backend:8080}

tries=0
until node -e "fetch('http://127.0.0.1:9222/json/version').then((r) => process.exit(r.ok ? 0 : 1), () => process.exit(1))" 2>/dev/null; do
    tries=$((tries + 1))
    [ "$tries" -lt 60 ] || { echo "e2e-mcp: the app does not answer on 127.0.0.1:9222 (make e2e-mcp)" >&2; exit 3; }
    sleep 1
done

exec node /opt/mcp/node_modules/.bin/playwright-mcp \
    --cdp-endpoint http://127.0.0.1:9222 \
    --allowed-origins "shipcheck;$backend" \
    --ignore-roots \
    --output-dir /reports \
    --save-session \
    --no-webmcp \
    --timeout-action 15000 \
    --timeout-navigation 30000
