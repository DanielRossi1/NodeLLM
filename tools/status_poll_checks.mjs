import assert from 'node:assert/strict';
import * as api from '../web/api.js';
import {bind} from '../web/status-page.js';
// Elements carry the DOM members the status code uses, so a missing stub member cannot hide as a section failure.
const element=()=>({textContent:'',hidden:false,title:'',disabled:false,dataset:{},attributes:{},children:[],replaceChildren(){this.children=[]},append(...nodes){this.children.push(...nodes)},setAttribute(name,value){this.attributes[name]=String(value)}});
const fields=new Map(),buttons=['resources','queue'].map(value=>({dataset:{statusTab:value},setAttribute(){}}));
globalThis.document={querySelector:selector=>{if(!fields.has(selector))fields.set(selector,element());return fields.get(selector)},querySelectorAll:()=>buttons};
const pending=[];globalThis.fetch=async path=>path==='/api/session'?new Response('{}'):new Promise((resolve,reject)=>pending.push({path,resolve,reject}));
await api.connect('fixture');const close=bind();buttons[1].onclick();
assert.deepEqual(pending.map(p=>p.path),['/api/status','/api/admin/queue']);
pending[0].reject(Error('Stale resources failure'));await new Promise(r=>setImmediate(r));
assert.equal(document.querySelector('#queue-status').textContent,'','An old tab failure must not overwrite the active tab');
pending[1].resolve(new Response('{"jobs":[]}'));await new Promise(r=>setImmediate(r));
assert.equal(document.querySelector('#queue-status').textContent,'No requests.');close();api.disconnect();
await checkServerLinks();
console.log('Status polling passed: stale resources errors cannot overwrite the queue or schedule a competing poll; server links accept only http, https and relative URLs');

async function checkServerLinks() {
  const details={children:[],replaceChildren(){this.children=[]},append(...nodes){for(const node of nodes){node.parent=this;this.children.push(node)}}};
  const base=document.querySelector;
  document.querySelector=selector=>selector==='#server-details'?details:base(selector);
  document.createElement=tag=>{const node={tag,textContent:'',href:'',target:'',rel:'',parent:null,children:[],
    replaceChildren(){this.children=[]},append(...nodes){for(const child of nodes){child.parent=this;this.children.push(child)}},
    get lastChild(){return this.children.at(-1)},replaceWith(next){const list=this.parent.children;list[list.indexOf(this)]=next;next.parent=this.parent}};return node};
  const unsafe='javascript:alert(1)',lan='https://10.0.0.5:8080/',relative='/app';
  await api.connect('fixture');const closeLinks=bind();
  const state={status:'Running',urls:[unsafe,lan,relative],hardware:{},runtimeReady:false,uptimeMs:0,threads:{},cpuTopology:{}};
  pending.at(-1).resolve(new Response(JSON.stringify(state)));
  for(let turn=0;turn<5;turn++)await new Promise(r=>setImmediate(r));
  const anchors=[];const walk=node=>{if(node.tag==='a')anchors.push(node);node.children.forEach(walk)};details.children.forEach(walk);
  const hrefs=anchors.map(anchor=>anchor.href);
  assert.deepEqual(hrefs,[lan,relative],'only http, https and relative server URLs become links');
  assert.equal(document.querySelector('#status-hardware-error').hidden,true,'a complete status page renders every hardware section without a failure note');
  assert.ok(!hrefs.some(href=>href.startsWith('javascript:')),'a javascript: URL must never reach href');
  closeLinks();api.disconnect();
}
