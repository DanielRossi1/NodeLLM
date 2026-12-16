// Image chat template: dock hidden without an image model, shown with one. The prompt and a pending placeholder are
// saved before the node is asked; the completed image replaces the placeholder.
import assert from 'node:assert/strict';
import * as generation from '../web/image-generation.js';
import { bind } from '../web/image-chat.js';
import { installDom } from './image_chat_dom.mjs';
import { fakeChat } from './image_pending_fixture.mjs';

const { section } = installDom();

let polls = 0, generateCalls = 0, transientPoll = true, atPost = null;
const chat = fakeChat(), runningStates = [];
const client = () => async (path, options) => {
  if (path === '/api/images/generate' && options?.method === 'POST') {
    generateCalls++; atPost = { saves: chat.saves.length, messages: chat.messages.map(m => ({ ...m })) };
    return { id: 'job1', state: 'QUEUED' };
  }
  if (path === '/api/jobs/job1') { if (transientPoll) { transientPoll = false; throw new Error('transient poll failure'); } return ++polls === 1
    ? { id: 'job1', state: 'RUNNING', progress: 0.5 }
    : { id: 'job1', state: 'COMPLETED', progress: 1, imageId: 'img1', seed: 42, width: 512, height: 512, steps: 20, bytes: 1234 }; }
  throw new Error(`unexpected ${path}`);
};
const image = bind({
  client, busy: () => false, record: chat.record, onRunning: run => runningStates.push(run),
  beginImage: chat.begin, replaceImage: chat.replace,
});
const dock = section.children.find(c => c.id === 'image-dock');
assert.ok(dock && dock.hidden, 'dock hidden without an image model');
generation.set({ imageModel: { id: 'sd15', name: 'SD 1.5 fixture', family: 'sd1' } });
assert.equal(dock.hidden, false, 'dock shown with an image model');
const form = dock.findTag('form');
assert.ok(form, 'template form mounted');
assert.equal(dock.find('image-size').children.map(o => o.value).join(','), '512x512,512x768,768x512,768x768', 'SD1 sizes offered');
assert.equal(dock.find('image-panel').hidden, false, 'settings panel starts open so the settings stay visible');
dock.find('image-options').onclick(); assert.equal(dock.find('image-panel').hidden, true, 'options toggle collapses the panel for a full-height timeline');
dock.find('image-options').onclick(); assert.equal(dock.find('image-panel').hidden, false, 'options toggle expands it again');
dock.find('image-prompt').value = 'a cat';
form.onsubmit({ preventDefault() {} });
form.requestSubmit(); // a second submit while the job runs must not start another generation
await new Promise(resolve => setTimeout(resolve, 5200));
assert.equal(generateCalls, 1, 'double submit during a running generation starts no second job');
assert.deepEqual(runningStates, [true, false], 'chat is told the generation ran, so switching chats stays blocked until the exchange is saved');
// Submit: the prompt is visible and saved, with a pending placeholder, before the node receives the request.
assert.ok(atPost.saves >= 1, 'the prompt was saved before the generation request');
assert.equal(atPost.messages[0].text, 'a cat', 'the prompt is in the transcript at submit');
assert.equal(atPost.messages[1].imageJob, true, 'a pending placeholder is in the transcript at submit');
assert.equal(atPost.messages[1].complete, false, 'the placeholder is not a finished answer');
// The job id is saved on the placeholder so a reopened chat can follow the job.
assert.ok(chat.saves.some(saved => saved[1]?.jobId === 'job1' && saved[1].imageJob === true && saved[1].complete === false), 'the job id is saved with the placeholder');
// Completion: the placeholder is replaced once by the image exchange.
assert.deepEqual(chat.messages.map(m => m.type), ['user', 'assistant'], 'one exchange after completion, no placeholder left');
assert.equal(chat.messages[0].text, 'a cat');
assert.equal(chat.messages[1].attachments[0].id, 'img1', 'the image is the attachment of the replaced placeholder');
assert.equal(chat.messages.some(m => m.imageJob), false, 'no image placeholder remains after completion');
assert.equal(dock.find('image-vary').hidden, false, 'vary offered after completion');
assert.match(dock.find('image-status').textContent, /seed 42/, 'status reports the completed generation');
// The capabilities snapshot can repeat the same model (a renamed or re-reported model): the user's slider values stay.
dock.find('image-steps').value = 33; dock.find('image-cfg').value = 11;
generation.set({ imageModel: { id: 'sd15', name: 'SD 1.5 renamed', family: 'sd1' } });
assert.equal(dock.find('image-steps').value, 33, 'the same model keeps the user steps');
assert.equal(dock.find('image-cfg').value, 11, 'the same model keeps the user CFG');
generation.set({ imageModel: { id: 'sdxl1', name: 'SDXL', family: 'sdxl' } });
assert.equal(dock.find('image-steps').value, 25, 'a different model resets to its family defaults');
assert.equal(dock.find('image-cfg').value, 5);
generation.set({ imageModel: null });
assert.equal(dock.hidden, true, 'dock hidden again when the image model unloads');
image.cleanup();
console.log('Image chat checks passed: template switch, open-by-default settings panel, prompt saved at submit, generate polling, placeholder replaced by the image');
