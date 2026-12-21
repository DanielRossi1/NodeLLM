import * as api from './api.js';
import { upload } from './attachment-upload.js';
import { element, button, status } from './settings-ui.js';
import { confirmAction } from './confirm-dialog.js';

export function markup() {
  return `<section id="knowledge-library" aria-labelledby="knowledge-title"><h3 id="knowledge-title">Document library</h3>
<p>Add documents for the assistant to search by words and cite in your chats. This is text search, not semantic search.</p>
<p class="small muted">Your private text copies stay here until you remove them, even when chat history is off. Adding a document never sends a message or runs a tool.</p>
<div class="actions"><button class="secondary" type="button" data-library-add>Add document</button><button class="secondary" type="button" data-library-refresh>Refresh</button></div>
<input type="file" data-library-file accept=".txt,.md,.csv,.json,.pdf,.docx,.odt,text/plain,application/pdf" hidden>
<p data-library-limits class="small muted"></p><div data-library-list></div><p data-library-status role="status"></p></section>`;
}
export function bind(client) {
  const root = document.querySelector('#knowledge-library');
  let active = true, busy = false, sequence = 0;
  const add = root.querySelector('[data-library-add]'), refresh = root.querySelector('[data-library-refresh]');
  const input = root.querySelector('[data-library-file]');
  const paint = () => { if (active) { add.disabled = busy || !api.connected(); refresh.disabled = busy || !api.connected(); } };
  async function load() {
    const captured = ++sequence;
    try {
      const data = await client('/api/knowledge'); if (!active || captured !== sequence) return;
      const list = root.querySelector('[data-library-list]'); list.replaceChildren();
      root.querySelector('[data-library-limits]').textContent = `${data.documents.length} of ${data.limits.documents} documents · ${data.documents.reduce((sum, doc) => sum + doc.characters, 0).toLocaleString('en')} of ${data.limits.characters.toLocaleString('en')} text characters`;
      if (!data.documents.length) list.append(element('p', 'No documents yet. Add a text document or PDF to begin.', 'muted'));
      for (const doc of data.documents) {
        const row = element('div', null, 'settings-row'), description = element('div');
        const detail = element('p', doc.damaged ? 'Damaged: the stored text is missing. Remove it and add the document again.' : `${doc.characters.toLocaleString('en')} characters`, 'small muted');
        const remove = button('Remove', async () => {
          if (busy || !await confirmAction({ title: 'Remove this document?', text: `Remove “${doc.name}” from your document library? Saved chats stay unchanged.`, confirmLabel: 'Remove' })) return;
          await run(async () => { await client(`/api/knowledge/${encodeURIComponent(doc.id)}`, { method: 'DELETE' }); if (active) status(root, 'Document removed.'); await load(); });
        });
        remove.setAttribute('aria-label', `Remove ${doc.name}`); remove.disabled = busy; row.append(description, remove); list.append(row);
      }
    } catch (error) { if (active && captured === sequence) status(root, error.message); }
  }
  async function run(action) {
    if (busy || !active) return;
    busy = true; paint(); root.querySelectorAll('[data-library-list] button').forEach(value => value.disabled = true);
    try { await action(); } catch (error) { if (active) status(root, `${error.message} Refresh the library before adding the same document again.`); }
    finally { busy = false; paint(); if (active) root.querySelectorAll('[data-library-list] button').forEach(value => value.disabled = false); }
  }
  add.onclick = () => { if (!busy) input.click(); }; refresh.onclick = () => { if (!busy) load(); };
  input.onchange = () => {
    const file = input.files?.[0]; input.value = ''; if (!file || busy) return;
    run(async () => {
      let attachment;
      try {
        status(root, 'Preparing document…');
        attachment = await upload(client, file, view => { if (active) status(root, view.state === 'UPLOADING' ? 'Uploading document…' : 'Reading document text…'); }, () => active);
        if (!active) return;
        if (attachment.state !== 'READY' || attachment.kind !== 'document' || attachment.reason) throw Error(attachment.reason || 'Choose a document with readable text.');
        await client('/api/knowledge', { method: 'POST', body: JSON.stringify({ attachment: attachment.id }) });
        if (active) { status(root, 'Document added.'); await load(); }
      } finally {
        // Only this upload belongs to the library flow; the library stores its own independent text copy.
        if (attachment?.id) await client(`/api/attachments/${encodeURIComponent(attachment.id)}`, { method: 'DELETE' }).catch(() => {});
      }
    });
  };
  paint(); if (api.connected()) load(); else status(root, 'Sign in to manage your document library.');
  return () => { active = false; sequence++; input.value = ''; };
}
