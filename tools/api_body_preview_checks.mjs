// Regressions: a non-JSON error body becomes a RequestError message, and Stop before "ready" releases the listener and timer.
import assert from 'node:assert/strict';
class Node {
  constructor(tag){this.tag=tag;this.children=[];this.attrs={};this.className='';this.style={};this.hidden=false;this.removed=false;}
  append(...n){this.children.push(...n);} setAttribute(k,v){this.attrs[k]=v;} remove(){this.removed=true;}
  addEventListener(type,fn){(this._listeners??={})[type]=fn;}
}
globalThis.document = { createElement: tag => new Node(tag) };
const listeners = new Set(); const timers = new Set(); let nextTimer = 1;
globalThis.window = { addEventListener: (t, f) => listeners.add(f), removeEventListener: (t, f) => listeners.delete(f) };
globalThis.setTimeout = () => { const id = nextTimer++; timers.add(id); return id; };
globalThis.clearTimeout = id => timers.delete(id);
const api = await import('../web/api.js');
const { renderHtmlPreview } = await import('../web/html-preview.js');

globalThis.fetch = async () => new Response('<html>Bad gateway</html>', { status: 502 });
await assert.rejects(() => api.request('/api/x'), error => error.name === 'RequestError' && error.status === 502 && error.message === 'HTTP error 502');
globalThis.fetch = async () => new Response('', { status: 500 });
await assert.rejects(() => api.request('/api/x'), error => error.name === 'RequestError' && error.message === 'HTTP error 500');
globalThis.fetch = async () => new Response('{"ok":true}');
assert.deepEqual(await api.request('/api/x'), { ok: true });

const box = renderHtmlPreview('<p>x</p>');
const [, actions] = box.children; const [run, stop] = actions.children;
run.onclick(); assert.equal(listeners.size, 1); assert.equal(timers.size, 1);
stop.onclick(); assert.equal(listeners.size, 0, 'Stop before ready must remove the message listener'); assert.equal(timers.size, 0, 'and the ready timer');
console.log('api body and preview stop checks passed');
