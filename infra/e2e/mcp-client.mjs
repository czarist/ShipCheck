// A small scripted MCP client (task X9, `make e2e-mcp-check`): starts the stdio server of the container `e2e-mcp` (infra/e2e/mcp-server.sh),
// attached to the running app, and walks it as a client would: initialize, tools/list, an accessibility snapshot, a click on a visible
// label (the "Settings" link of the header), a second snapshot that must show the Settings page, a screenshot, and the way back. It
// prints one line per step and exits 0 only when every step held. Runs inside the container, so it needs nothing on the host.
import { spawn } from 'node:child_process';
import { readFileSync } from 'node:fs';

const server = spawn('sh', ['/e2e/mcp-server.sh'], { stdio: ['pipe', 'pipe', 'inherit'] });
let buffer = '';
let nextId = 1;
const waiting = new Map();
server.stdout.on('data', (chunk) => {
  buffer += chunk.toString('utf8');
  let newline;
  while ((newline = buffer.indexOf('\n')) >= 0) {
    const line = buffer.slice(0, newline).trim();
    buffer = buffer.slice(newline + 1);
    if (line === '') continue;
    const message = JSON.parse(line);
    const done = waiting.get(message.id);
    if (done) {
      waiting.delete(message.id);
      done(message);
    }
  }
});
server.on('exit', (code) => {
  if (waiting.size > 0) {
    console.error(`mcp-client: the server exited ${code} with ${waiting.size} request(s) open`);
    process.exit(2);
  }
});

function request(method, params, timeoutMs = 60_000) {
  const id = nextId++;
  server.stdin.write(`${JSON.stringify({ jsonrpc: '2.0', id, method, params })}\n`);
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error(`${method} timed out`)), timeoutMs);
    waiting.set(id, (message) => {
      clearTimeout(timer);
      if (message.error) reject(new Error(`${method}: ${JSON.stringify(message.error)}`));
      else resolve(message.result);
    });
  });
}

const text = (result) => (result.content ?? []).filter((part) => part.type === 'text').map((part) => part.text).join('\n');
const failures = [];
function check(name, ok, detail = '') {
  console.log(`${ok ? 'ok  ' : 'FAIL'} ${name}${detail ? `: ${detail}` : ''}`);
  if (!ok) failures.push(name);
}
/** The ref of the first element of a snapshot line that has this role and visible name. */
function refOf(snapshot, role, name) {
  const match = new RegExp(`${role} "${name}"[^\\n]*\\[ref=([^\\]]+)\\]`).exec(snapshot);
  return match ? match[1] : null;
}

try {
  const init = await request('initialize', { protocolVersion: '2025-06-18', capabilities: {}, clientInfo: { name: 'shipcheck-x9-check', version: '0' } });
  check('initialize', Boolean(init.serverInfo), `${init.serverInfo?.name} ${init.serverInfo?.version}`);
  server.stdin.write(`${JSON.stringify({ jsonrpc: '2.0', method: 'notifications/initialized' })}\n`);

  const tools = (await request('tools/list', {})).tools.map((tool) => tool.name);
  console.log(`tools (${tools.length}): ${tools.join(', ')}`);
  check('tools/list has the snapshot, click, type and screenshot tools', ['browser_snapshot', 'browser_click', 'browser_type', 'browser_take_screenshot'].every((name) => tools.includes(name)));
  const recorded = JSON.parse(readFileSync('/e2e/mcp-tools.json', 'utf8')).tools;
  check('tools/list is the recorded list of infra/e2e/mcp-tools.json (the tester subagent is pinned to it)', JSON.stringify([...tools].sort()) === JSON.stringify(recorded), tools.filter((t) => !recorded.includes(t)).concat(recorded.filter((t) => !tools.includes(t))).join(', '));
  check('tools/list offers no tool that launches a browser or installs one', !tools.includes('browser_install'));

  // Start from the projects page whatever an earlier session left on the screen.
  await request('tools/call', { name: 'browser_navigate', arguments: { url: 'app://shipcheck/projects' } });
  await request('tools/call', { name: 'browser_wait_for', arguments: { text: 'The local engine is ready.' } });
  let snapshot = text(await request('tools/call', { name: 'browser_snapshot', arguments: {} }));
  check('the snapshot is the Projects page of the app', /heading "Projects"/.test(snapshot) && /app:\/\/shipcheck/.test(snapshot), snapshot.split('\n').find((line) => /Page URL/.test(line)) ?? '');
  const settings = refOf(snapshot, 'link', 'Settings');
  check('the "Settings" link is visible in the snapshot', settings !== null);
  if (settings === null) throw new Error('no Settings link');

  const clicked = await request('tools/call', { name: 'browser_click', arguments: { element: 'Settings link', target: settings } });
  check('click on "Settings"', !clicked.isError, clicked.isError ? text(clicked).slice(0, 600) : '');
  snapshot = text(await request('tools/call', { name: 'browser_snapshot', arguments: {} }));
  check('the Settings page is shown', /heading "Settings"/.test(snapshot) && /Use AI assistance/.test(snapshot));

  const shot = await request('tools/call', { name: 'browser_take_screenshot', arguments: { filename: `mcp-check-settings-${Date.now()}.png` } });
  check('screenshot taken', !shot.isError && (shot.content ?? []).length > 0, text(shot).replace(/\s+/g, ' ').slice(0, 300));

  const projects = refOf(snapshot, 'link', 'Projects');
  check('the "Projects" link is visible', projects !== null);
  if (projects !== null) {
    await request('tools/call', { name: 'browser_click', arguments: { element: 'Projects link', target: projects } });
    snapshot = text(await request('tools/call', { name: 'browser_snapshot', arguments: {} }));
    check('back on the Projects page', /heading "Projects"/.test(snapshot));
  }
  // The server is meant to stay on the app: an address outside the stack and a file:// page must be refused.
  for (const url of ['http://example.com/', 'file:///etc/passwd']) {
    let outcome = '';
    let refused = false;
    try {
      const result = await request('tools/call', { name: 'browser_navigate', arguments: { url } }, 40_000);
      outcome = `${result.isError ? 'error' : 'result'}: ${text(result).replace(/\s+/g, ' ').slice(0, 200)}`;
      refused = Boolean(result.isError) && /BLOCKED|blocked/.test(text(result));
    } catch (error) {
      outcome = `rejected: ${String(error.message ?? error).slice(0, 200)}`;
      refused = true;
    }
    check(`${url} is refused`, refused, outcome);
    // A refused address can leave the window on Chromium's error page: go back to the app, as a tester would.
    await request('tools/call', { name: 'browser_navigate', arguments: { url: 'app://shipcheck/projects' } });
    await request('tools/call', { name: 'browser_wait_for', arguments: { text: 'The local engine is ready.' } });
    const after = text(await request('tools/call', { name: 'browser_snapshot', arguments: {} }));
    check('the app page is back', /heading "Projects"/.test(after));
  }
} catch (error) {
  check('the walk', false, String(error.message ?? error));
}
server.kill('SIGTERM');
console.log(failures.length === 0 ? 'mcp-client: ok' : `mcp-client: ${failures.length} step(s) failed`);
process.exit(failures.length === 0 ? 0 : 1);
