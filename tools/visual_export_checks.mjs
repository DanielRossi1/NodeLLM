// Static exports of every drawn visual type (bar, line, pie, diagram): one layout, SVG output with inlined styles, no external
// references, the PNG path is covered by tools/visual_export_browser_checks.py in a real browser.
import assert from 'node:assert/strict';
import { setGlobal } from './test_globals.mjs';
import { installDom, Node, serialize } from './visual_dom_double.mjs';
installDom();
setGlobal('navigator', {});
const { draw: chart } = await import('../web/message-chart.js');
const { draw: diagram } = await import('../web/message-diagram.js');
const { vectorSvg, wrapText } = await import('../web/visual-export.js');
const { visualMenu, htmlMenu } = await import('../web/message-export.js');

const measure = (text, font) => String(text).length * 7;
assert.deepEqual(wrapText('short', '600 17px x', 640, 3, measure), ['short']);
const long = wrapText('Ogni parola '.repeat(30), '600 17px x', 300, 3, measure);
assert.equal(long.length, 3, 'titles wrap to at most three lines');
assert.ok(long.at(-1).endsWith('…'), 'a cut title ends with an ellipsis');
assert.ok(long.every(line => measure(line, '') <= 300), 'each line fits the width');
assert.deepEqual(wrapText('ab漢字cd', '', 14, 5, measure), ['ab', '漢字', 'cd'], 'wrapping works per code point');

const bar = { type: 'bar', title: 'Sales <b>by</b> quarter', x: ['Q1', 'Q2', 'Q3'], series: [{ name: '2025', values: [12, 18, null] }, { name: '2026', values: [15, -3, 14] }], unit: 'k€' };
const line = { type: 'line', x: ['Jan', 'Feb', 'Mar'], series: [{ name: 'Temp', values: [3, null, 9] }] };
const pie = { type: 'pie', x: ['A', 'B'], series: [{ name: 'Share', values: [3, 1] }] };
const flow = { title: 'Order <script>flow</script>', nodes: [{ id: 'start', label: 'Order received', shape: 'round' }, { id: 'paid', label: 'Paid?', shape: 'diamond' },
  { id: 'ship', label: 'Ship the parcel' }, { id: 'remind', label: 'Send reminder' }],
  edges: [{ from: 'start', to: 'paid' }, { from: 'paid', to: 'ship', label: 'yes' }, { from: 'paid', to: 'remind', label: 'no' }, { from: 'remind', to: 'paid' }] };

const cases = [
  ['bar', () => chart(parent(), JSON.stringify(bar)), 688, 452],
  ['line', () => chart(parent(), JSON.stringify(line)), 688, 368],
  ['pie', () => chart(parent(), JSON.stringify(pie)), 688, 404],
  ['diagram', () => diagram(parent(), JSON.stringify(flow)), 426, 361],
];
function parent() { return new Node('div'); }

for (const [name, make, width, height] of cases) {
  const figure = make();
  const text = await vectorSvg(figure).text();
  assert.match(text, /^<svg xmlns="http:\/\/www\.w3\.org\/2000\/svg" width="\d+" height="\d+" viewBox="0 0 \d+ \d+">/, `${name}: SVG root with namespace and size`);
  assert.ok(text.includes(`width="${width}" height="${height}"`), `${name}: static size ${width}x${height}, got ${text.slice(0, 120)}`);
  assert.ok(!/var\(|style=|<script|foreignObject|href=|xlink|<image|https?:/.test(text.replaceAll('http://www.w3.org/2000/svg', '')), `${name}: no CSS variables, style attributes, scripts, or external references`);
  assert.ok(!text.includes('tabindex'), `${name}: interactive attributes stay in the live chat`);
  assert.ok(text.includes('fill="rgb(31, 36, 33)"'), `${name}: the figure background is the theme panel colour`);
  assert.ok(text.includes('fill="rgb(238, 243, 232)"') || text.includes('fill="rgb(20, 21, 22)"'), `${name}: text carries explicit colour`);
  console.log(`${name}: ${width}x${height} SVG ${text.length} bytes`);
}
const barText = await vectorSvg(cases[0][1]()).text();
assert.ok(barText.includes('Sales &lt;b&gt;by&lt;/b&gt; quarter'), 'titles are escaped text in the SVG');
assert.ok(barText.includes('Unit: k€') && barText.includes('>2025<') && barText.includes('>2026<'), 'unit and legend are exported');
assert.ok(barText.includes('rgb(200, 80, 10)') && barText.includes('rgb(10, 120, 200)'), 'bars and legend swatches use the series colours');
const diagramText = await vectorSvg(cases[3][1]()).text();
assert.ok(diagramText.includes('Order &lt;script&gt;flow&lt;/script&gt;') && !diagramText.includes('<script>'), 'diagram titles are escaped text');
assert.ok(diagramText.includes('marker-end="url(#'), 'arrowheads reference a marker inside the same document');
assert.ok(/<marker[^>]*id="diagram-arrow-/.test(diagramText), 'the arrowhead marker is exported with the diagram');
// The live figure keeps its interaction attributes after an export.
const live = cases[0][1](), before = serialize(live);
await vectorSvg(live).text(); assert.equal(serialize(live), before, 'export leaves the live drawing unchanged');
assert.throws(() => vectorSvg(new Node('figure')), /Nothing drawn/);

// Menus: each format is labelled static or source, and the chat renderer attaches the same menu to every visual type.
const figure = cases[1][1]();
const menu = visualMenu(figure, JSON.stringify(line));
const options = menu.find('option').map(option => option.textContent);
assert.deepEqual(options, ['Image (PNG) · static picture', 'Vector (SVG) · static picture', 'Source (JSON) · editable source']);
const preview = new Node('section'); preview.className = 'html-preview';
const page = htmlMenu(preview, '<p>ok</p>');
assert.deepEqual(page.find('option').map(option => option.textContent), ['Source (HTML) · editable source']);
console.log('Visual export checks passed: wrapping, static SVG for bar, line, pie and diagram, escaped text, inlined styles, menus');
