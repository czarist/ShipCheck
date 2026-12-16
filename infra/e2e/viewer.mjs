// A view-only live view of the app for `make e2e-mcp` (task X9). Not noVNC and not a VNC server: a tiny own HTTP server that streams the
// frames of the app page (Chrome DevTools Protocol `Page.startScreencast`, through the playwright-core of the image) as MJPEG.
//   GET /        an HTML page with the stream in an <img>
//   GET /stream  multipart/x-mixed-replace JPEG frames of the page at app://shipcheck
//   anything else: 404, any other method: 405. There is no input path: no `Input.*` call, no route that takes a body.
// It is a second CDP client, so the MCP session is not disturbed; the screencast runs only while someone watches and stops when the last
// viewer disconnects. Published by Compose on 127.0.0.1:6080 of the host only. Inside the container it listens on 0.0.0.0, because Docker's port publish reaches the
// container's own address, not its loopback; so other containers of the stack network can also reach :6080 (view-only, nothing else is served).
import http from 'node:http';
import { createRequire } from 'node:module';

const require = createRequire('/opt/desktop/node_modules/');
const { chromium } = require('playwright-core');

const PORT = 6080;
const CDP = 'http://127.0.0.1:9222';
const BOUNDARY = 'shipcheckframe';
const clients = new Set();
let session = null;
let starting = false;

const PAGE = `<!doctype html><html lang="en"><head><meta charset="utf-8"><title>ShipCheck live view (view only)</title>
<style>html,body{margin:0;background:#111;color:#ccc;font:14px sans-serif}img{display:block;max-width:100%;height:auto;margin:0 auto}p{margin:6px;text-align:center}</style></head>
<body><p>ShipCheck e2e app, live view (view only: nothing typed or clicked here reaches the app)</p><img src="/stream" alt="Live view of the app page"></body></html>
`;

async function appPage() {
  const browser = await chromium.connectOverCDP(CDP);
  for (const context of browser.contexts()) {
    for (const page of context.pages()) if (page.url().startsWith('app://shipcheck')) return { browser, context, page };
  }
  await browser.close();
  throw new Error('the app page is not open yet');
}

function broadcast(data) {
  const head = Buffer.from(`--${BOUNDARY}\r\nContent-Type: image/jpeg\r\nContent-Length: ${data.length}\r\n\r\n`);
  for (const response of clients) {
    if (response.writableNeedDrain) continue; // a slow viewer skips frames instead of queueing them
    response.write(head);
    response.write(data);
    response.write('\r\n');
  }
}

async function startScreencast() {
  if (session !== null || starting) return;
  starting = true;
  try {
    const { browser, context, page } = await appPage();
    const cdp = await context.newCDPSession(page);
    cdp.on('Page.screencastFrame', (frame) => {
      broadcast(Buffer.from(frame.data, 'base64'));
      cdp.send('Page.screencastFrameAck', { sessionId: frame.sessionId }).catch(() => undefined);
    });
    browser.on('disconnected', () => {
      session = null;
      if (clients.size > 0) setTimeout(startScreencast, 1000);
    });
    await cdp.send('Page.startScreencast', { format: 'jpeg', quality: 60, everyNthFrame: 1 });
    session = { browser, cdp };
  } catch {
    if (clients.size > 0) setTimeout(startScreencast, 1000);
  } finally {
    starting = false;
  }
}

async function stopScreencast() {
  const current = session;
  session = null;
  if (current === null) return;
  await current.cdp.send('Page.stopScreencast').catch(() => undefined);
  await current.browser.close().catch(() => undefined); // closes this client's connection only, never the app
}

const server = http.createServer((request, response) => {
  if (request.method !== 'GET') {
    response.writeHead(405, { Allow: 'GET' }).end();
    return;
  }
  const path = (request.url ?? '/').split('?')[0];
  if (path === '/') {
    response.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': 'no-store' }).end(PAGE);
  } else if (path === '/stream') {
    response.writeHead(200, { 'Content-Type': `multipart/x-mixed-replace; boundary=${BOUNDARY}`, 'Cache-Control': 'no-store', Connection: 'close' });
    clients.add(response);
    response.on('close', () => {
      clients.delete(response);
      if (clients.size === 0) stopScreencast();
    });
    startScreencast();
  } else {
    response.writeHead(404).end();
  }
});
server.listen(PORT, '0.0.0.0', () => console.error(`viewer: view-only live view on port ${PORT}`));
process.on('SIGTERM', () => process.exit(0));
