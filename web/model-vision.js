import { bytes, element } from './model-library.js';
import { confirmAction } from './confirm-dialog.js';
// Vision section of a model row and the row of a projector file. Every state comes from /api/admin/models (library.vision);
// associating is always an explicit master action, checked against the GGUF headers by the node.
const STATES = { ATTACHED: 'Attached: image input is on', ASSOCIATED: 'Associated: attaches at the next load', UNAVAILABLE: 'Unavailable',
  DOWNLOADING: 'Downloading a file from this repository', NONE: 'No projector associated' };
const mib = value => `${Math.round(value / 2 ** 20)} MiB`;
const ACTIVE_DOWNLOAD = new Set(['DOWNLOADING', 'VERIFYING', 'PAUSED']);

/** State shown for [view] while a download from the model's own repository is running; the file is verified by its header only when it finishes. */
function stateOf(view, model, library) {
  const download = library.download;
  if (view?.state === 'NONE' && model.repository && ACTIVE_DOWNLOAD.has(download?.state) && download.variant?.repository === model.repository) return 'DOWNLOADING';
  return view?.state ?? 'NONE';
}

function summary(view, model, library) { return `Vision: ${STATES[stateOf(view, model, library)]}`; }

function details(root, view) {
  const projector = view.projector;
  if (projector) {
    root.append(element('p', `${projector.name} · ${bytes(projector.bytes)} · SHA-256 ${projector.sha256}`, 'small'));
    root.append(element('p', `Source: ${projector.repository ? `${projector.repository} @ ${String(projector.revision).slice(0, 12)}` : 'imported from the phone'}. ` +
      `Adds about ${mib(projector.extraBytes)} of RAM when attached (estimate: file + encoder margin).`, 'small muted'));
  }
  if (view.reason) root.append(element('p', view.reason, 'small error'));
  const test = view.loaded?.selfTest;
  if (test) root.append(element('p', `Self-test at load: ${test.passed ? 'passed' : 'failed'} in ${(test.ms / 1000).toFixed(1)} s, ${test.imageTokens} image tokens` +
    `${test.answer ? ` (the model answered "${test.answer.slice(0, 60)}")` : ''}. ${view.loaded.attachMs != null ? `Attach ${view.loaded.attachMs} ms.` : ''}`, 'small muted'));
}

export function section(model, library, { action, send, working, client, active }) {
  const view = library.vision?.[model.id], state = stateOf(view, model, library);
  const box = element('details', null, 'model-source-details model-vision'); box.dataset.vision = state;
  box.append(element('summary', summary(view, model, library)));
  if (view) details(box, view);
  const note = element('p', null, 'small muted'); box.append(note);
  if (view?.projector) {
    const remove = action('Remove association', () => send(`/api/admin/models/${model.id}/projector`, {}, 'DELETE')); remove.disabled = working;
    box.append(remove, element('p', 'Removing the association keeps both files. It applies at the next load.', 'small muted'));
  }
  for (const candidate of (view?.candidates ?? []).filter(item => item.id !== view?.projector?.id)) {
    const row = element('p', `${candidate.name} · ${bytes(candidate.bytes)}`, 'small');
    if (candidate.reason) row.append(element('span', ` Cannot be used: ${candidate.reason}`, 'muted'));
    else { const use = action('Use this projector', () => send(`/api/admin/models/${model.id}/projector`, { projectorId: candidate.id }, 'PUT')); use.disabled = working; row.append(use); }
    box.append(row);
  }
  if (model.repository && model.revision) {
    const offers = element('div'); box.append(offers); let loaded = false;
    box.addEventListener('toggle', async () => {
      if (!box.open || loaded || !active()) return; loaded = true; note.textContent = 'Looking for projector files in this repository…';
      try {
        const found = await client(`/api/admin/models/${model.id}/projector-files`); note.textContent = found.files.length ? `${found.repository} offers a projector file (matched by file name; the header is checked after download):` : 'This repository lists no projector file.';
        for (const file of found.files) { const row = element('p', `${file.path} · ${bytes(file.bytes)} `, 'small'); const get = action('Download projector', () => send(`/api/admin/models/${model.id}/projector-download`, { repository: found.repository, revision: found.revision, path: file.path }));
          get.disabled = working || ACTIVE_DOWNLOAD.has(library.download?.state); row.append(get); offers.append(row); }
      } catch (error) { note.textContent = error.message; loaded = false; }
    });
  }
  return box;
}

/** Row of a projector file: it is never loaded as a model; it shows which models use it and offers deletion. */
export function projectorRow(model, library, { action, send, working }) {
  const card = element('section', null, 'model-library-row'); card.dataset.libraryModel = model.id; card.dataset.projector = 'true';
  const box = element('details', null, 'model-library-details'), head = element('summary');
  head.append(element('span', model.displayName, 'model-name'), element('span', `${bytes(model.bytes)} · ${model.descriptor.projectorType || 'projector'}`, 'model-meta'), element('span', 'Vision projector', 'model-fit-label'));
  box.append(head);
  const body = element('div', null, 'model-library-body');
  const users = Object.entries(library.vision ?? {}).filter(([, view]) => view.projector?.id === model.id);
  body.append(element('p', users.length ? `Used by: ${users.map(([id]) => library.models.find(item => item.id === id)?.displayName).filter(Boolean).join(', ')}` : 'Not associated with a model yet. Open a model and choose "Use this projector".', 'small'));
  body.append(element('p', `Output width ${model.descriptor.projectionDim ?? 'unknown'} · Source: ${model.repository || 'Imported from the phone'}${model.license ? ` · ${model.license}` : ''} · SHA-256: ${model.sha256}`, 'small muted'));
  const attached = users.some(([, view]) => view.state === 'ATTACHED');
  const remove = action('Delete projector', async () => { if (await confirmAction({ title: 'Delete projector?', text: 'Delete this projector file from the phone? Models are kept.' })) await send(`/api/admin/models/${model.id}`, {}, 'DELETE'); });
  remove.className = 'danger'; remove.disabled = working || attached; body.append(remove);
  if (attached) body.append(element('p', 'Unload the model that uses it first.', 'small muted'));
  box.append(body); card.append(box);
  return card;
}
