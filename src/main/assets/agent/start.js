(() => {
  'use strict';
  const host = window.SettingsHost;
  document.getElementById('agent-done').addEventListener('click', () => host.close());
  document.getElementById('app-name').textContent = host.name();
  document.getElementById('agent-connect').addEventListener('click', () => Workshop.open());
  Workshop.refresh();
  if(!document.querySelector('[data-workshop] .ws-card'))Workshop.open();
})();
