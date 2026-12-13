// Image chat template: dock hidden without an image model, shown with one; submit polls the job and appends the exchange.
import assert from 'node:assert/strict';
import * as generation from '../web/image-generation.js';
import { bind } from '../web/image-chat.js';

function element(tag = 'div') {
  return {
    tag, id: '', type: '', value: '', textContent: '', hidden: false, disabled: false, children: [], parent: null,
    src: '', maxLength: 0, rows: 0, min: '', max: '', step: '', placeholder: '',
    setAttribute() {}, getAttribute() { return null; }, focus() {}, remove() { this.parent?.children.splice(this.parent.children.indexOf(this), 1); },
    append(...nodes) { for (const n of nodes) { n.parent = this; n.parentElement = this; this.children.push(n); } },
    insertBefore(node) { node.parent = this; node.parentElement = this; this.children.unshift(node); },
    replaceChildren(...nodes) { this.children = []; this.append(...nodes); },
    requestSubmit() { this.onsubmit?.({ preventDefault() {} }); },
    find(id) { return this.id === id ? this : this.children.map(c => c.find?.(id)).find(Boolean) || null; },
    findTag(tag) { return this.tag === tag ? this : this.children.map(c => c.findTag?.(tag)).find(Boolean) || null; },
  };
}
const section = element('section');
const composer = element('form'); composer.id = 'composer'; section.append(composer);
globalThis.document = {
  querySelector: selector => selector === '#composer' ? composer : null,
  createElement: tag => element(tag),
};
globalThis.fetch = async () => { throw new Error('no network in this check'); };

let polls = 0;
const appended = [];
const client = () => async (path, options) => {
  if (path === '/api/images/generate' && options?.method === 'POST') return { id: 'job1', state: 'QUEUED' };
  if (path === '/api/jobs/job1') return ++polls === 1
    ? { id: 'job1', state: 'RUNNING', progress: 0.5 }
    : { id: 'job1', state: 'COMPLETED', progress: 1, imageId: 'img1', seed: 42, width: 512, height: 512, steps: 20, bytes: 1234 };
  if (path === '/api/images/img1') return { id: 'img1', mime: 'image/png', base64: 'QUJD' };
  throw new Error(`unexpected ${path}`);
};
const record = (type, text, fields = {}) => ({ type, text, ...fields });
const cleanup = bind({
  client, busy: () => false, record,
  appendExchange: async (prompt, assistant) => appended.push({ prompt, assistant }),
  appendError: async (prompt, text) => appended.push({ prompt, error: text }),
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
await new Promise(resolve => setTimeout(resolve, 3200));
assert.equal(appended.length, 1, 'one exchange appended after completion');
assert.equal(appended[0].prompt, 'a cat');
assert.equal(appended[0].assistant.attachments[0].id, 'img1');
assert.equal(dock.find('image-vary').hidden, false, 'vary offered after completion');
assert.match(dock.find('image-status').textContent, /seed 42/, 'status reports the completed generation');
generation.set({ imageModel: null });
assert.equal(dock.hidden, true, 'dock hidden again when the image model unloads');
cleanup();
console.log('Image chat checks passed: template switch, open-by-default settings panel, generate polling, exchange append, vary');
