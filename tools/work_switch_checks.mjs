// Work navigation: leaving a running conversation detaches it instead of blocking, and history that is off is said so.
import assert from 'node:assert/strict';
import {fixture} from './navigation_draft_fixture.mjs';

const project = {mode:'work', project:'project', conversation:false};
const notices = state => state.controls['work-panel'].children.filter(child => child.className === 'notice').map(child => child.textContent);

const historyOff = await fixture({workState:project, historyOff:true});
assert.equal(notices(historyOff).length, 1, 'a project with history off says so');
assert.match(notices(historyOff)[0], /Chat history is off/);
const historyOn = await fixture({workState:project});
assert.equal(notices(historyOn).length, 0, 'no notice while history is on');

// Home while a conversation is open: the response keeps running on the node (detached), the switch is not refused.
const running = await fixture({workState:{...project, conversation:true}});
await running.actions.home();
const detach = running.calls.findIndex(call => call.method === 'DETACH');
const reset = running.calls.findIndex(call => call.method === 'HISTORY_RESET');
assert.ok(detach >= 0 && reset > detach, 'the running response is detached before the chat is reset');
console.log('Work switch checks passed: history-off notice shown only when history is off; leaving a running conversation detaches it instead of blocking');
