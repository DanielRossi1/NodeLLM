import assert from 'node:assert/strict';
import {render,openPreset} from '../web/model-library.js';
import {apply as applyFit} from '../web/model-fit.js';
class Element {
  children=[];dataset={};attributes={};textContent='';open=false;isConnected=true;
  constructor(tag){this.tagName=tag;this.listeners={};}
  addEventListener(type,listener){this.listeners[type]=listener;}
  dispatchEvent(event){this.listeners[event.type]?.(event);}
  append(...nodes){this.children.push(...nodes);}
  replaceChildren(...nodes){this.children=nodes;}
  setAttribute(key,value){this.attributes[key]=value;}
  showModal(){this.open=true;}
  close(value){this.open=false;this.returnValue=value;this.listeners.close?.();}
}
const bodyElement=new Element('body');
globalThis.document={createElement:tag=>new Element(tag),body:bodyElement};
const answerDialog=ok=>{bodyElement.children.find(node=>node.tagName==='dialog').children[2].children[ok?1:0].onclick();};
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
assert.equal(details.open,false);assert.deepEqual(loaded.children.filter(node=>node.tagName==='button').map(node=>node.textContent),['Reload'],'The loaded row offers Reload, not Load');
const load=other.children.find(node=>node.tagName==='button');assert.equal(load.textContent,'Load');
assert(!descendants(summary).includes(load),'Load is outside the expansion target');
assert.equal(requests.length,0,'Rendering never loads or downloads a model');
await load.onclick();assert.deepEqual(requests,[['/api/admin/models/other/load']]);assert.equal(details.open,false);
const remove=descendants(other).find(node=>node.textContent==='Delete model');
let removing=remove.onclick();answerDialog(false);await removing;assert.equal(requests.length,1,'Deleting requires confirmation');
removing=remove.onclick();answerDialog(true);await removing;assert.deepEqual(requests[1],['/api/admin/models/other',{},'DELETE']);
assert(descendants(details).includes(remove),'Deletion stays inside the expanded model');
render(root,library,{...options,working:true});assert(descendants(root).filter(n=>n.tagName==='button'&&!String(n.className).startsWith('model-context')).every(n=>n.disabled));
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
let cleaning=cleanButton.onclick();answerDialog(false);await cleaning;assert.equal(sent.length,0,'no request without confirmation');
cleaning=cleanButton.onclick();answerDialog(true);await cleaning;assert.deepEqual(sent[0],['/api/admin/models/orphans/delete',{names:['model-x.gguf.new']}]);
render(orphanList,library,options);assert(!orphanList.children.some(row=>row.className==='model-library-row model-orphans'),'no row without orphans');
// Kind filter: image-generation models (descriptor.imageFamily) separate from classic text models.
const draw={...a,id:'draw',displayName:'Draw',descriptor:{...descriptor,imageFamily:'sd1'}},kindList=new Element('div'),kindIds=()=>kindList.children.filter(row=>row.dataset.libraryModel).map(row=>row.dataset.libraryModel);
render(kindList,{active:null,models:[a,draw]},{...options,kindFilter:'image'});assert.deepEqual(kindIds(),['draw'],'Image filter keeps only image-generation models');
render(kindList,{active:null,models:[a,draw]},{...options,kindFilter:'text'});assert.deepEqual(kindIds(),['other'],'Text filter keeps only classic text models');
render(kindList,{active:null,models:[a,draw]},options);assert.deepEqual(kindIds(),['other','draw'],'No filter keeps every model');
render(kindList,{active:null,models:[a]},{...options,kindFilter:'image'});assert(kindList.children.some(node=>/No image-generation models/.test(node.textContent||'')),'An empty image filter says so');
// Image rows: the size and family, no text-GGUF wording and no RAM-estimate section; the verdict line comes from the library payload only.
{
  const imageList=new Element('div'),sdModel={...a,id:'sd15',displayName:'SD 1.5',bytes:2*2**30,descriptor:{...descriptor,quantization:'GGUF type not declared',imageFamily:'sd1'}};
  render(imageList,{active:null,models:[sdModel],memory:{sd15:{fit:'LIKELY_FITS'}}},options);
  const imageRow=imageList.children[0],all=descendants(imageRow),texts=all.map(node=>node.textContent).filter(Boolean).join(' | ');
  assert(all.some(node=>node.textContent==='Image model · 2.00 GiB · SD1'),'Image rows read: Image model · size · SD1');
  assert.doesNotMatch(texts,/GGUF type|RAM fit|Calculating/,'Image rows never show text-model RAM or GGUF wording');
  assert(!all.some(node=>node.className==='model-ram-details'),'Image rows have no memory-estimate section');
  const fitNode=all.find(node=>node.dataset?.fitLabel!==undefined);imageRow.querySelector=()=>fitNode;
  const estimated=(memory,extra={})=>{applyFit(imageRow,memory,extra);return {text:fitNode.textContent,state:imageRow.dataset.fit};};
  const GIB=2**30;
  assert.deepEqual(estimated({fit:'LIKELY_FITS',estimatedRequiredBytes:Math.round(1.5*GIB),imageWidth:512,imageHeight:512,basis:'ESTIMATE'}),
    {text:'Estimated RAM at 512×512: 1.50 GiB · Likely to fit',state:'LIKELY_FITS'},'A positive image estimate shows its canvas, number and verdict');
  assert.deepEqual(estimated({fit:'INSUFFICIENT',estimatedRequiredBytes:3*GIB,imageWidth:1024,imageHeight:1024,basis:'ESTIMATE'}),
    {text:'Estimated RAM at 1024×1024: 3.00 GiB · Not enough',state:'INSUFFICIENT'},'An insufficient estimate is shaded through its state');
  assert.deepEqual(estimated({fit:'UNKNOWN',estimatedRequiredBytes:null,imageWidth:null,imageHeight:null,reason:'There is no RAM estimate for image family "future".'}),
    {text:'Estimated RAM unknown · Cannot determine · There is no RAM estimate for image family "future".',state:'UNKNOWN'},'Unknown shows no number, with its reason');
  assert.deepEqual(estimated(undefined),{text:'Cannot determine · no RAM estimate in the library',state:'UNKNOWN'},'A missing payload entry shows no number');
  assert.deepEqual(estimated({fit:'LIKELY_FITS',estimatedRequiredBytes:GIB,imageWidth:512,imageHeight:512},{loaded:true}),{text:'Already loaded',state:'LOADED'},'The loaded image row says so');
  const textRow=(()=>{const list=new Element('div');render(list,{active:null,models:[a]},options);return list.children[0];})();
  assert(descendants(textRow).some(node=>node.className==='model-ram-details'),'Text rows keep their memory estimate');
}
render(kindList,{active:null,models:[draw]},{...options,kindFilter:'text'});assert(kindList.children.some(node=>/No text models/.test(node.textContent||'')),'An empty text filter says so');
console.log('Model library checks passed: summary/load separation, active first, literal names, lazy preset, confirmed deletion, busy and empty states, edits and focus kept across re-render, orphan cleanup');
// Context slider beside Load: its choice is sent with Load, an impossible window disables Load, and a loaded row shows measured numbers.
{
  const MIB=2**20,make=(context,placement,reason=null)=>({context,placement,residentWeightsBytes:MIB,streamedWeightsBytes:0,kvBytes:MIB,marginBytes:MIB,budgetBytes:MIB,maximumTokens:context/2,reason});
  const choice={minimum:2048,maximum:8192,default:2048,minimumReason:'reason',maximumReason:'max',kvFormat:'F16',savedManual:false,rows:[make(2048,'RAM'),make(4096,'RAM'),make(8192,'IMPOSSIBLE','No fit')]};
  const sent=[],list=new Element('div'),lib={active:null,models:[{...a,id:'sl'}]};
  const sliderOptions={...options,send:(...args)=>sent.push(args),client:async path=>{if(path.endsWith('/context-choice'))return choice;throw Error('preset');}};
  render(list,lib,sliderOptions);await new Promise(r=>setTimeout(r,0));
  const card=list.children[0],range=descendants(card).find(n=>n.tagName==='input'),button=card.children.find(n=>n.tagName==='button');
  assert(range,'Slider sits in the row');assert.equal(range.max,2);
  const line=descendants(card).find(n=>n.className==='model-context-line'),panel=descendants(card).find(n=>n.className==='model-context-panel');
  assert.equal(line.textContent,'Context 2K · All in RAM','Collapsed: one compact line');assert.equal(panel.hidden,true,'The slider panel starts closed');
  await button.onclick();assert.deepEqual(sent[0],['/api/admin/models/sl/load'],'Untouched Automatic sends no context');
  range.value=1;range.listeners.input();await button.onclick();assert.deepEqual(sent[1],['/api/admin/models/sl/load',{contextSize:4096}]);
  range.value=2;range.listeners.input();assert.equal(button.disabled,true,'Impossible window disables Load');await button.onclick();assert.equal(sent.length,2,'Nothing is sent for an impossible window');
  const shown=new Element('div');render(shown,{active:'sl',models:[{...a,id:'sl'}],engineMemory:{contextSize:4096,weightsBufferBytes:MIB,kvBufferBytes:MIB},weightLoad:{loadMode:'RESIDENT'}},sliderOptions);
  assert(descendants(shown).some(n=>String(n.textContent).startsWith('Measured after load: 4,096 tokens')),'Loaded row shows measured numbers');
  // The loaded row has the same compact line and slider; its button is Reload and applies the chosen window; the measured line stays.
  const loadedChoice={...choice,loaded:true,loadedContext:4096,rows:[make(2048,'RAM'),make(4096,'STREAMED'),make(8192,'RAM')]};
  const reloads=[],loadedRow=new Element('div');
  render(loadedRow,{active:'sl',models:[{...a,id:'sl'}],engineMemory:{contextSize:4096}},{...sliderOptions,send:(...args)=>reloads.push(args),client:async()=>loadedChoice});await new Promise(r=>setTimeout(r,0));
  const reloadCard=loadedRow.children[0],reload=reloadCard.children.find(n=>n.tagName==='button'),reloadRange=descendants(reloadCard).find(n=>n.tagName==='input');
  assert.equal(reload.textContent,'Reload');assert.equal(reloadRange.value,1,'A loaded model starts at the window in use');
  assert.equal(descendants(reloadCard).find(n=>n.className==='model-context-line').textContent,'Context 4K · Streaming — slower');
  await reload.onclick();assert.deepEqual(reloads[0],['/api/admin/models/sl/load'],'Reload without a change keeps the preset');
  reloadRange.value=2;reloadRange.listeners.input();await reload.onclick();assert.deepEqual(reloads[1],['/api/admin/models/sl/load',{contextSize:8192}],'Reload applies the new context');
  console.log('Model library slider checks passed: choice sent with Load, impossible window disables Load, measured line, Reload on the loaded row');
}
