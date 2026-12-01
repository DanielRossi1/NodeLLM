import assert from 'node:assert/strict';
import {render,openPreset} from '../web/model-library.js';
class Element {
  children=[];dataset={};attributes={};textContent='';open=false;isConnected=true;
  constructor(tag){this.tagName=tag;this.listeners={};}
  addEventListener(type,listener){this.listeners[type]=listener;}
  dispatchEvent(event){this.listeners[event.type]?.(event);}
  append(...nodes){this.children.push(...nodes);}
  replaceChildren(...nodes){this.children=nodes;}
  setAttribute(key,value){this.attributes[key]=value;}
}
globalThis.document={createElement:tag=>new Element(tag)};
let confirmed=false;globalThis.window={confirm:()=>confirmed};
const descriptor={quantization:'Q4_K_M',declaredInputs:['text'],architecture:'llama'};
const a={id:'other',displayName:'<img src=x onerror=fail>',bytes:1024,descriptor,sha256:'abc'},b={...a,id:'active',displayName:'Selected'};
const library={active:'active',models:[a,b]},requests=[],root=new Element('div');
const action=(label,callback)=>{const node=new Element('button');node.textContent=label;node.onclick=callback;return node;};
const options={action,send:(...args)=>requests.push(args),working:false,client:()=>{throw Error('No preset fetch before expansion');},active:()=>true};
const descendants=node=>[node,...node.children.flatMap(descendants)];
render(root,library,options);
assert.deepEqual(root.children.map(row=>row.dataset.libraryModel),['active','other']);
assert.deepEqual(library.models.map(row=>row.id),['other','active'],'Rendering cannot reorder saved library data');
const [loaded,other]=root.children,details=other.children.find(node=>node.tagName==='details'),summary=details.children[0];
assert.equal(summary.children[0].textContent,a.displayName,'Names stay literal');
assert.equal(details.open,false);assert.equal(loaded.children.filter(node=>node.tagName==='button').length,0);
const load=other.children.find(node=>node.tagName==='button');assert.equal(load.textContent,'Load');
assert(!descendants(summary).includes(load),'Load is outside the expansion target');
assert.equal(requests.length,0,'Rendering never loads or downloads a model');
await load.onclick();assert.deepEqual(requests,[['/api/admin/models/other/load']]);assert.equal(details.open,false);
const remove=descendants(other).find(node=>node.textContent==='Delete model');
await remove.onclick();assert.equal(requests.length,1,'Deleting requires confirmation');
confirmed=true;await remove.onclick();assert.deepEqual(requests[1],['/api/admin/models/other',{},'DELETE']);
assert(descendants(details).includes(remove),'Deletion stays inside the expanded model');
render(root,library,{...options,working:true});assert(descendants(root).filter(n=>n.tagName==='button').every(n=>n.disabled));
render(root,{models:[],active:null},options);assert.equal(root.children[0].textContent,'No models in the library.');
const selectedDetails={open:false},selectedPreset={open:false},focused={focus(){this.focused=true;},scrollIntoView(){this.scrolled=true;}};
const selected={dataset:{libraryModel:'registry-id'},querySelector:selector=>({'.model-library-details':selectedDetails,'.model-preset':selectedPreset,'.model-preset>summary':focused})[selector]};
const targets={querySelectorAll:()=>[{dataset:{libraryModel:'capability-filename.gguf'}},selected]};
openPreset(targets,{active:'registry-id'});assert(selectedDetails.open&&selectedPreset.open&&focused.focused&&focused.scrolled,'Settings uses the registry active ID rather than the capabilities filename');
openPreset(targets,{active:null});
// BUG-017: a re-render (load progress, finished download) keeps the preset editor being edited and the open sections.
const list=new Element('div'),kv=(node,cls)=>descendants(node).find(n=>n.className===cls),card=id=>list.children.find(row=>row.dataset.libraryModel===id);
render(list,library,options);
const editing=kv(card('other'),'model-preset');editing.open=true;editing.unsaved='temperature 0.3';
kv(card('other'),'model-library-details').open=true;kv(card('other'),'model-ram-details').open=true;
const third={...a,id:'third',displayName:'Downloaded'};
render(list,{...library,models:[a,b,third],task:{state:'LOADING',modelId:'active',message:'Loading 40%'}},options);
assert.equal(kv(card('other'),'model-preset'),editing,'The same editor node, with its unsaved values, moves into the new card');
assert(editing.open&&editing.unsaved==='temperature 0.3');
assert(kv(card('other'),'model-library-details').open&&kv(card('other'),'model-ram-details').open&&!kv(card('other'),'model-source-details').open,'Open sections stay open, closed ones closed');
assert.notEqual(kv(card('third'),'model-preset'),editing);assert.notEqual(kv(card('active'),'model-preset'),editing,'Editors stay per model');
render(list,{...library,models:[b]},options);render(list,library,options);
assert.notEqual(kv(card('other'),'model-preset'),editing,'A model removed from the library does not resurrect its old editor');
render(root,library,options);assert.notEqual(kv(root.children.find(row=>row.dataset.libraryModel==='other'),'model-preset'),kv(card('other'),'model-preset'),'Lists do not share state');
// BUG-017 r1b: re-rendering while typing in a kept preset field gives the focus and caret back; focus elsewhere is not stolen.
list.contains=node=>descendants(list).includes(node);const detach=list.replaceChildren.bind(list);list.replaceChildren=(...nodes)=>{document.activeElement=null;detach(...nodes);};
const typing=new Element('textarea');Object.assign(typing,{selectionStart:3,selectionEnd:5,setSelectionRange(a,b){this.range=[a,b];},focus(){document.activeElement=this;this.focused=true;}});
kv(card('other'),'model-preset').append(typing);document.activeElement=typing;
render(list,{...library,task:{state:'LOADING',modelId:'active',message:'Loading 60%'}},options);
assert(typing.focused&&document.activeElement===typing,'The field being typed in keeps the focus');assert.deepEqual(typing.range,[3,5],'and its caret');
const outside=new Element('input');document.activeElement=outside;list.replaceChildren=detach;render(list,library,options);
assert.equal(document.activeElement,outside,'Focus outside the list is left alone');assert(!outside.focused);
// BUG-029: incomplete weights get one confirmed cleanup row naming exactly the listed files; nothing without confirmation.
const orphanList=new Element('div'),sent=[];
render(orphanList,{...library,orphans:{files:[{name:'model-x.gguf.new',bytes:2048}],bytes:2048}},{...options,send:(...args)=>sent.push(args)});
const orphanRow=orphanList.children.find(row=>row.className==='model-library-row model-orphans');assert(orphanRow,'cleanup row shown');
const cleanButton=descendants(orphanRow).find(node=>node.textContent==='Delete incomplete files');
confirmed=false;await cleanButton.onclick();assert.equal(sent.length,0,'no request without confirmation');
confirmed=true;await cleanButton.onclick();assert.deepEqual(sent[0],['/api/admin/models/orphans/delete',{names:['model-x.gguf.new']}]);
render(orphanList,library,options);assert(!orphanList.children.some(row=>row.className==='model-library-row model-orphans'),'no row without orphans');
console.log('Model library checks passed: summary/load separation, active first, literal names, lazy preset, confirmed deletion, busy and empty states, edits and focus kept across re-render, orphan cleanup');
