import assert from 'node:assert/strict';
import * as api from '../web/api.js';
import * as history from '../web/chat-history.js';

globalThis.window = {};
const calls = [];
let profileReply;
let writeReply;
const json = data => new Response(JSON.stringify(data));
const tick = () => new Promise(resolve => setImmediate(resolve));
globalThis.fetch = async (path, options) => {
  calls.push({ path, method: options.method, key: options.headers.Authorization, body: options.body });
  if (path === '/api/session') return json({ userId: 'test' });
  if (path === '/api/profile') return new Promise(resolve => { profileReply = resolve; });
  if (!options.method) return json({ id: 'reopened', title: 'Saved chat', messages: [{ type: 'user', text: 'New conversation' }] });
  if (JSON.parse(options.body).messages[0].text === 'Old conversation') return json({ id: 'reopened' });
  return new Promise(resolve => { writeReply = resolve; });
};

// Regression: a first message with newlines or control characters became a multi-line chat title.
assert.equal(history.newChatTitle('Fix this\n\n  code:\tnow\u0000 please'), 'Fix this code: now please');
assert.equal(history.newChatTitle('\n \t'), '');
assert.equal(history.newChatTitle('x'.repeat(99) + '😀'), 'x'.repeat(99));

await api.connect('first-user');
const staleSave = history.save([{ type: 'user', text: 'Old conversation' }]);
await tick();
await history.load('reopened');
profileReply(json({ historyEnabled: true }));
assert.equal(await staleSave,undefined);
assert.equal(calls.filter(call => ['POST', 'PUT'].includes(call.method)).length, 0,
  'A save awaiting preferences must not overwrite a newly opened chat');

// Saves in one conversation stay ordered and share the server-assigned ID.
const firstSave = history.save([{ type: 'user', text: 'New conversation' }]);
const secondSave = history.save([{ type: 'user', text: 'New conversation' }, { type: 'assistant', text: 'Reply' }]);
await tick();
profileReply(json({ historyEnabled: true }));
await tick();
let last = calls.at(-1);
assert.equal(last.path, '/api/chats/reopened');
assert.equal(JSON.parse(last.body).messages.length, 1);
writeReply(json({ id: 'reopened' }));
assert.equal(await firstSave,true);
await tick();
profileReply(json({ historyEnabled: true }));
await tick();
last = calls.at(-1);
assert.equal(last.path, '/api/chats/reopened');
assert.equal(JSON.parse(last.body).messages.length, 2);
writeReply(json({ id: 'reopened' }));
assert.equal(await secondSave,true);

// An already dispatched write retains its identity and cannot adopt the new chat.
history.reset();
const oldWrite = history.save([{ type: 'user', text: 'Old identity' }]);
await tick();
profileReply(json({ historyEnabled: true }));
await tick();
assert.equal(calls.at(-1).key, 'Bearer first-user');
const finishOldWrite = writeReply;
history.reset();
await api.connect('second-user');
const newWrite = history.save([{ type: 'user', text: 'New identity' }]);
await tick();
finishOldWrite(json({ id: 'old-id' }));
// The previous user's write is refused by the session guard (SESSION_ENDED), never applied to the new identity.
await assert.rejects(oldWrite,{code:'SESSION_ENDED'});
profileReply(json({ historyEnabled: true }));
await tick();
last = calls.at(-1);
assert.equal(last.path, '/api/chats');
assert.equal(last.method, 'POST');
assert.equal(last.key, 'Bearer second-user');
assert.equal(JSON.parse(last.body).title, 'New identity');
writeReply(json({ id: 'new-id' }));
assert.equal(await newWrite,true);
history.reset(); api.disconnect();
console.log('History checks passed: stale preference/save isolation, ordered snapshots, captured identity');
