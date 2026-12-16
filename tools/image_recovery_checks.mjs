// Reopened image chats: a placeholder whose job is terminal, gone or still running is resolved in place, never duplicated.
import assert from 'node:assert/strict';
import * as generation from '../web/image-generation.js';
import { bind } from '../web/image-chat.js';
import { normalize, pending } from '../web/chat-recovery.js';
import { installDom } from './image_chat_dom.mjs';
import { fakeChat } from './image_pending_fixture.mjs';

installDom();
generation.set({ imageModel: { id: 'sd15', name: 'fixture', family: 'sd1' } });
const JOB = 'job1', INTERRUPTED = 'Image generation was interrupted.';
const sleep = millis => new Promise(resolve => setTimeout(resolve, millis));
const user = { type: 'user', text: 'a lighthouse' };
const placeholder = (extra = {}) => ({ type: 'assistant', text: 'Generating image…', complete: false, imageJob: true, jobId: JOB, ...extra });
const done = { state: 'COMPLETED', imageId: 'img1', seed: 3, width: 512, height: 512, steps: 20, bytes: 9 };

/** Reopens a chat holding `messages`; `reply` answers each job read. A new generation request would fail the check. */
function reopen(messages, reply, token = () => 1) {
  const chat = fakeChat(); chat.messages.push(...messages);
  const posts = [], deletes = [];
  const client = () => async (path, options) => {
    if (options?.method === 'DELETE') { deletes.push(path); return {}; }
    if (options?.method === 'POST') { posts.push(path); throw new Error('no new image may be requested on reopen'); }
    if (path === `/api/jobs/${JOB}`) return reply();
    throw new Error(`unexpected ${path}`);
  };
  const image = bind({ client, busy: () => false, chatToken: token, record: chat.record, onRunning: () => {}, beginImage: chat.begin, replaceImage: chat.replace });
  return { chat, posts, deletes, image };
}

// 1. Loading: a placeholder saved without its job is interrupted; one with a job is not a text recovery run.
assert.deepEqual(normalize(placeholder({ jobId: undefined })), { type: 'error', text: INTERRUPTED, imageNote: true }, 'a placeholder without a job is interrupted once, marked as an image note');
assert.equal(pending([user, placeholder()]), undefined, 'an image placeholder is never resumed as a text answer');

// 2. Terminal job, failed: the placeholder becomes the job error; no request is sent.
{
  const r = reopen([user, placeholder()], () => ({ id: JOB, state: 'FAILED', error: 'out of memory' }));
  await r.image.resume(r.chat.messages);
  assert.deepEqual(r.chat.messages.map(m => [m.type, m.text]), [['user', 'a lighthouse'], ['error', 'out of memory']], 'the failed job replaces the placeholder once');
  assert.deepEqual(r.posts, [], 'reopening never requests a new image');
  r.image.cleanup();
}

// 3. Job gone (404 after a restart): the placeholder becomes the interruption notice.
{
  const r = reopen([user, placeholder()], () => { throw Object.assign(new Error('not found'), { status: 404 }); });
  await r.image.resume(r.chat.messages);
  assert.deepEqual(r.chat.messages.map(m => [m.type, m.text]), [['user', 'a lighthouse'], ['error', INTERRUPTED]], 'a missing job is interrupted, not duplicated');
  r.image.cleanup();
}

// 4. Terminal job, completed: the stored image replaces the placeholder.
{
  const r = reopen([user, placeholder()], () => ({ id: JOB, ...done }));
  await r.image.resume(r.chat.messages);
  assert.equal(r.chat.messages.length, 2, 'no extra row for the completed job');
  assert.equal(r.chat.messages[1].attachments[0].id, 'img1', 'the completed image is the attachment');
  assert.equal(r.chat.messages[1].imageJob, undefined, 'the placeholder marker is gone');
  r.image.cleanup();
}

// 5. Running job: polling resumes into the placeholder; two resumes at once follow the job only once.
{
  let reads = 0;
  const r = reopen([user, placeholder()], () => (++reads === 1 ? { id: JOB, state: 'RUNNING', progress: 0.3 } : { id: JOB, ...done }));
  const msgs = r.chat.messages;
  await Promise.all([r.image.resume(msgs), r.image.resume(msgs)]);
  assert.equal(reads, 2, 'one follower reads the job: one running state, then the completion');
  assert.equal(msgs.filter(m => m.attachments).length, 1, 'the image appears once');
  assert.equal(msgs.length, 2, 'the running job adds no row');
  await r.image.resume(msgs);
  assert.equal(msgs.filter(m => m.attachments).length, 1, 'a later resume finds nothing pending');
  r.image.cleanup();
}

// 6. Running job, chat replaced during the resume: the job is cancelled and the other chat is left untouched.
{
  let token = 1;
  const r = reopen([user, placeholder()], async () => ({ id: JOB, state: 'RUNNING', progress: 0.2 }), () => token);
  const resuming = r.image.resume(r.chat.messages);
  await sleep(100); token = 2;
  await resuming;
  assert.deepEqual(r.deletes, [`/api/jobs/${JOB}`], 'the job of a replaced chat is cancelled');
  assert.equal(r.chat.messages.at(-1).imageJob, true, 'the replaced chat keeps its placeholder');
  r.image.cleanup();
}
console.log('Image recovery checks passed: interrupted without a job, terminal failed/completed resolved in place, missing job interrupted, running job followed once, replaced chat cancelled');
