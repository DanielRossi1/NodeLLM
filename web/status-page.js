import * as api from './api.js';
import { pollTimer } from './poll-backoff.js';
import * as hardware from './status-hardware.js';
import { confirmAction } from './confirm-dialog.js';
import { isWebAddress } from './message-link.js';
const text = (id,value) => { const element = document.querySelector(`#${id}`); if (element) element.textContent = value; };
const element = (tag,value) => { const node = document.createElement(tag); if (value != null) node.textContent = String(value); return node; };
const row = (name,value) => { const node = element('div'); node.className = 'detail-row'; node.append(element('span',name),element('strong',value)); return node; };
const states = {QUEUED:'Waiting',RUNNING:'Processing',COMPLETED:'Completed',FAILED:'Failed',CANCELLED:'Cancelled',INTERRUPTED:'Interrupted'};
export function bind() {
  let active = true, tab = 'resources', revision=0; const client = api.sessionClient(), entries = new Map(), poll = pollTimer(() => refresh());
  const error = message => text(tab === 'resources' ? 'status-error' : 'queue-status',message);
  document.querySelectorAll('[data-status-tab]').forEach(button => button.onclick = () => {
    tab = button.dataset.statusTab;
    document.querySelectorAll('[data-status-tab]').forEach(item => item.setAttribute('aria-pressed',String(item === button)));
    document.querySelector('#resources-panel').hidden = tab !== 'resources'; document.querySelector('#queue-panel').hidden = tab !== 'queue'; refresh();
  });
  const stop = document.querySelector('#stop-node');
  if (stop) stop.onclick = async () => {
    if (!await confirmAction({ title: 'Stop the node?', text: 'Stop the node and close the app? Running replies are cancelled, LAN and API clients disconnect and the model is released from memory. Opening the app starts it again.', confirmLabel: 'Stop node' })) return;
    stop.disabled = true; text('status-error','Stopping…');
    try { await client('/api/admin/node/stop',{method:'POST',body:'{}'}); } catch (failure) { stop.disabled = false; error(failure.message); }
  };
  function resources(state) {
    try { hardware.render(document,state); } catch (failure) { console.error('NodeLLM status render:', failure); }
    text('live-status',state.status || 'Service unavailable');
    const details = document.querySelector('#server-details');
    if (details) {
      details.replaceChildren();
      for (const url of state.urls || []) { const node = row('HTTPS',''); if (isWebAddress(url)) { const link = element('a',url); link.href = url; link.target = '_blank'; link.rel = 'noopener'; node.lastChild.replaceWith(link); } else node.lastChild.textContent = url; details.append(node); }
      details.append(row('Device',state.hardware?.device || '—'),row('Runtime',state.runtime || '—'),row('Inference device',state.runtimeReady ? (state.inferenceDevice === 'GPU' ? 'GPU (OpenCL)' : 'CPU') : 'No model loaded'),row('Uptime',Number.isFinite(state.uptimeMs) ? `${Math.floor(state.uptimeMs/60000)} min` : '—'));
    }
    text('status-error','');
  }
  function queue(jobs) {
    const list = document.querySelector('#queue-list');
    const ids = new Set(jobs.map(job => job.id)); for (const [id,node] of entries) if (!ids.has(id)) { node.remove(); entries.delete(id); }
    for (const job of jobs) {
      let card = entries.get(job.id);
      if (!card) { card = element('details'); card.className = 'queue-entry'; card.append(element('summary'),element('div')); entries.set(job.id,card); }
      card.firstChild.textContent = `${job.master ? 'Phone' : job.userId} · ${states[job.state] || job.state}`;
      const detail = card.lastChild; detail.replaceChildren();
      for (const [name,value] of [['Request',job.id],['Client',job.clientId],['Endpoint',job.endpoint],['Priority',job.master ? 'Master' : job.priority],['Model',job.model || 'Current'],['Messages',job.messageCount],['Requested tokens',job.maximumTokens],['Prompt tokens',job.promptTokens],['Output tokens',job.completionTokens],['Time',`${Math.round(job.elapsedMs/1000)} s`]]) detail.append(row(name,value ?? '—'));
      if (job.error) detail.append(element('p',job.error));
      if (['QUEUED','RUNNING'].includes(job.state)) { const cancel = element('button','Cancel'); cancel.className = 'secondary'; cancel.onclick = async () => { try { await client(`/api/admin/queue/${job.id}`,{method:'DELETE'}); refresh(); } catch (failure) { error(failure.message); } }; detail.append(cancel); }
      list.append(card);
    }
    text('queue-status',jobs.length ? '' : 'No requests.');
  }
  async function refresh() {
    poll.clear(); if (!active) return;
    const captured=tab,current=++revision;
    try { const result = await client(captured === 'resources' ? '/api/status' : '/api/admin/queue'); if (!active || captured !== tab || current!==revision) return; captured === 'resources' ? resources(result) : queue(result.jobs); }
    catch (failure) { if (active && captured===tab && current===revision) error(failure.message); }
    if (active && current===revision) poll.arm(2000);
  }
  refresh(); return () => { active = false; revision++; poll.dispose(); };
}
