// Regression: each node tool's approval card has its own description and label; an unlisted tool gets the neutral line.
import assert from 'node:assert/strict';
import {approvalNote,toolLabel,render} from '../web/message-tool.js';
// Every tool id the node registers (gateway AdminRoutes.managedTools, plus the legacy code ids), so a new tool must be listed here too.
const REGISTERED = ['web.search','web.fetch','web.images','deep.research','browser.open','browser.read','browser.find','browser.click','browser.type','browser.back','browser.close',
  'user.ask','documents.read','data.csv','code.run','code.execute','python.execute','project.write_file','project.read_file','project.list_files','project.edit_file',
  'project.move_file','project.delete_file','chat.search','knowledge.search','chart.create','diagram.create','math.calc','skills.read','skills.run','skills.create','mcp.tools','mcp.call'];
const CODE_TOOLS = new Set(['code.run','code.execute','python.execute']);
const NEUTRAL = 'The master must allow this tool before it runs.';
const SANDBOX = 'Runs code in the isolated sandbox, without file or network access.';
const sample = {path:'notes/a.md',name:'charts',tool:'search',server:'docs',to:'b.md'};

for (const name of REGISTERED) {
  const note = approvalNote(name, sample);
  assert.ok(note.length > 0, `${name} has an approval line`);
  assert.ok(!/[{}]/.test(approvalNote(name, {})), `${name} leaves no placeholder unfilled`);
  assert.notEqual(toolLabel(name), name, `${name} has a card label`);
  if (CODE_TOOLS.has(name)) assert.equal(note, SANDBOX, `${name} is a code tool`);
  else assert.ok(!note.includes('sandbox') && note !== NEUTRAL, `${name} must not show the code text: ${note}`);
}
// Each non-code tool has a description of its own, not a copy of another tool's.
const ownNotes = REGISTERED.filter(name => !CODE_TOOLS.has(name)).map(name => approvalNote(name, sample));
assert.equal(new Set(ownNotes).size, ownNotes.length, 'approval lines are distinct');

// An unknown tool gets the neutral line, never the code text, and its id as label.
assert.equal(approvalNote('vendor.unknown', sample), NEUTRAL);
assert.equal(toolLabel('vendor.unknown'), 'vendor.unknown');
assert.equal(approvalNote('constructor', sample), NEUTRAL, 'prototype names are not tools');
assert.equal(toolLabel('__proto__'), '__proto__');

// The calculator is labelled by name, not by its id.
assert.equal(toolLabel('math.calc'), 'Calculator');
assert.equal(approvalNote('math.calc', sample), 'Evaluates one arithmetic expression on this phone. It reads and writes nothing.');

// Arguments are inserted literally: a replacement pattern in a path is not expanded.
assert.equal(approvalNote('project.write_file', {path:'$&$1.md'}), 'Creates or replaces $&$1.md in this project. Nothing else changes.');

// The card itself: an MCP discovery card shows its own text; an unknown tool shows the neutral line.
class Node {
  constructor(tag = 'text', value = '') { this.tag = tag; this.value = value; this.children = []; this.dataset = {}; }
  set textContent(text) { this.value = String(text); this.children = []; }
  get textContent() { return this.value + this.children.map(child => child.textContent).join(''); }
  append(...nodes) { this.children.push(...nodes); }
  replaceChildren(...nodes) { this.children = [...nodes]; this.value = ''; }
  querySelectorAll(tag) { return this.all().filter(node => node.tag === tag); }
  all() { return this.children.flatMap(child => [child, ...child.all()]); }
}
globalThis.document = { createElement: tag => new Node(tag), createTextNode: text => new Node('text', text) };
globalThis.location = { origin: 'https://nodellm.local' };
const card = (name, args) => {
  const root = new Node('div');
  render(root, {type:'tool',toolRunId:'t',toolDetails:{name,state:'WAITING_APPROVAL',approval:'PENDING',arguments:args}}, async () => {});
  return root.textContent;
};
const mcp = card('mcp.tools', {});
assert.ok(mcp.includes('Lists the tools, resources and prompts'), 'mcp.tools card shows its own line');
assert.ok(!mcp.includes(SANDBOX), 'mcp.tools card does not show the code text');
const unknown = card('vendor.unknown', {});
assert.ok(unknown.includes(NEUTRAL) && !unknown.includes('sandbox'), 'unknown tool card shows the neutral line');
assert.ok(card('code.run', {code:'print(1)'}).includes(SANDBOX), 'code card keeps the sandbox line');
console.log('Tool approval text checks passed: every registered tool has its own line and label; unknown tools get the neutral line');
