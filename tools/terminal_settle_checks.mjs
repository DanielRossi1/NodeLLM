// Regression: a Work run whose final text ends with a stray "</tool_call>" settles on COMPLETED,
// the client never waits on the reasoning split, and terminal states end the follower whatever the text.
import assert from 'node:assert/strict';
import {ConversationSession} from '../web/conversation-session.js';
import {splitReasoning} from '../web/message-reasoning-split.js';

const payload = 'Il file è stato creato con successo. Ora eseguirò il test per la funzione `media`.\n</tool_call>';
const reasoning = 'Ora controllo il file e preparo il test.';
const jobReads = [{id:'j5', state:'RUNNING', output:`<think>${reasoning}`}, {id:'j5', state:'COMPLETED', output:`<think>${reasoning}</think>${payload}`}];
const paths = [];
const client = async path => {
  paths.push(path);
  if (path === '/api/jobs/j5') return jobReads.shift() ?? jobReads.at(-1);
  if (path === '/api/conversations/runs/cbd8') return paths.filter(p => p === path).length === 1
    ? {id:'cbd8', state:'GENERATING', activeJob:'j5', output:'', live:`<think>${reasoning}`, reasoningPrefilled:true}
    : {id:'cbd8', state:'COMPLETED', output:payload, activeJob:null, finishReason:'STOP', reasoningPrefilled:true};
  throw new Error(`unexpected ${path}`);
};
const shown = [];
const session = new ConversationSession(client, 'cbd8');
const settled = await Promise.race([
  session.follow(run => shown.push(run.state)),
  new Promise((_, reject) => setTimeout(() => reject(new Error('client did not settle on COMPLETED')), 5000)),
]);
assert.equal(settled.state, 'COMPLETED');
assert.equal(settled.output, payload, 'the final text is kept verbatim');
assert.equal(shown.at(-1), 'COMPLETED', 'the last state shown is terminal');
assert.equal(session.done, true, 'the session is done, so busy clears');

// The reasoning split of the terminal text: prefilled, complete, STOP: nothing is pending, and the displayed answer has no
// stray closing tag (the stored output above stays verbatim).
const split = splitReasoning(payload, true, true, 'STOP');
assert.equal(split.answer, 'Il file è stato creato con successo. Ora eseguirò il test per la funzione `media`.');
assert.equal(split.pending, undefined);
assert.equal(split.interrupted, undefined);

// Terminal states end the follower whatever the text contains, including an unclosed reasoning marker.
for (const state of ['COMPLETED', 'FAILED', 'CANCELLED', 'INTERRUPTED']) {
  const text = 'Testo con </tool_call> e <think> non chiuso';
  const done = await new ConversationSession(async () => ({id:'x', state, output:text}), 'x').follow(() => {});
  assert.equal(done.state, state, `${state} settles`);
}
console.log('Terminal settle checks passed: COMPLETED with a trailing </tool_call> settles, reasoning split stays answer, every terminal state ends the follower');
