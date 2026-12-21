import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import * as recovery from '../web/chat-recovery.js';
import { previousRun } from '../web/chat-context.js';
import { ConversationSession } from '../web/conversation-session.js';

// 3: a plain job stopped inside <think> has reasoning only: no "Stopped" row; an answer after </think> is kept as stopped.
const row = () => ({ type: 'assistant', text: 'Response in progress…', complete: false });
let messages = []; let answer = row(); messages.push(answer);
recovery.finish(messages, answer, { state: 'CANCELLED', output: '<think>I should plan the story first' });
assert.equal(messages.includes(answer), false, 'reasoning-only stop renders nothing');
messages = []; answer = row(); messages.push(answer);
recovery.finish(messages, answer, { state: 'CANCELLED', output: '<think>plan</think>The robot woke' });
assert.equal(answer.finishReason, 'CANCELLED'); assert.equal(answer.complete, true);
messages = []; answer = { ...row(), reasoningPrefilled: true }; messages.push(answer);
recovery.finish(messages, answer, { state: 'CANCELLED', output: 'still reasoning without a closing tag' });
assert.equal(messages.includes(answer), false, 'prefilled reasoning-only stop renders nothing');
messages = []; answer = row(); messages.push(answer);
recovery.finish(messages, answer, { state: 'CANCELLED', output: '<think>x', error: 'Time limit' });
assert.equal(answer.type, 'error', 'a reported reason is still shown');

// 5: a message the hands-free sink adds (run maybe not terminal yet) never becomes the previousRun.
assert.equal(previousRun([{ type: 'user', text: 'hi' }, { type: 'assistant', text: 'a', complete: true, voiceRun: 'run-1' }]), null);
assert.equal(previousRun([{ type: 'assistant', text: 'a', complete: true, runId: 'run-1' }]), 'run-1');
assert.match(readFileSync(new URL('../web/handsfree-chat.js', import.meta.url), 'utf8'), /\{ voiceRun: run, complete: true/, 'sink answer carries no runId');

// 1: a session with observers (hands-free) polls at the visible interval even while the page is hidden.
globalThis.document = { hidden: true, addEventListener() {}, removeEventListener() {} };
let reads = 0;
const states = ['RUNNING', 'RUNNING', 'COMPLETED'];
const session = new ConversationSession(async () => ({ state: states[Math.min(reads++, 2)] }), 'run-1');
session.observe(() => {});
const started = Date.now();
await session.follow(() => {});
assert.ok(Date.now() - started < 5000 && reads >= 3, `hidden page with an observer keeps polling (${Date.now() - started} ms)`);
console.log('Stopped and voice checks passed');
// 11: the page-loaded callback receives the view that loaded, never the activity's current (possibly dead) one.
const activity = readFileSync(new URL('../android/app/src/main/java/nodellm/android/MainActivity.kt', import.meta.url), 'utf8');
assert.match(activity, /\{ view -> channel\.attach\(\); speech\.attach\(view\); voice\.attach\(view\) \}/);
console.log('Android view callback check passed');
