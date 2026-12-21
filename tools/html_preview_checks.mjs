// Regression checks for the HTML preview: link/form guard in the sandbox frame, and the CSP carried by the saved file.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import vm from 'node:vm';
import { PREVIEW_CSP, PORTABLE_GUARD, portableHtml } from '../web/html-preview-policy.js';

// 1. The saved file carries the same restrictive policy and keeps the model's markup.
const saved = portableHtml('<p>hi</p><script>1</script>');
assert.ok(saved.includes(`content="${PREVIEW_CSP}"`), 'saved file carries the CSP meta');
assert.ok(saved.indexOf('Content-Security-Policy') < saved.indexOf('<p>hi</p>'), 'CSP meta precedes the model markup');
for (const directive of ["default-src 'none'", "connect-src 'none'", "form-action 'none'", "base-uri 'none'", "frame-src 'none'"])
  assert.ok(PREVIEW_CSP.includes(directive), `policy has ${directive}`);
assert.ok(!PREVIEW_CSP.includes('blob:') && !PREVIEW_CSP.includes('http'), 'no network or blob sources in the policy');
assert.ok(PREVIEW_CSP.includes("font-src data:"), 'fonts come only from data: URLs');
// The live frame carries the same policy as a meta, before its script, so a frame served without the header is still restricted.
const liveFrame = fs.readFileSync(new URL('../web/sandbox-frame.html', import.meta.url), 'utf8');
assert.ok(liveFrame.includes(`http-equiv="Content-Security-Policy" content="${PREVIEW_CSP}"`), 'live frame carries the shared CSP meta');
assert.ok(liveFrame.indexOf('Content-Security-Policy') < liveFrame.indexOf('<script>'), 'live frame CSP meta precedes its script');

// The saved file also blocks link clicks and form submits before any model markup; in-page anchors still work.
assert.ok(saved.includes(`<script>${PORTABLE_GUARD}</script>`) && saved.indexOf(PORTABLE_GUARD) < saved.indexOf('<p>hi</p>'), 'saved file guard precedes the markup');
{
  const handlers = {};
  vm.runInNewContext(PORTABLE_GUARD, { document: { addEventListener: (type, handler, capture) => { handlers[type] = { handler, capture }; } } });
  const click = href => { let prevented = false; handlers.click.handler({ target: { closest: () => ({ getAttribute: () => href }) }, preventDefault() { prevented = true; } }); return prevented; };
  assert.equal(handlers.click.capture, true); assert.equal(click('https://example.com'), true); assert.equal(click('#top'), false);
  let submitted = false; handlers.submit.handler({ preventDefault() { submitted = true; } }); assert.equal(submitted, true, 'saved file blocks form submit');
}

// 2. The sandbox frame script: run it against a fake DOM and check the guards.
const html = fs.readFileSync(new URL('../web/sandbox-frame.html', import.meta.url), 'utf8');
const code = html.slice(html.indexOf('<script>') + 8, html.lastIndexOf('</script>'));
const captured = { window: [], document: [] };
const posted = [];
const parent = { postMessage(data, origin) { posted.push({ data, origin }); } };
const root = { innerHTML: '', replaced: [], querySelectorAll: () => scripts, };
const scripts = [];
const made = [];
const body = { children: [], append(...nodes) { this.children.push(...nodes); } };
const element = tag => {
  const node = { tag, textContent: '', attrs: {}, type: '', style: {}, children: [], listeners: {}, hasAttribute: () => false,
    setAttribute(name, value) { this.attrs[name] = value; }, append(...nodes) { this.children.push(...nodes); },
    addEventListener(type, handler) { this.listeners[type] = handler; }, remove() { this.removed = true; } };
  made.push(node); return node;
};
const fakeDocument = {
  addEventListener(type, handler, capture) { captured.document.push({ type, handler, capture }); },
  getElementById: () => root,
  createElement: element,
  body,
};
const window = { parent, addEventListener(type, handler) { captured.window.push({ type, handler }); } };
window.window = window;
vm.runInNewContext(code, { window, document: fakeDocument });
const clickHandler = captured.document.find(entry => entry.type === 'click');
assert.ok(clickHandler && clickHandler.capture === true, 'click guard is registered in the capture phase');
assert.ok(captured.document.some(entry => entry.type === 'submit'), 'form submit guard is registered');
const press = href => { let prevented = false; clickHandler.handler({ target: { closest: () => ({ getAttribute: () => href }) }, preventDefault() { prevented = true; } }); return prevented; };
assert.equal(press('https://example.com/page'), true, 'external link navigation is prevented');
assert.equal(press('#section'), false, 'in-page anchor is left alone');
assert.equal(press('javascript:alert(1)'), true, 'javascript: links are prevented');
let blocked = false; clickHandler.handler({ target: { closest: () => null }, preventDefault() { blocked = true; } });
assert.equal(blocked, false, 'clicks outside links are not touched');
// The model's markup is injected and its inline scripts are recreated only after the trusted parent message.
const message = { source: parent, data: { type: 'nodellm:html-preview', source: '<p>x</p><script>globalThis.ran=1</script>' } };
scripts.push({ hasAttribute: () => false, type: 'text/javascript', textContent: 'globalThis.ran=1', replaceWith(node) { this.replacement = node; } });
captured.window.find(entry => entry.type === 'message').handler(message);
assert.equal(root.innerHTML, message.data.source, 'the model markup is injected into the frame');
assert.equal(scripts[0].replacement.textContent, 'globalThis.ran=1', 'inline script is recreated inside the frame');
// A message from another window is ignored.
root.innerHTML = '';
captured.window.find(entry => entry.type === 'message').handler({ source: {}, data: message.data });
assert.equal(root.innerHTML, '', 'messages from other sources are ignored');
// The frame announces itself after its listener exists, so the parent can send the source only to a live frame.
assert.equal(posted.length, 1, 'the ready message is sent once, to the parent');
assert.equal(posted[0].data.type, 'nodellm:html-preview-ready');
assert.equal(posted[0].origin, '*', 'the opaque-origin frame posts to any parent; the parent checks event.source');
// alert, confirm and prompt cannot block (the sandbox has no allow-modals): each shows a dismissible banner with the text as text.
assert.equal(typeof window.alert, 'function', 'alert is shimmed in the frame');
window.alert('Saved <b>now</b>');
const banners = () => body.children.filter(node => node.attrs.role === 'alert');
assert.equal(banners().length, 1, 'alert shows one inline banner');
assert.equal(banners()[0].children[0].textContent, 'Message from the page: Saved <b>now</b>', 'the page message is shown as text');
assert.equal(window.confirm('Sure?'), false, 'confirm answers false');
assert.equal(window.prompt('Name?'), null, 'prompt answers null');
assert.equal(banners().length, 3, 'confirm and prompt show their banners too');
banners()[0].children[1].listeners.click();
assert.equal(banners()[0].removed, true, 'Dismiss removes the banner');
console.log('HTML preview checks passed: saved file carries the CSP meta, sandbox frame guards links and forms, in-page anchors still work, alert/confirm/prompt show inline banners');
// The export button of a rendered HTML block must save the policy-wrapped document, not the raw model source.
const markdown = fs.readFileSync(new URL('../web/message-markdown.js', import.meta.url), 'utf8');
assert.ok(markdown.includes("htmlMenu(preview, portableHtml(codeLines.join('\\n')))"), 'HTML block export uses the CSP-carrying document');
