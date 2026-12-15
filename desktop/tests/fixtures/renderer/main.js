// The fixture "frontend": shows the backend status pushed through the preload API and keeps what
// the tests need to read. It is not the real Angular build.
const api = window.shipcheckDesktop;
const state = { statuses: [], languageRequests: [] };
window.__fixture = state;

const statusElement = document.getElementById('status');
function render(status) {
  statusElement.dataset.state = status.state;
  statusElement.textContent = status.state === 'failed' ? `failed ${status.code}` : status.state;
}

if (api) {
  api.onBackendStatus((status) => {
    state.statuses.push(status);
    render(status);
  });
  api.onLanguageRequested((tag) => state.languageRequests.push(tag));
}
document.getElementById('origin').textContent = location.origin;
