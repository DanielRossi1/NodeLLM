import { clients } from './admin-pages.js';
import * as admin from './admin-state.js';
import * as nodeSettings from './node-settings.js';
import * as nodeState from './node-settings-state.js';
let selected = 'clients';
export function markup() { return `<div class="segmented page-tabs" aria-label="Administration"><button data-admin-tab="clients" aria-pressed="${selected === 'clients'}">Clients and keys</button><button data-admin-tab="server" aria-pressed="${selected === 'server'}">Configuration</button></div><div id="administration-content"></div>`; }
export function bind(navigate) {
  let cleanup = () => {};
  const show = () => {
    cleanup(); const content = document.querySelector('#administration-content');
    content.innerHTML = selected === 'clients' ? clients() : nodeSettings.markup();
    document.querySelectorAll('[data-admin-tab]').forEach(button => button.setAttribute('aria-pressed',String(button.dataset.adminTab === selected)));
    cleanup = selected === 'clients' ? admin.bind('clients') : nodeState.bind();
    content.querySelectorAll('[data-view]').forEach(button => button.onclick = () => navigate(button.dataset.view));
  };
  document.querySelectorAll('[data-admin-tab]').forEach(button => button.onclick = () => { selected = button.dataset.adminTab; show(); });
  show(); return () => cleanup();
}
