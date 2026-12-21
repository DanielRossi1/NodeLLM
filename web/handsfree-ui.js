// Hands-free controls in the chat: the REC toggle in the header, the status panel (state, level, last transcript, notice) and
// the Stop control. Stops on Stop, Escape, a hidden page and (through chat.js) a chat switch or sign-out.
const WAITING = Object.freeze({ approval: 'Waiting for your approval on screen', question: 'Waiting for your answer on screen' });
const LABELS = Object.freeze({ idle: 'Stopped', listening: 'Listening', transcribing: 'Transcribing', answering: 'Thinking', speaking: 'Speaking', waiting: 'Waiting for your answer on screen', error: 'Stopped with an error' });

/**
 * Hands-free layout: while active the composer area is hidden (CSS, handsfree.css) and the status strip keeps its place; the
 * chat column carries data-handsfree="on|off". Hiding never touches the composer's content, so a draft survives. When focus is
 * inside the composer as it hides, focus moves to the REC toggle so it is never lost into a hidden element.
 */
export function applyHandsfreeLayout({ root, shell, composer, toggle, active }) {
  if (shell?.dataset) shell.dataset.handsfree = active ? 'on' : 'off';
  if (!active || !composer || typeof composer.contains !== 'function') return;
  if (composer.contains(root?.activeElement)) toggle?.focus?.();
}

/**
 * A genuine user gesture: a trusted click. Only such a click starts capture; restore, reload, port reconnect, visibility and
 * script-dispatched clicks never do. `isUserGesture` is injectable so the checks can exercise both paths.
 */
export const isUserGesture = event => event?.isTrusted === true;

/**
 * Binds the controls to the controller. start() must return a promise and report its own errors through the controller.
 * Every change of the shown state (active or state name) dispatches a `handsfree-change` event on root, with detail {active, state}:
 * the composer's dictation guard listens to it instead of reading the panel.
 */
export function bindHandsfreeUi({ controller, start, root = globalThis.document, isUserGesture: gesture = isUserGesture }) {
  if (typeof root?.getElementById !== 'function') return () => {}; // no page (a headless load): nothing to bind
  const $ = id => root.getElementById(id);
  const toggle = $('handsfree-toggle'), panel = $('handsfree-panel'), stop = $('handsfree-stop');
  const label = $('handsfree-state'), level = $('handsfree-level'), transcript = $('handsfree-transcript'), notice = $('handsfree-notice');
  if (!toggle || !panel) return () => {};

  let announced = null; // {active, state} of the last change dispatched
  const announce = snapshot => {
    if (announced?.active === snapshot.active && announced?.state === snapshot.state) return;
    announced = { active: snapshot.active, state: snapshot.state };
    if (typeof root.dispatchEvent === 'function') root.dispatchEvent(new CustomEvent('handsfree-change', { detail: { ...announced } }));
  };
  const render = snapshot => {
    announce(snapshot);
    panel.hidden = !snapshot.active;
    applyHandsfreeLayout({ root, shell: panel.closest?.('.chat-main'), composer: $('composer'), toggle, active: snapshot.active });
    toggle.setAttribute('aria-pressed', String(snapshot.active));
    const action = snapshot.active ? 'Stop hands-free' : 'Start hands-free';
    toggle.setAttribute('aria-label', action);
    toggle.title = action;
    if (label) label.textContent = WAITING[snapshot.waiting] ?? LABELS[snapshot.state] ?? LABELS.listening;
    if (level) level.style.setProperty('--level', String(snapshot.level ?? 0));
    if (transcript) transcript.textContent = snapshot.transcript ? `“${snapshot.transcript}”` : '';
    if (notice) { notice.textContent = snapshot.notice ?? ''; notice.hidden = !snapshot.notice; }
  };
  // Capture starts only from a genuine gesture on the toggle: no restore, reload or script can start it.
  const onToggle = event => {
    if (!gesture(event)) return;
    if (controller.active()) controller.stop(); else void start();
  };
  const onStop = () => controller.stop();
  const onKey = event => { if (event.key === 'Escape' && controller.active()) controller.stop(); };
  const onHidden = () => { if (root.visibilityState === 'hidden') controller.stop('Hands-free stopped because the page was hidden.'); };

  toggle.addEventListener('click', onToggle);
  stop?.addEventListener('click', onStop);
  root.addEventListener('keydown', onKey);
  root.addEventListener('visibilitychange', onHidden);
  const unsubscribe = controller.subscribe(render);
  return () => {
    unsubscribe();
    toggle.removeEventListener('click', onToggle);
    stop?.removeEventListener('click', onStop);
    root.removeEventListener('keydown', onKey);
    root.removeEventListener('visibilitychange', onHidden);
  };
}
