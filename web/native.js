// Asynchronous master channel. The Android app posts one MessagePort to https://nodellm.local
// after each page load; LAN browsers never receive it and always use HTTPS with a key.
const ORIGIN = 'https://nodellm.local';
const HANDSHAKE = 'nodellm:port';
let port = null;
let sequence = 0;
let appearance = null;
let markReady;
const ready = new Promise(resolve => { markReady = resolve; });
const pending = new Map();

export const available = () => globalThis.location?.origin === ORIGIN;

function connect(incoming) {
  if (port) return;
  port = incoming;
  port.onmessage = receive;
  if (appearance) port.postMessage(JSON.stringify({ id: 0, kind: 'appearance', color: appearance }));
  markReady();
}
if (available()) {
  if (globalThis.__nodellmPortInbox) globalThis.__nodellmPortInbox.listen(connect);
  else globalThis.addEventListener?.('message', event => {
    if (event.source != null && event.source !== globalThis) return;
    if (event.data === HANDSHAKE && event.ports?.length === 1) connect(event.ports[0]);
  });
}

function receive(event) {
  let message;
  try { message = JSON.parse(event.data); } catch { return; }
  if (message.kind === 'event') { globalThis.dispatchEvent(new Event(`nodellm:${message.name}`)); return; }
  const entry = pending.get(message.id);
  if (!entry) return;
  if (message.kind === 'delta') { entry.update(message); return; }
  pending.delete(message.id); clearTimeout(entry.timer); entry.resolve(message);
}

async function post(payload, update = () => {}, timeoutMillis = 15000) {
  if (!available()) throw new Error('The app channel is unavailable in this browser.');
  let readyTimer;
  try {
    await Promise.race([ready, new Promise((_, reject) => { readyTimer = setTimeout(() => reject(new Error('The app did not open its channel within 10 seconds. Reopen NodeLLM.')), 10000); })]);
  } finally { clearTimeout(readyTimer); }
  const id = ++sequence;
  return new Promise((resolve, reject) => {
    const timer = timeoutMillis ? setTimeout(() => { pending.delete(id); reject(new Error(`The node did not respond within ${timeoutMillis/1000} seconds.`)); }, timeoutMillis) : null;
    pending.set(id, { resolve, update, timer });
    port.postMessage(JSON.stringify({ id, ...payload }));
  });
}

/** Same contract as the HTTPS API: resolves with { status, body } as text. */
export const request = (method, path, body = '', timeoutMillis = 15000) => post({ kind: 'request', method, path, body }, () => {}, timeoutMillis);
/** True when a camera app can take a photo on this phone (never a permission prompt: the camera app does the capture). */
export const cameraAvailable = async () => {
  const reply = await post({ kind: 'camera-available' }, () => {}, 5000);
  if (reply.status !== 200) throw new Error('Camera state unavailable.');
  return JSON.parse(reply.body).available === true;
};
/** Native system document picker; only an already prepared owner-private export can be saved. */
export const saveHistory = transfer => post({kind:'history-export',transfer},()=>{},0);
/** Save (system document picker) or share (Android share sheet) a file made in the page, e.g. a chart rendered as PNG. */
export const exportFile = (action, name, mime, data) => post({kind:'file-export',action,name,mime,data},()=>{},0);

/** Pushes { state, text } deltas until the job ends; resolves with { state, error }. */
export const watch = (job, update) => post({ kind: 'watch', job }, update, 0);

export function setAppearance(color) {
  if (!/^#[0-9a-f]{6}$/i.test(color)) return;
  appearance = color;
  port?.postMessage(JSON.stringify({ id: 0, kind: 'appearance', color }));
}
