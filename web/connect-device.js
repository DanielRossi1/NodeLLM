// Master-only "Connect a device": the node address as a QR code, the certificate fingerprint to compare in the client
// browser, and an optional QR code of a newly issued key (URL fragment, shown only on request and cleared on dismiss).
import { qrSvg } from './qr-view.js';

export const connectPanel = () => `<section class="panel connect-device" aria-labelledby="connect-title"><h3 id="connect-title">Connect a device</h3>
<p class="small">Use a device on the same Wi-Fi network. Scan this code with its camera or type the address in its browser.</p>
<label for="connect-url">Address</label><select id="connect-url"></select><div id="connect-qr" class="qr-frame"></div>
<p class="small">The browser will warn that the certificate is not trusted: the node signs its own certificate. Open the certificate details and continue only if the SHA-256 fingerprint is exactly:</p>
<p id="connect-fingerprint" class="fingerprint connect-fingerprint"></p>
<p class="small muted">If it differs, do not continue: another device may be intercepting the connection. Then create a key below and sign in with it.</p></section>`;

export const keyQrMarkup = () => `<button class="secondary" type="button" id="secret-qr" aria-expanded="false">Show as QR code</button>
<div id="secret-qr-view" hidden><p class="notice">Anyone who sees this code can use the key until you revoke it. Show it only to the device you are connecting. The key fills in the sign-in form there; it is not saved unless that person chooses Remember this device.</p><div id="secret-qr-code" class="qr-frame"></div></div>`;

/** Wires the panel; returns {issued(secret), clear()} for the key flow of admin-state.js. */
export function bind(client, field, isActive) {
  let secret = '';
  const url = () => field('connect-url').value;
  const draw = (target, text, label) => {
    target.replaceChildren();
    try { target.append(qrSvg(text, label)); }
    catch (error) { target.append(Object.assign(document.createElement('p'), { className: 'error', textContent: error.message })); }
  };
  const drawAddress = () => { if (url()) draw(field('connect-qr'), url(), `QR code for ${url()}`); else field('connect-qr').replaceChildren(); drawKey(); };
  const drawKey = () => {
    const view = field('secret-qr-view');
    if (!secret || view.hidden) { field('secret-qr-code').replaceChildren(); return; }
    if (!url()) { field('secret-qr-code').textContent = 'Connect the phone to Wi-Fi to show this code.'; return; }
    draw(field('secret-qr-code'), `${url()}/#key=${secret}`, 'QR code that signs in with the new key');
  };
  const groups = fingerprint => {
    const bytes = (fingerprint || '').split(':'), lines = [];
    for (let i = 0; i < bytes.length; i += 8) lines.push(bytes.slice(i, i + 8).join(':'));
    return lines;
  };
  field('connect-url').onchange = drawAddress;
  field('secret-qr').onclick = () => {
    const view = field('secret-qr-view'); view.hidden = !view.hidden;
    field('secret-qr').setAttribute('aria-expanded', String(!view.hidden)); field('secret-qr').textContent = view.hidden ? 'Show as QR code' : 'Hide QR code'; drawKey();
  };
  // The address list follows the phone's network (Wi-Fi changes arrive as nodellm:updated); the chosen address stays selected while it is still offered.
  let loading = 0;
  const load = () => {
    const captured = ++loading;
    return client('/api/admin/node').then(node => {
      if (!isActive() || captured !== loading) return;
      const select = field('connect-url'), kept = select.value, urls = (node.urls || []).map(value => value.replace(/\/+$/, ''));
      select.replaceChildren(...urls.map(value => Object.assign(document.createElement('option'), { value, textContent: value })));
      if (urls.includes(kept)) select.value = kept;
      select.disabled = urls.length < 2;
      if (!urls.length) field('connect-qr').textContent = 'No network address yet. Connect the phone to Wi-Fi.';
      field('connect-fingerprint').replaceChildren(...groups(node.fingerprint).map(line => Object.assign(document.createElement('span'), { textContent: line })));
      if (!node.fingerprint) field('connect-fingerprint').textContent = 'Certificate is not available yet.';
      drawAddress();
    }).catch(error => { if (isActive() && captured === loading) field('connect-qr').textContent = error.message; });
  };
  const refreshOnUpdate = () => { if (!isActive()) { window.removeEventListener('nodellm:updated', refreshOnUpdate); return; } load(); };
  window.addEventListener('nodellm:updated', refreshOnUpdate);
  load();
  return {
    issued(value) { secret = value; field('secret-qr-view').hidden = true; field('secret-qr').setAttribute('aria-expanded', 'false'); field('secret-qr').textContent = 'Show as QR code'; drawKey(); },
    clear() { secret = ''; const view = field('secret-qr-view'); if (view) view.hidden = true; field('secret-qr-code')?.replaceChildren(); },   // also after the view is gone
  };
}
