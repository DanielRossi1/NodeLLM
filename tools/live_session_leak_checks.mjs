import assert from 'node:assert/strict';
import {webcrypto} from 'node:crypto';
import {ConversationSession, detachLiveRuns} from '../web/conversation-session.js';
globalThis.crypto ||= webcrypto;
// Regression: a refused submit left the session (and its client closure with the key) in the module-level live set forever.
const refused = new ConversationSession(async () => { throw Object.assign(Error('rejected'), {status: 400}); });
await assert.rejects(() => refused.submit({prompt: 'x'}));
detachLiveRuns();
assert.equal(refused.detached, false, 'a refused session stayed in the live set');
// Cancelling a session that never started following also leaves the set.
const stopped = new ConversationSession(async () => ({}), 'run-id');
await stopped.cancel();
detachLiveRuns();
assert.equal(stopped.detached, false, 'a cancelled session stayed in the live set');
console.log('Live session leak checks passed: refused and cancelled sessions leave the live set');
