// Save/Share for model drawings and HTML blocks: buttons under each one; browsers share files or fall back to a download.
import assert from 'node:assert/strict';
import { setGlobal } from './test_globals.mjs';
class Node {
  constructor(tag){this.tag=tag;this.children=[];this.attrs={};this.dataset={};this.ownText='';this.className='';this.style={};}
  set textContent(value){this.ownText=String(value);this.children=[];} get textContent(){return this.ownText+this.children.map(c=>c.textContent).join('');}
  append(...nodes){for(const node of nodes)this.children.push(typeof node==='string'?Object.assign(new Node('#text'),{ownText:node}):node);}
  replaceChildren(...nodes){this.children=[];this.append(...nodes);} setAttribute(k,v){this.attrs[k]=k==='style'?'':String(v);} getAttribute(k){return this.attrs[k];}
  removeAttribute(k){delete this.attrs[k];} cloneNode(){const copy=new Node(this.tag);copy.attrs={...this.attrs};copy.children=this.children.map(c=>c.cloneNode());return copy;}
  addEventListener(){} remove(){} click(){clicked.push(this);} all(){return this.children.flatMap(c=>[c,...c.all()]);} find(tag){return this.all().filter(n=>n.tag===tag);}
  querySelector(selector){return selector==='figcaption'?this.find('figcaption')[0]:null;} querySelectorAll(selector){return selector==='*'?this.all():this.find('button');}
}
const clicked=[];
globalThis.document={createElement:tag=>new Node(tag),createElementNS:(_,tag)=>new Node(tag),createTextNode:text=>Object.assign(new Node('#text'),{ownText:String(text)}),body:new Node('body')};
setGlobal('navigator', {clipboard:{writeText:async()=>{}}});globalThis.window={addEventListener(){},removeEventListener(){}};
globalThis.File??=class extends Blob{constructor(parts,name,options){super(parts,options);this.name=name;}};
const {render}=await import('../web/message-markdown.js'),{deliver,actions,standalone}=await import('../web/message-export.js');
const labels=root=>root.find('button').map(b=>b.textContent);
const chat=new Node('div');render(chat,'```chart\n{"type":"bar","title":"Vendite 2026","x":["Q1","Q2"],"series":[{"name":"k€","values":[1,2]}]}\n```\n'+
  '```diagram\n{"nodes":[{"id":"a"},{"id":"b"}],"edges":[{"from":"a","to":"b"}]}\n```\n```html\n<button>+1</button>\n```');
assert.equal(chat.find('figure').filter(f=>labels(f).includes('Save image')&&labels(f).includes('Share')).length,2,'charts and diagrams get Save image and Share');
const preview=chat.all().find(n=>n.className==='html-preview');assert.ok(labels(preview).includes('Save file')&&labels(preview).includes('Share'),'HTML blocks save as a file');
// Browser without file sharing: a download, said plainly; with it: the system share sheet, and a dismissed sheet is not an error.
const blob=new Blob(['x'],{type:'image/png'});clicked.length=0;
assert.equal(await deliver(blob,'chart.png',true),'downloaded');assert.equal(clicked.at(-1).download,'chart.png');
const shared=[];navigator.canShare=({files})=>files.length===1;navigator.share=async data=>{shared.push(data);};
assert.equal(await deliver(blob,'chart.png',true),'shared');assert.equal(shared[0].files[0].name,'chart.png');
navigator.share=async()=>{throw Object.assign(Error('dismissed'),{name:'AbortError'});};assert.equal(await deliver(blob,'chart.png',true),'cancelled');
assert.equal(await deliver(blob,'chart.png',false),'saved','Save always downloads in a browser');
// The HTML source is saved as typed, named after the given title; the note reports the outcome.
const page=new Node('section'),bar=actions(page,{title:'Contatore clic',source:'<button>+1</button>'});clicked.length=0;
await bar.find('button').find(b=>b.textContent==='Save file').onclick();
assert.equal(clicked.at(-1).download,'Contatore-clic.html');assert.equal(bar.find('span').at(-1).textContent,'Saved.');
// CSP rejects style attributes. The portable SVG must retain geometry, colors, typography and line styles anyway.
const plot=new Node('svg'),mark=new Node('path'),text=new Node('text');plot.setAttribute('viewBox','0 0 640 320');
mark.setAttribute('d','M1,2L3,4');mark.setAttribute('tabindex','0');plot.append(mark,text);
const styles=new Map([[plot,{fill:'none'}],[mark,{fill:'rgb(42, 120, 214)',stroke:'rgb(8, 9, 10)','stroke-width':'2px','stroke-dasharray':'3px, 4px'}],
  [text,{fill:'rgb(238, 243, 232)','font-family':'system-ui','font-size':'13px','text-anchor':'middle'}]]);
globalThis.getComputedStyle=node=>({getPropertyValue:name=>styles.get(node)?.[name]||''});
globalThis.XMLSerializer=class{serializeToString(node){return JSON.stringify(node);}};
const original=JSON.stringify(plot),portable=standalone(plot),copy=JSON.parse(portable.svg);
assert.equal(portable.width,640);assert.equal(portable.height,320);assert.equal(copy.attrs.xmlns,'http://www.w3.org/2000/svg');
assert.equal(copy.children[0].attrs.fill,styles.get(mark).fill);assert.equal(copy.children[0].attrs.stroke,styles.get(mark).stroke);
assert.equal(copy.children[0].attrs['stroke-dasharray'],'3px, 4px');assert.equal(copy.children[0].attrs.d,'M1,2L3,4');
assert.equal(copy.children[1].attrs['font-family'],'system-ui');assert.equal(copy.children[1].attrs['text-anchor'],'middle');
assert.ok([copy,...copy.children].every(node=>!('style' in node.attrs)&&!('tabindex' in node.attrs)));
assert.equal(JSON.stringify(plot),original,'export leaves the live SVG unchanged');
console.log('Message export checks passed: actions/delivery and CSP-safe standalone SVG colors/typography/geometry, live SVG preserved');
