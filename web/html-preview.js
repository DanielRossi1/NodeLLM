// Generated HTML runs only after a deliberate click, in an opaque frame with a separate restrictive CSP.
import { element, button } from './settings-ui.js';
const MAXIMUM_CHARACTERS = 32768;
const READY_MILLISECONDS = 8000;
export function renderHtmlPreview(source) {
  const box = element('section', null, 'html-preview');
  box.setAttribute('aria-label', 'HTML preview');
  const actions = element('div', null, 'actions'), note = element('p', 'Preview is stopped.', 'small muted');
  note.setAttribute('role', 'status');
  let frame = null, release = () => {};
  const stop = button('Stop preview', () => { release(); frame?.remove(); frame = null; stop.hidden = true; run.disabled = false; note.textContent = 'Preview stopped.'; });
  stop.hidden = true;
  const run = button('Run preview', () => {
    if (frame || source.length > MAXIMUM_CHARACTERS) return;
    frame = document.createElement('iframe'); frame.title = 'Isolated HTML preview';
    frame.setAttribute('sandbox', 'allow-scripts');
    frame.setAttribute('allow', "camera 'none'; microphone 'none'; geolocation 'none'; payment 'none'; usb 'none'");
    frame.referrerPolicy = 'no-referrer';
    // The frame says "ready" only after its own script has installed its listener; a frame that never says so (a page that did
    // not load, or a blocked script) is reported as not started instead of showing a running state that does nothing.
    const current = frame; let timer = null, firstLoad = true;
    // The in-frame click guard cannot stop script-driven navigation (location, meta refresh, form.submit):
    // a second load means the frame moved, so stop the preview instead of showing the new page in the app.
    frame.addEventListener('load', () => {
      if (firstLoad) { firstLoad = false; return; }
      if (frame !== current) return;
      release(); current.remove(); frame = null; stop.hidden = true; run.disabled = false;
      note.textContent = 'Preview stopped: the page tried to navigate away.';
    });
    const onReady = event => {
      if (event.source !== current.contentWindow || event.data?.type !== 'nodellm:html-preview-ready' || frame !== current) return;
      window.removeEventListener('message', onReady); clearTimeout(timer);
      // The child has an opaque origin. Only this frame receives the inert source; no app credentials or ports.
      current.contentWindow.postMessage({ type: 'nodellm:html-preview', source }, '*');
      note.textContent = 'Preview running. Stop it when finished.';
    };
    window.addEventListener('message', onReady); release = () => { window.removeEventListener('message', onReady); clearTimeout(timer); };
    timer = setTimeout(() => {
      if (frame !== current) return;
      window.removeEventListener('message', onReady); current.remove(); frame = null; stop.hidden = true; run.disabled = false;
      note.textContent = 'Preview did not start. Check the connection to this device, then run it again.';
    }, READY_MILLISECONDS);
    frame.src = '/sandbox-frame.html'; box.append(frame);
    run.disabled = true; stop.hidden = false; note.textContent = 'Opening preview…';
  });
  actions.append(run, stop);
  box.append(element('p', 'Run active HTML only when you trust it. A preview can slow this page. External connections and access to the app are blocked.', 'small muted'), actions, note);
  if (source.length > MAXIMUM_CHARACTERS) { run.disabled = true; note.textContent = 'Preview is limited to 32,768 characters. The source remains available to copy.'; }
  return box;
}
