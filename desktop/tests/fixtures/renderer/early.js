// Runs first, before any other resource of the page: records every CSP violation.
window.__violations = [];
document.addEventListener('securitypolicyviolation', (event) => {
  window.__violations.push({
    directive: event.violatedDirective,
    blocked: event.blockedURI,
    disposition: event.disposition,
  });
});
