// Image attachment flow in the app's own page: control gating, gallery attach, thumbnails, answer, a second turn, reopen, cleanup.
globalThis.__imageUi = (() => {
  const base = 'https://nodellm.local/';
  const state = {id: null, files: []};
  const call = async (path, method = 'GET', body) => (await import(base + 'api.js')).request(path, {method, ...(body ? {body: JSON.stringify(body)} : {})});
  const pause = ms => new Promise(resolve => setTimeout(resolve, ms));
  const wait = async (check, label, limit = 60000) => { const end = performance.now() + limit; while (!await check()) { if (performance.now() > end) throw Error(`Timeout: ${label}`); await pause(150); } };
  const visible = selector => { const node = document.querySelector(selector); return !!node && !node.hidden && node.offsetParent !== null; };
  return {
    async controls() {
      const chat = await import(base + 'chat.js'); await chat.reset();
      const menu = document.querySelector('#composer-menu'); if (menu.hidden) document.querySelector('#composer-plus').click();
      await wait(() => !document.querySelector('#chat-effort').disabled, 'menu ready'); await pause(800);
      const caps = await call('/api/capabilities');
      return {model: caps.models[0]?.id, imageInput: caps.imageInput, attachImageVisible: visible('#attach-image'), takePhotoVisible: visible('#take-photo'),
        noteVisible: visible('#attachment-image-note'), documentButtonVisible: visible('#attach-file')};
    },
    async attach(base64, name) {
      const chat = await import(base + 'chat.js'); await chat.reset();
      state.id = (await call('/api/chats/archive', 'POST', {title: 'Image attach check'})).id; await chat.open(state.id);
      const menu = document.querySelector('#composer-menu'); if (menu.hidden) document.querySelector('#composer-plus').click();
      document.querySelector('#attach-image').click(); await pause(300); const menuClosedAfterAttachClick = menu.hidden;
      const bytes = Uint8Array.from(atob(base64), c => c.charCodeAt(0)), data = new DataTransfer();
      data.items.add(new File([bytes], name, {type: 'image/png'}));
      const input = document.querySelector('#attachment-image'); input.files = data.files; input.dispatchEvent(new Event('change'));
      await wait(() => document.querySelector('#attachment-draft').textContent.includes('Ready'), 'image READY', 90000); await pause(500);
      const menuClosedAfterReady = menu.hidden; if (!menu.hidden) document.querySelector('#composer-plus').click();
      const image = document.querySelector('#attachment-draft img');
      return {menuClosedAfterAttachClick, menuClosedAfterReady, draftThumb: !!image && image.src.startsWith('blob:'), draftText: document.querySelector('#attachment-draft').textContent};
    },
    async send(question) {
      document.querySelector('#prompt').value = question; document.querySelector('#prompt').dispatchEvent(new Event('input'));
      const started = performance.now(); await document.querySelector('#composer').onsubmit({preventDefault() {}});
      const rows = [...document.querySelectorAll('#messages > .assistant .answer')], last = rows.at(-1);
      return {seconds: Math.round((performance.now() - started) / 100) / 10, answer: last?.textContent || '', errors: [...document.querySelectorAll('#messages > .error')].map(r => r.textContent),
        thumbs: document.querySelectorAll('#messages .attachment-thumb img').length};
    },
    async reopen() {
      const chat = await import(base + 'chat.js'); await chat.reset(); await chat.open(state.id);
      await wait(() => document.querySelector('#messages').textContent.length > 0, 'chat reopened'); await pause(1500);
      const stored = (await call(`/api/chats/${state.id}/rows/0`)).messages, image = document.querySelector('#messages .attachment-thumb img');
      return {thumbs: document.querySelectorAll('#messages .attachment-thumb img').length, thumbLoaded: !!image && image.src.startsWith('blob:') && image.naturalWidth > 0,
        storedAttachment: stored[0].attachments, secondTurnHasNoImage: !stored.some((m, i) => i > 1 && m.attachments)};
    },
    async finish() {
      const chat = await import(base + 'chat.js'); await chat.reset(); const ids = [];
      if (state.id) { const rows = (await call(`/api/chats/${state.id}/rows/0`)).messages; for (const m of rows) for (const f of m.attachments || []) ids.push(f.id); await call(`/api/chats/${state.id}`, 'DELETE'); }
      const gone = []; for (const id of ids) { try { await call(`/api/attachments/${id}`); gone.push(false); } catch { gone.push(true); } }
      state.id = null; return {chatDeleted: true, attachmentsRemovedWithChat: gone};
    },
    /** The installed model for an id, a file name or a display name; unknown input fails at once with the installed list. */
    match(list, wanted) {
      const keys = m => [m.id, m.name, m.displayName, m.file, m.fileName].filter(Boolean), found = list.find(m => keys(m).includes(wanted));
      if (!found) throw Error(`No installed model matches "${wanted}". Installed: ${list.map(m => keys(m).join(' / ')).join('; ')}`);
      return {id: found.id, names: keys(found)};
    },
    async resolve(wanted) { return this.match((await call('/api/admin/models')).models, wanted); },
    async models() { return (await call('/api/admin/models')).models.map(m => ({id: m.id, name: m.displayName || m.name, loaded: m.loaded, projector: m.isProjector})); },
    async load(id, contextSize) { await call(`/api/admin/models/${id}/load`, 'POST', contextSize ? {contextSize} : {}); },
    async capabilities() { const c = await call('/api/capabilities'); return {runtimeReady: c.runtimeReady, imageInput: c.imageInput, reason: c.imageInputReason, model: c.models[0]?.id}; },
  };
})();
'installed';
