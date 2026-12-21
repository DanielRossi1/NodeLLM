// Save/Share for model drawings and HTML blocks: the chosen format is built on the click, and browsers share files or download.
import assert from 'node:assert/strict';
import { setGlobal } from './test_globals.mjs';
import { installDom, Node } from './visual_dom_double.mjs';
installDom();
const created = [], downloads = [];
const createObjectURL = URL.createObjectURL;
URL.createObjectURL = blob => { created.push(blob); return createObjectURL(blob); };
const create = document.createElement.bind(document);
document.createElement = tag => { const node = create(tag); if (tag === 'a') node.click = () => downloads.push(node); return node; };
setGlobal('navigator', { clipboard: { writeText: async () => {} } });
setGlobal('window', { addEventListener() {}, removeEventListener() {} });
globalThis.File ??= class extends Blob { constructor(parts, name, options) { super(parts, options); this.name = name; } };
const { render } = await import('../web/message-markdown.js');
const { deliver } = await import('../web/message-export.js');
const settle = () => new Promise(resolve => setTimeout(resolve, 20));

const chat = new Node('div');
render(chat, '```chart\n{"type":"bar","title":"Vendite 2026","x":["Q1","Q2"],"series":[{"name":"k€","values":[1,2]}]}\n```\n' +
  '```diagram\n{"nodes":[{"id":"a"},{"id":"b"}],"edges":[{"from":"a","to":"b"}]}\n```\n```html\n<button>+1</button>\n```');
const menus = chat.all().filter(node => node.className === 'export-actions');
assert.equal(menus.length, 3, 'a chart, a diagram and an HTML block each get one export menu');
for (const menu of menus.slice(0, 2)) {
  const buttons = menu.find('button').map(button => button.textContent);
  assert.deepEqual(buttons, ['Save', 'Share'], 'visual menus offer Save and Share');
  assert.equal(menu.find('option').length, 3, 'PNG, SVG and JSON are offered');
}
assert.deepEqual(menus[2].find('option').map(option => option.textContent), ['Source (HTML) · editable source']);
assert.equal(menus[2].find('button').length, 2);

// Format choice: the file is built on Save, with its own name and type. A chart saved as JSON is the definition text.
const chart = chat.all().find(node => node.tag === 'figure' && node.className === 'chart');
const chartMenu = menus[0], select = chartMenu.find('select')[0], save = chartMenu.find('button')[0];
select.value = 'json'; select.onchange();
assert.match(chartMenu.find('span')[0].textContent, /not a picture/, 'the hint says what the source is');
await save.click(); await settle();
assert.equal(downloads.at(-1).download, 'Vendite-2026.json', 'the file takes the title and the format extension');
assert.equal(created.at(-1).type, 'application/json');
assert.equal(await created.at(-1).text(), '{"type":"bar","title":"Vendite 2026","x":["Q1","Q2"],"series":[{"name":"k€","values":[1,2]}]}', 'the source is saved as typed');
select.value = 'svg';
await chartMenu.find('button')[1].click(); await settle();
assert.equal(downloads.at(-1).download, 'Vendite-2026.svg');
assert.equal(created.at(-1).type, 'image/svg+xml', 'Share sends the vector copy as an SVG file');
assert.match(await created.at(-1).text(), /^<svg xmlns="http:\/\/www\.w3\.org\/2000\/svg"/);
assert.equal(chartMenu.find('span').at(-1).textContent, 'This browser cannot share files: downloaded instead.', 'the note says what happened');
assert.ok(chart, 'the chart is still in the chat');

// Browser without file sharing: a download, said plainly; with it: the share sheet, and a dismissed sheet is not an error.
const blob = new Blob(['x'], { type: 'image/png' }); downloads.length = 0;
assert.equal(await deliver(blob, 'chart.png', true), 'downloaded'); assert.equal(downloads.at(-1).download, 'chart.png');
const shared = []; navigator.canShare = ({ files }) => files.length === 1; navigator.share = async data => { shared.push(data); };
assert.equal(await deliver(blob, 'chart.png', true), 'shared'); assert.equal(shared[0].files[0].name, 'chart.png');
navigator.share = async () => { throw Object.assign(Error('dismissed'), { name: 'AbortError' }); };
assert.equal(await deliver(blob, 'chart.png', true), 'cancelled');
assert.equal(await deliver(blob, 'chart.png', false), 'saved', 'Save always downloads in a browser');

// The HTML source is saved as typed, named after the page; the note reports the outcome.
const page = chat.all().find(node => node.className === 'html-preview');
const htmlMenu = menus[2], htmlSave = htmlMenu.find('button')[0];
htmlMenu.find('select')[0].value = 'html';
downloads.length = 0; await htmlSave.click(); await settle();
assert.equal(downloads.at(-1).download, 'page.html');
assert.equal(htmlMenu.find('span').at(-1).textContent, 'Saved.');
assert.ok(page, 'the HTML preview stays in the chat');
console.log('Message export checks passed: menus per visual type, format choice on Save/Share, typed source files, share and download paths');
