// Work project memory UI: AGENTS.md is labelled, a missing one can be drafted (never written without the editor's Save).
import assert from 'node:assert/strict';
class Node {
  constructor(tag){this.tag=tag;this.children=[];this.dataset={};this.attrs={};this.ownText='';}
  set textContent(value){this.ownText=String(value);this.children=[];} get textContent(){return this.ownText+this.children.map(c=>c.textContent).join('');}
  append(...nodes){this.children.push(...nodes);} replaceChildren(...nodes){this.children=[...nodes];} setAttribute(k,v){this.attrs[k]=v;}
  all(){return this.children.flatMap(c=>[c,...c.all()]);} find(tag){return this.all().filter(n=>n.tag===tag);}
}
globalThis.document={createElement:tag=>new Node(tag)};
const {render,memoryTemplate}=await import('../web/work-files.js');
const created=[],opened=[];const handlers={open:path=>opened.push(path),create:(path,content)=>created.push([path,content])};
const empty=new Node('div');render(empty,[{path:'main.py',bytes:10,createdBy:'user'}],handlers);
const action=empty.find('button').find(b=>b.textContent==='Create project memory');
assert.ok(action,'a project without AGENTS.md offers to create its memory');action.onclick();
assert.deepEqual(created,[['AGENTS.md',memoryTemplate]],'the draft opens in the editor; nothing is saved by the click itself');
for(const heading of ['## Preferences','## Conventions','## Decisions','## Commands'])assert.ok(memoryTemplate.includes(heading));
const withMemory=new Node('div');render(withMemory,[{path:'AGENTS.md',bytes:200,createdBy:'model'},{path:'main.py',bytes:10,createdBy:'user'}],handlers);
assert.equal(withMemory.find('button').some(b=>b.textContent==='Create project memory'),false,'no create action once AGENTS.md exists');
const memoryCard=withMemory.find('button').find(b=>b.dataset.projectPath==='AGENTS.md');
assert.ok(memoryCard.textContent.includes('Project memory')&&memoryCard.textContent.includes('Created by AI'));
assert.equal(withMemory.find('button').find(b=>b.dataset.projectPath==='main.py').textContent.includes('Project memory'),false,'only AGENTS.md is the memory');
const nested=new Node('div');render(nested,[{path:'docs/AGENTS.md',bytes:1,createdBy:'user'}],handlers);
assert.ok(nested.find('button').some(b=>b.textContent==='Create project memory'),'only the root AGENTS.md counts');
console.log('Project memory UI checks passed: label on root AGENTS.md only, draft-only create action, template sections');
