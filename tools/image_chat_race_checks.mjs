// Regression checks for the image chat: overlapping polls, a replaced chat, failures replacing the placeholder, seed validation.
import assert from 'node:assert/strict';
import * as generation from '../web/image-generation.js';
import { bind } from '../web/image-chat.js';
import { requestFrom, MAX_SEED } from '../web/image-params.js';
import { installDom } from './image_chat_dom.mjs';
import { fakeChat } from './image_pending_fixture.mjs';

const { section } = installDom();
const done = { id: 'job1', state: 'COMPLETED', progress: 1, imageId: 'img1', seed: 7, width: 512, height: 512, steps: 20, bytes: 9 };
const sleep = millis => new Promise(resolve => setTimeout(resolve, millis));

/** Runs one generation on a fresh template; `replies` scripts each poll, `token` is the chat identity. */
async function run({ replies, token = () => 1, generateFails = null, replaceFails = false, before = null, after = null }) {
  const chat = fakeChat(), running = [], deletes = [];
  let polls = 0, generates = 0;
  const client = () => async (path, options) => {
    if (path === '/api/images/generate') { generates++; if (generateFails) throw new Error(generateFails); return { id: 'job1', state: 'QUEUED' }; }
    if (options?.method === 'DELETE') { deletes.push(path); return { cancelled: true }; }
    if (path === '/api/jobs/job1') return replies[Math.min(polls++, replies.length - 1)]();
    throw new Error(`unexpected ${path}`);
  };
  const image = bind({
    client, busy: () => false, chatToken: token, record: chat.record, onRunning: value => running.push(value),
    beginImage: chat.begin,
    replaceImage: async (target, replacement) => { if (replaceFails) throw new Error('save failed'); return chat.replace(target, replacement); },
  });
  generation.set({ imageModel: { id: 'sd15', name: 'fixture', family: 'sd1' } });
  const dock = section.children.find(c => c.id === 'image-dock');
  const find = id => dock.find(id);
  find('image-prompt').value = 'a lighthouse';
  if (before) await before({ find, dock });
  await dock.findTag('form').onsubmit({ preventDefault() {} }).catch(() => {});
  if (after) await after({ find, dock });
  return { chat, running, deletes, generates: () => generates, polls: () => polls, find, cleanup: () => image.cleanup() };
}
const finished = () => ({ state: 'COMPLETED', ...done });

// 1. A slow poll must not overlap the next tick: one request in flight, one image in the transcript.
{
  const r = await run({ replies: [async () => { await sleep(2000); return finished(); }] });
  await sleep(3800);
  assert.equal(r.polls(), 1, 'no second poll while the first one is still in flight');
  assert.equal(r.chat.messages.filter(m => m.attachments).length, 1, 'the completed image is saved exactly once');
  assert.deepEqual(r.running, [true, false], 'running state clears after the single completion');
  r.cleanup();
}

// 2. The chat is replaced while the job runs: nothing is written to the chat, the job is cancelled, running clears.
{
  let chat = 1;
  const r = await run({ replies: [async () => ({ state: 'RUNNING', progress: 0.4 })], token: () => chat, after: async () => { chat = 2; } });
  await sleep(1500);
  assert.equal(r.chat.messages.at(-1).imageJob, true, 'the placeholder stays pending in the replaced chat, to be resolved on reopen');
  assert.equal(r.chat.messages.length, 2, 'no outcome is written for the replaced chat');
  assert.deepEqual(r.deletes, ['/api/jobs/job1'], 'the abandoned job is cancelled on the node');
  assert.deepEqual(r.running, [true, false], 'the template releases the running state');
  assert.match(r.find('image-status').textContent, /chat changed/);
  r.cleanup();
}

// 3. A failed start replaces the placeholder with the error and re-enables Generate, even when saving the error fails.
{
  const r = await run({ replies: [async () => finished()], generateFails: 'queue full' });
  assert.deepEqual(r.chat.messages.map(m => [m.type, m.text]), [['user', 'a lighthouse'], ['error', 'queue full']], 'the start error replaces the placeholder');
  assert.deepEqual(r.running, [true, false], 'running state clears after a failed start');
  assert.equal(r.find('image-generate').disabled, false, 'Generate is usable again');
  r.cleanup();
}
{
  const r = await run({ replies: [async () => finished()], generateFails: 'queue full', replaceFails: true });
  assert.deepEqual(r.running, [true, false], 'running state clears when the error cannot be saved');
  assert.equal(r.find('image-generate').disabled, false, 'Generate is usable again after a save failure');
  r.cleanup();
}

// 4. A failed job replaces the placeholder with its error, once.
{
  const r = await run({ replies: [async () => ({ id: 'job1', state: 'FAILED', error: 'out of memory' })] });
  await sleep(1500);
  assert.deepEqual(r.chat.messages.map(m => [m.type, m.text]), [['user', 'a lighthouse'], ['error', 'out of memory']], 'the job error replaces the placeholder once');
  assert.equal(r.polls(), 1, 'a terminal job is not polled again');
  r.cleanup();
}

// 5. Seed and prompt validation happen before any request reaches the node.
{
  const base = { prompt: 'x', negativePrompt: '', size: '512x512', steps: 20, cfgScale: 7, sampler: 'euler_a' };
  assert.equal(requestFrom({ ...base, seedText: '' }).request.seed, -1, 'empty seed means random');
  assert.equal(requestFrom({ ...base, seedText: '-1' }).request.seed, -1, '-1 means random');
  assert.equal(requestFrom({ ...base, seedText: '42' }).request.seed, 42);
  for (const bad of ['-5', '1.5', String(MAX_SEED + 2), '1e400']) assert.match(requestFrom({ ...base, seedText: bad }).error, /Seed must be/, `seed ${bad} refused`);
  assert.match(requestFrom({ ...base, prompt: '   ', seedText: '' }).error, /Describe/);
  const r = await run({ replies: [async () => finished()], before: async ({ find }) => { find('image-seed').value = '-5'; } });
  assert.equal(r.generates(), 0, 'an invalid seed sends no generation request');
  assert.equal(r.chat.messages.length, 0, 'an invalid seed saves nothing');
  r.cleanup();
}
console.log('Image chat race checks passed: single completion under slow polls, replaced chat discards and cancels, failed start and failed job replace the placeholder, seed validation');
