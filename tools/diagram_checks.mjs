// ```diagram blocks: strict spec, layered layout inside the view box, literal labels, text alternative and code fallback.
import assert from 'node:assert/strict';
import { setGlobal } from './test_globals.mjs';
class Node {
  constructor(tag){this.tag=tag;this.children=[];this.attrs={};this.dataset={};this.ownText='';}
  get classList(){return {contains:name=>(this.className||'').split(' ').includes(name)};}
  querySelector(selector){return this.find(selector)[0]??null;}
  set textContent(value){this.ownText=String(value);this.children=[];} get textContent(){return this.ownText+this.children.map(c=>c.textContent).join('');}
  append(...nodes){for(const node of nodes)this.children.push(typeof node==='string'?Object.assign(new Node('#text'),{ownText:node}):node);}
  replaceChildren(...nodes){this.children=[];this.append(...nodes);} setAttribute(k,v){this.attrs[k]=String(v);} getAttribute(k){return this.attrs[k];}
  addEventListener(){} all(){return this.children.flatMap(c=>[c,...c.all()]);} find(tag){return this.all().filter(n=>n.tag===tag);}
}
globalThis.document={createElement:tag=>new Node(tag),createElementNS:(_,tag)=>new Node(tag),createTextNode:text=>Object.assign(new Node('#text'),{ownText:String(text)})};
setGlobal('navigator', {clipboard:{writeText:async()=>{}}});
const {parse,draw}=await import('../web/message-diagram.js'),{render}=await import('../web/message-markdown.js');
const flow={title:'Order <script>flow</script>',nodes:[{id:'start',label:'Order received',shape:'round'},{id:'paid',label:'Paid?',shape:'diamond'},
  {id:'ship',label:'Ship the parcel to the customer address today'},{id:'remind',label:'Send reminder'}],
  edges:[{from:'start',to:'paid'},{from:'paid',to:'ship',label:'yes'},{from:'paid',to:'remind',label:'no'},{from:'remind',to:'paid'}]};
for(const [spec,reason] of [[{nodes:[]},/1 to 40/],[{nodes:Array.from({length:41},(_,i)=>({id:'n'+i}))},/1 to 40/],
  [{nodes:[{id:'a'},{id:'a'}]},/unique/],[{nodes:[{id:'a'}],edges:[{from:'a',to:'b'}]},/existing/]])
  assert.throws(()=>parse(JSON.stringify(spec)),reason);
assert.throws(()=>parse('{"nodes":['),SyntaxError,'a streaming block is not a diagram yet');
assert.equal(parse(JSON.stringify({nodes:[{id:'a',shape:'hexagon'}],direction:'up'})).nodes[0].shape,'box','unknown shapes and directions fall back');

const root=new Node('div');assert.ok(draw(root,JSON.stringify(flow)));
const figure=root.children[0];assert.equal(figure.find('figcaption')[0].textContent,'Order <script>flow</script>','titles are literal text');
assert.equal(figure.find('script').length,0);assert.equal(figure.find('g').length,4,'one group per node');
assert.equal(figure.find('path').filter(p=>p.attrs.class==='diagram-edge').length,4,'one arrow per edge, cycles included');
const [,,width,height]=figure.find('svg')[0].attrs.viewBox.split(' ').map(Number);
for(const rect of figure.find('rect'))assert.ok(Number(rect.attrs.x)>=0&&Number(rect.attrs.x)+Number(rect.attrs.width)<=width&&Number(rect.attrs.y)+Number(rect.attrs.height)<=height,'nodes stay inside the view box');
const tops=Object.fromEntries(figure.find('g').map((g,i)=>[flow.nodes[i].id,Number((g.children[0].attrs.y)??g.children[0].attrs.d.match(/^M[\d.]+,([\d.]+)/)[1])]));
assert.ok(tops.start<tops.paid&&tops.paid<tops.ship&&tops.ship===tops.remind,'top-down layers follow the edges, the back edge is ignored');
assert.ok(figure.find('text').every(t=>t.textContent.length<=26),'long labels wrap');
assert.deepEqual(figure.find('li').map(li=>li.textContent),['Order received → Paid?','Paid? → Ship the parcel to the customer address today (yes)','Paid? → Send reminder (no)','Send reminder → Paid?'],'text alternative lists every edge');
const wide=new Node('div');draw(wide,JSON.stringify({...flow,direction:'LR'}));const [,,w2,h2]=wide.find('svg')[0].attrs.viewBox.split(' ').map(Number);assert.ok(w2>h2,'LR lays out left to right');

const markdown=new Node('div');render(markdown,'Here:\n```diagram\n'+JSON.stringify(flow)+'\n```\nDone.');
assert.equal(markdown.find('figure').length,1,'diagram fences render as diagrams');
const broken=new Node('div');render(broken,'```diagram\n{"nodes":[{"id":"a"},{"id":"a"}]}\n```');
assert.equal(broken.find('figure').length,0);assert.ok(broken.textContent.includes('"id":"a"'),'invalid diagrams stay visible as code');
console.log('Diagram checks passed: strict spec, layers with cycles, view box bounds, literal and wrapped labels, LR, text alternative, code fallback');
const twoDiagrams=new Node('div');draw(twoDiagrams,JSON.stringify(flow));draw(twoDiagrams,JSON.stringify(flow));
const markers=twoDiagrams.all().filter(node=>node.tag==='marker').map(node=>node.attrs.id);
assert.equal(new Set(markers).size,2,'Each diagram must own its arrow marker');

const longTitle='Full title '.repeat(30),longNode='🙂'.repeat(80)+' Entire label',longEdge='Full connection '.repeat(20);
const textSpec={title:longTitle,nodes:[{id:'first',label:longNode},{id:'last',label:'Destination'},{id:'isolated',label:longNode+' isolated'}],edges:[{from:'first',to:'last',label:longEdge}]};
const textParsed=parse(JSON.stringify(textSpec));assert.equal(textParsed.title,longTitle);assert.equal(textParsed.nodes[0].label,longNode);assert.equal(textParsed.edges[0].label,longEdge);
const textRoot=new Node('div');draw(textRoot,JSON.stringify(textSpec));
assert.ok(textRoot.find('g').some(n=>n.attrs['aria-label']===longNode));assert.ok(textRoot.find('title').some(n=>n.textContent===longNode));
assert.ok(textRoot.find('li').some(n=>n.textContent.includes(longEdge)));assert.ok(textRoot.find('li').some(n=>n.textContent===longNode+' isolated'));
assert.ok(textRoot.find('text').filter(n=>n.attrs['aria-hidden']==='true').every(n=>Array.from(n.textContent).length<=20&&n.attrs['clip-path']),'only the bounded visible node text is clipped');
const parallel={nodes:[{id:'a'}],edges:Array.from({length:80},()=>({from:'a',to:'a'}))};assert.equal(parse(JSON.stringify(parallel)).edges.length,80);
assert.throws(()=>parse(JSON.stringify({...parallel,edges:[...parallel.edges,{from:'a',to:'a'}]})),/80/);
console.log('Diagram text integrity passed: full labels/title/edge/isolated-node descriptions, bounded preview, 80 parallel edges retained');
