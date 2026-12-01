import assert from 'node:assert/strict';
import * as api from '../web/api.js';
import * as chat from '../web/chat.js';

// Minimal DOM boundary; verify async UI state rather than snapshots of markup.
function element() {
  return { hidden: false, disabled: false, value: '', textContent: '', dataset: {}, children: [], style: {},
    get lastChild() { return this.children.at(-1); }, remove() { this.parent.children.splice(this.parent.children.indexOf(this),1); },
    addEventListener() {}, removeEventListener() {}, focus() {}, classList: { toggle: () => false }, setAttribute() {}, replaceChildren() { this.children = []; }, append(child) { child.parent = this; this.children.push(child); },
    querySelector: selector => selector === '.reasoning' ? null : controls.send };
}
const controls = Object.fromEntries(['messages', 'welcome', 'send', 'stop-generation', 'session-toggle',
  'chat-scroll', 'composer', 'prompt','history-toggle']
  .map(name => [name, element()]));
let hideMessages=false;
globalThis.document = {
  querySelector: selector => selector === '#messages' && hideMessages ? null : selector === '#composer [type=submit]' ? controls.send : selector === '#composer-plus' ? null : controls[selector.slice(1)],
  querySelectorAll: () => [], createElement: element,
};
globalThis.window = { dispatchEvent() {}, confirm:()=>true };
let resolveSubmission;
const calls = [];
globalThis.fetch = async (path, options) => {
  calls.push({ path, method: options.method, key: options.headers.Authorization });
  if (path === '/api/profile') return new Response('{"historyEnabled":false}');
  if (path === '/api/session') return new Response(JSON.stringify({ userId: 'test' }));
  if (options.method === 'POST') return new Promise(resolve => { resolveSubmission = resolve; });
  if (options.method === 'DELETE') throw new Error('connection lost');
  throw new Error('Unexpected request');
};
await api.connect('captured-key');
chat.bind(() => {});
controls.prompt.value = 'Pending request';
const submitting = controls.composer.onsubmit({ preventDefault() {}, currentTarget: controls.composer });
await new Promise(resolve => setImmediate(resolve));
assert.equal(controls['stop-generation'].hidden, false);
assert.equal(controls.send.disabled, true);
assert.equal(controls['history-toggle'].disabled,true);
hideMessages=true;chat.paint();
await chat.reset();
assert.equal(controls['history-toggle'].disabled,false,'History unlocks even when another page is visible');
hideMessages=false;chat.paint();
api.disconnect();
assert.equal(controls['stop-generation'].hidden, true);
assert.equal(controls.send.disabled, false);
assert.equal(controls.welcome.hidden, false);
resolveSubmission(new Response(JSON.stringify({ id: 'pending' })));
await submitting;
const deletions = calls.filter(call => call.method === 'DELETE');
assert.ok(deletions.length > 0);
assert.ok(deletions.every(call => call.key === 'Bearer captured-key' && call.path === '/api/jobs/pending'));
assert.equal(controls['stop-generation'].hidden, true);
let failProfile;
globalThis.fetch = async path => path === '/api/session' ? new Response('{"userId":"test"}')
  : new Promise(resolve => { failProfile = resolve; });
await api.connect('new-key');
controls.prompt.value = 'Reset while saving';
const saving = controls.composer.onsubmit({ preventDefault() {}, currentTarget: controls.composer });
await new Promise(resolve => setImmediate(resolve));
await chat.reset();
failProfile(new Response('{"message":"Storage unavailable"}', { status: 503 }));
await saving;
assert.equal(controls.welcome.hidden, false, 'A stale save error must not enter the new chat');
assert.equal(controls.send.disabled, false);
api.disconnect();
let resolveHeader;let postsWhileOpening=0;
globalThis.fetch=async(path,options)=>{
  if(path==='/api/session')return new Response('{"userId":"archive-user"}');
  if(path==='/api/chats/pending')return new Promise(resolve=>{resolveHeader=resolve;});
  if(options.method==='POST')postsWhileOpening++;
  throw Error('Unexpected request while opening');
};
await api.connect('archive-key');
const openingChat=chat.open('pending');await new Promise(resolve=>setImmediate(resolve));
assert.equal(controls.send.disabled,true);assert.equal(controls['stop-generation'].hidden,false);
controls.prompt.value='Do not send into the loading archive';
await controls.composer.onsubmit({preventDefault(){}});assert.equal(postsWhileOpening,0);
await controls['stop-generation'].onclick();
resolveHeader(new Response('{"id":"pending","title":"Old","messages":[{"type":"user","text":"Must stay in its own chat"}]}'));
await openingChat;
assert.equal(controls.welcome.hidden,false,'Cancelled loading cannot replace the new conversation');
assert.equal(controls.send.disabled,false);assert.equal(controls['stop-generation'].hidden,true);
const failedLoading=chat.open('pending');await new Promise(resolve=>setImmediate(resolve));await chat.reset();
resolveHeader(new Response('{"message":"Late storage failure"}',{status:503}));await failedLoading;
assert.equal(controls.welcome.hidden,false,'Late loading errors stay outside the new conversation');api.disconnect();
console.log('Web chat checks passed: reset during admission/save, cleared controls, captured cancellation identity');

// A saved prompt becomes a literal draft; only explicit submission admits a job.
const draft=await import('../web/chat-draft.js');
const presetId='12345678-1234-1234-1234-123456789abc';
const bodies=[];let profileWrites=0;
globalThis.fetch=async(path,options)=>{
  if(path==='/api/session')return new Response('{"userId":"preset-user"}');
  if(path===`/api/prompts/${presetId}`)return new Response(JSON.stringify({id:presetId,title:'Short',parameters:{temperature:0.2,thinkingEffort:'high'}}));
  if(path==='/api/profile'){if(options.method)profileWrites++;return new Response('{"historyEnabled":false}');}
  if(path==='/api/jobs'&&options.method==='POST'){bodies.push(JSON.parse(options.body));return new Response(JSON.stringify({id:presetId}));}
  if(path===`/api/jobs/${presetId}`)return new Response('{"state":"COMPLETED","output":"Done"}');
  throw Error(`Unexpected draft request ${path}`);
};
await api.connect('preset-user');await chat.reset();hideMessages=true;
await draft.receive({text:'<script>literal</script>',presetId},{client:api.sessionClient(),busy:chat.busy,navigate(){},confirmReplace:()=>true});
assert.equal(bodies.length,0,'Selecting a saved prompt never sends');assert.equal(controls.prompt.value,'<script>literal</script>');
await controls.composer.onsubmit({preventDefault(){}});
assert.equal(bodies.length,1);assert.equal(bodies[0].preset,presetId);
assert.equal(bodies[0].messages.at(-1).content,'<script>literal</script>');
assert.equal(bodies[0].parameters.thinkingEffort,'auto','Explicit composer effort wins preset defaults');
assert.equal(profileWrites,0,'A request preset never mutates personal preferences');
assert.deepEqual(draft.request([]),{},'Preset is consumed by the one submitted exchange');
controls.prompt.value='Next ordinary message';await controls.composer.onsubmit({preventDefault(){}});
assert.equal(bodies.length,2);assert.equal(Object.hasOwn(bodies[1],'preset'),false);
assert.equal(bodies[1].messages.at(-1).content,'Next ordinary message');
await chat.reset();api.disconnect();hideMessages=false;
console.log('Draft composer checks passed: no automatic admission, literal request, explicit effort, no profile mutation, next request has no preset');
