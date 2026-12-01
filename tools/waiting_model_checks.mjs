// Regression (22 November, 23 November on the phone): a prompt sent without a loaded model waits in the queue with a notice, never a generic failure.
import assert from 'node:assert/strict';
const { waitingNotice, NO_MODEL_NOTICE, LOADING_NOTICE } = await import('../web/waiting-model.js');
assert.equal(waitingNotice({ state: 'QUEUED', waitingForModel: true, modelLoading: false }), NO_MODEL_NOTICE);
assert.equal(waitingNotice({ state: 'QUEUED', waitingForModel: true, modelLoading: true }), LOADING_NOTICE);
assert.equal(waitingNotice({ state: 'QUEUED', waitingForModel: false }), null, 'a queued job with a model is not parked');
assert.equal(waitingNotice({ state: 'RUNNING' }), null);
assert.equal(NO_MODEL_NOTICE, 'No model is loaded. Load one from Models; your message will be sent automatically.');
assert.equal(LOADING_NOTICE, 'Waiting for the model to load…');
const chatFollow = await import('../web/chat-follow.js').catch(() => null);
console.log('Waiting model checks passed: notices for loading and no-model states' + (chatFollow ? ' (chat-follow loads)' : ''));
// Regression (23 November, phone): a queued push delta has no model status; the job is re-read so the notice is shown.
const { pushUpdates } = await import('../web/job-session.js');
const parked = { id: 'job-1', state: 'QUEUED', output: '', error: null, waitingForModel: true, modelLoading: false, phase: 'WAITING_FOR_MODEL' };
const shown = [];
const push = pushUpdates(async () => parked, update => shown.push(update), () => true);
push.receive({ kind: 'delta', id: 1, state: 'QUEUED', text: '' });
await push.settled();
assert.equal(waitingNotice(shown.at(-1)), NO_MODEL_NOTICE, 'a parked push delta shows the no-model notice');
const loading = pushUpdates(async () => ({ ...parked, modelLoading: true }), update => shown.push(update), () => true);
loading.receive({ state: 'QUEUED', text: '' }); await loading.settled();
assert.equal(waitingNotice(shown.at(-1)), LOADING_NOTICE, 'a load in progress shows the loading notice');
push.receive({ state: 'RUNNING', text: 'Hi' }); await push.settled();
assert.deepEqual(shown.at(-1), { state: 'RUNNING', output: 'Hi' }, 'a running delta carries the accumulated text only');
assert.equal(waitingNotice(shown.at(-1)), null, 'a started request is no longer parked');
const inactive = pushUpdates(async () => parked, update => shown.push(update), () => false);
const before = shown.length; inactive.receive({ state: 'QUEUED', text: '' }); await inactive.settled();
assert.equal(shown.length, before, 'an inactive view receives no update');
console.log('Queued push checks passed: parked jobs keep the waiting notice on the phone channel');
