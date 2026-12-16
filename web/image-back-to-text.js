// The way back from an image model to text chat, offered in the image dock. Only the master (native app) switches models:
// it unloads the image model, then loads the text model it chose last when that model is still registered
// (library.lastChosen, from RememberedModel; an image model is never offered). Without one, a notice names the Models page.
// LAN clients see a note instead, because only the node owner switches models.
import * as generation from './image-generation.js';
import * as native from './native.js';

export const NO_TEXT_MODEL = 'No text model loaded — pick one in ';
export const OWNER_NOTE = 'The node owner switches models. Ask them to load a text model to return to chat.';
const UNLOADING = 'Unloading the image model…', LOADING_TEXT = 'Loading the text model…';

export function element(tag, text, className) {
  const node = document.createElement(tag);
  if (text != null) node.textContent = text;
  if (className) node.className = className;
  return node;
}

/**
 * Returns the dock row (the master's button, or the owner note for LAN clients) and the notice to place above the composer.
 * The notice is cleared once a text model or an image model is loaded; cleanup() stops that listener.
 */
export function backToText({ client, master = native.available() }) {
  const row = element('div', null, 'image-back-row');
  const button = element('button', 'Back to text chat', 'secondary'); button.type = 'button'; button.id = 'image-back-to-text'; button.hidden = !master;
  const owner = element('p', OWNER_NOTE, 'small muted'); owner.id = 'image-owner-note'; owner.hidden = master;
  row.append(button, owner);
  const notice = element('p', '', 'small image-back-notice'); notice.id = 'text-return-notice'; notice.setAttribute('role', 'status'); notice.hidden = true;
  const show = (text, modelsLink = false) => {
    const children = [element('span', text)];
    if (modelsLink) {
      const link = element('a', 'Models'); link.href = '#models';
      link.onclick = event => { event.preventDefault(); window.dispatchEvent(new Event('nodellm:open-models')); };
      children.push(link);
    }
    notice.replaceChildren(...children); notice.hidden = false;
  };
  button.onclick = async () => {
    button.disabled = true; show(UNLOADING);
    try {
      const library = await client()('/api/admin/models');
      await client()('/api/admin/models/unload', { method: 'POST', body: '{}' });
      if (!library.lastChosen) return show(NO_TEXT_MODEL, true);
      await client()(`/api/admin/models/${encodeURIComponent(library.lastChosen)}/load`, { method: 'POST', body: '{}' });
      show(LOADING_TEXT);
    } catch (error) { show(error.message || 'The text model could not be loaded.'); }
    finally { button.disabled = false; }
  };
  const unsubscribe = generation.subscribe(() => { if (generation.textModelLoaded() || generation.imageModel()) notice.hidden = true; });
  return { row, notice, cleanup: unsubscribe };
}
