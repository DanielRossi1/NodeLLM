import assert from 'node:assert/strict';

// Fake page origin and MessagePort; the module must only trust the first port of the handshake.
const listeners = [];
globalThis.location = { origin: 'https://nodellm.local' };
globalThis.addEventListener = (type, listener) => { if (type === 'message') listeners.push(listener); };
const events = [];
globalThis.dispatchEvent = event => events.push(event.type);
class FakePort {
  constructor() { this.sent = []; }
  postMessage(text) { this.sent.push(JSON.parse(text)); }
  deliver(message) { this.onmessage({ data: JSON.stringify(message) }); }
}
const native = await import('../web/native.js');
assert.equal(native.available(), true);
native.setAppearance('#fffdf6');
native.setAppearance('red;background:url(x)'); // Ignored: only a hex colour reaches the app.
const port = new FakePort();
listeners.forEach(listener => listener({ data: 'nodellm:port', ports: [port] }));
const intruder = new FakePort();
listeners.forEach(listener => listener({ data: 'nodellm:port', ports: [intruder] }));
assert.deepEqual(port.sent, [{ id: 0, kind: 'appearance', color: '#fffdf6' }]);
const reply = native.request('GET', '/api/session');
await new Promise(resolve => setImmediate(resolve));
assert.deepEqual(port.sent.at(-1), { id: 1, kind: 'request', method: 'GET', path: '/api/session', body: '' });
assert.equal(intruder.sent.length, 0);
port.deliver({ kind: 'reply', id: 1, status: 200, body: '{"role":"MASTER"}' });
assert.deepEqual(await reply, { kind: 'reply', id: 1, status: 200, body: '{"role":"MASTER"}' });
const deltas = [];
const stream = native.watch('job', delta => deltas.push(delta.text));
await new Promise(resolve => setImmediate(resolve));
assert.deepEqual(port.sent.at(-1), { id: 2, kind: 'watch', job: 'job' });
port.deliver({ kind: 'delta', id: 2, state: 'RUNNING', text: 'Ciao' });
port.deliver({ kind: 'delta', id: 99, state: 'RUNNING', text: 'altro' }); // Unknown ids are ignored.
port.deliver({ kind: 'delta', id: 2, state: 'RUNNING', text: ' mondo' });
port.deliver({ kind: 'end', id: 2, state: 'COMPLETED', error: null });
assert.equal((await stream).state, 'COMPLETED');
assert.deepEqual(deltas, ['Ciao', ' mondo']);
port.deliver({ kind: 'event', name: 'updated' });
assert.deepEqual(events, ['nodellm:updated']);
const realSetTimeout=globalThis.setTimeout,realClearTimeout=globalThis.clearTimeout,timers=[];
try {
  globalThis.setTimeout=(run,delay)=>{timers.push({run,delay});return timers.length;};globalThis.clearTimeout=()=>{};
  const delayed=native.request('POST','/api/history/transfers/fixture/commit','{}',120000);
  await new Promise(resolve=>setImmediate(resolve));timers.find(timer=>timer.delay===120000).run();
  await assert.rejects(delayed,/120 seconds/);
} finally { globalThis.setTimeout=realSetTimeout;globalThis.clearTimeout=realClearTimeout; }
const save=native.saveHistory('owned-transfer');await new Promise(resolve=>setImmediate(resolve));
assert.deepEqual(port.sent.at(-1),{id:4,kind:'history-export',transfer:'owned-transfer'});
port.deliver({kind:'reply',id:4,status:200,body:'{"saved":false}'});assert.equal((await save).status,200);
globalThis.location = { origin: 'https://192.0.2.10:8443' };
assert.equal(native.available(), false);
await assert.rejects(native.request('GET', '/api/session'), /unavailable/);
console.log('Native channel checks passed: trusted port, request/reply, ordered deltas/events, hex appearance, configured timeout, native history save, LAN excluded');
