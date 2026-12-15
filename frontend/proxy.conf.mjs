// Dev-server proxy (`npm run start`): the page calls /api/v1/... on its own origin and the dev server forwards
// it to the backend with the session token. The token comes from the environment of the dev server
// (SHIPCHECK_SESSION_TOKEN) and is added here, on the server side: it is never in the bundle, the page or
// the browser. A packaged app does not use this file: the desktop shell hands the token to the page (docs/desktop.md).
const target = process.env.SHIPCHECK_BACKEND_URL || 'http://backend:8080';
const token = process.env.SHIPCHECK_SESSION_TOKEN || '';

if (token === '') {
  console.warn(
    'proxy: SHIPCHECK_SESSION_TOKEN is not set; requests reach the backend without a session token',
  );
}

export default {
  '/api': {
    target,
    changeOrigin: true,
    secure: false,
    // Replaces any Authorization header sent by the browser.
    headers: token === '' ? {} : { Authorization: `Bearer ${token}` },
  },
};
