// Hands-free request: built by the same run builders as a typed message (runBody, runRequest), never with messages,
// with previousRun for the context, the chat's skills, and project and chat only with tools. The node contract is
// gateway ConversationRoutes (previousRun needs exactly one new message, which the voice route injects) and VoiceRoutes.
import assert from 'node:assert/strict';
import { runBody, runRequest } from '../web/conversation-session.js';

const body = runBody(['web.search', 'alarm.set'], 'run-1', { thinkingEffort: 'low', rollingContext: true });
assert.deepEqual(body, { tools: ['web.search', 'alarm.set'], parameters: { thinkingEffort: 'low', rollingContext: true }, previousRun: 'run-1' });
assert.equal(runBody([], null, {}).previousRun, undefined, 'no previous run, no field');
assert.equal('messages' in body, false, 'the builder never adds messages');

// runRequest adds skills (always), project and chat only when tools are enabled; with no tools none of them is sent
const request = runRequest(body);
assert.equal(request.messages, undefined, 'messages are never sent by hands-free (the node refuses them)');
assert.equal(request.previousRun, 'run-1');
assert.ok('skills' in request, 'skills follow the chat selection');
assert.equal(request.chat, undefined, 'no tools: no saved chat id (no sandbox of the archive)');
const plain = runRequest(runBody([], 'run-2', {}));
assert.equal(plain.previousRun, 'run-2', 'the context follows also without tools');
assert.deepEqual(plain.tools, []);

console.log('Voice request checks passed: the hands-free body uses the typed-message builders, previousRun without messages, tools and parameters as chosen');
