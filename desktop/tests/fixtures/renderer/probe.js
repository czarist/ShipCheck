// Tries what the CSP must forbid; the results are read by the tests.
try {
  window.__evalResult = eval('1 + 1');
} catch (error) {
  window.__evalError = error.name;
}
try {
  window.__functionResult = new Function('return 1')();
} catch (error) {
  window.__functionError = error.name;
}
