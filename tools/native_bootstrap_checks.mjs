import assert from 'node:assert/strict';
import vm from 'node:vm';
import { readFile } from 'node:fs/promises';

const bootstrap = await readFile(new URL('../web/native-bootstrap.js', import.meta.url), 'utf8');
const listeners = [];
globalThis.location = { origin: 'https://nodellm.local' };
globalThis.addEventListener = (type, listener) => { if (type === 'message') listeners.push(listener); };
vm.runInThisContext(bootstrap);
const port = { sent: [], postMessage(text) { this.sent.push(JSON.parse(text)); } };
listeners.forEach(listener => listener({ data: 'nodellm:port', ports: [port] }));
// The page gets the native port BEFORE the deferred native module is imported.
const native = await import('../web/native.js');
const response = native.request('GET', '/api/session');
await new Promise(resolve => setImmediate(resolve));
assert.deepEqual(port.sent.at(-1), { id: 1, kind: 'request', method: 'GET', path: '/api/session', body: '' });
port.onmessage({ data: JSON.stringify({ kind: 'reply', id: 1, status: 200, body: '{"role":"MASTER"}' }) });
assert.equal((await response).status, 200);
const later = { postMessage() { throw new Error('A second port must not replace the first'); } };
listeners.forEach(listener => listener({ data: 'nodellm:port', ports: [later] }));
native.setAppearance('#fffdf6');
assert.equal(port.sent.at(-1).kind, 'appearance');
const remote = { location: { origin: 'https://192.0.2.10:8443' }, addEventListener() { throw new Error('Remote bootstrap must be inert'); } };
vm.runInNewContext(bootstrap, remote);
assert.equal(remote.__nodellmPortInbox, undefined);
console.log('Native bootstrap checks passed: early port delivery retained, single trusted port, remote origin inert');
