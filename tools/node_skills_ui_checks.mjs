import assert from 'node:assert/strict';
import {append} from '../web/node-skills-ui.js';
class Node {
  constructor(tag) { this.tag=tag; this.children=[]; this.parent=null; this.attrs={}; this.hidden=false; this.disabled=false; this.ownText=''; }
  set textContent(value) { this.ownText=String(value); this.children=[]; }
  get textContent() { return this.ownText+this.children.map(node=>node.textContent).join(''); }
  append(...nodes) { for(const node of nodes) { node.parent=this; this.children.push(node); } }
  setAttribute(key,value) { this.attrs[key]=String(value); }
  getAttribute(key) { return this.attrs[key]; }
  get isConnected() { return this===body || !!this.parent?.isConnected; }
  all() { return this.children.flatMap(node=>[node,...node.all()]); }
  clear() { for(const node of this.children)node.parent=null; this.children=[]; }
  addEventListener(type,fn) { (this._listeners??={})[type]=fn; }
  showModal() { this.open=true; }
  close(value) { this.open=false; this.returnValue=value; this._listeners?.close?.(); }
}
const body=new Node('body');
globalThis.document={createElement:tag=>new Node(tag),body};
let allow=true;
const confirmations=[];
globalThis.window={confirm:message=>{confirmations.push(message);return allow;}};
const skills=[
  {name:'packaged',description:'Installed guide',source:'packaged'},
  {name:'<img onerror=x>',description:'<script>not executable</script>',source:'model',owner:'shared'},
  {name:'unknown',description:'No origin field'},
];
const calls=[],messages=[];
let active=true,refreshes=0,failure=null,pending=null;
const deferred=()=>{let resolve;const promise=new Promise(done=>{resolve=done;});return {promise,resolve};};
const client=async(path,options={})=>{
  calls.push({path,method:options.method||'GET'});
  if(failure)throw Error(failure);
  if(pending)return pending.promise;
  return options.method==='DELETE'?{deleted:true}:{name:'fixture',content:'<script>globalThis.executed=true</script>\n# Literal instructions'};
};
function mount() {
  body.clear();const root=new Node('div');body.append(root);
  append(root,skills,client,{active:()=>active,status:value=>messages.push(value),refresh:async()=>{refreshes++;root.clear();}});
  return root;
}
const rows=root=>root.children.filter(node=>node.tag==='section');
const button=(row,label)=>row.all().find(node=>node.tag==='button'&&node.textContent===label);
const pre=row=>row.all().find(node=>node.tag==='pre');
let root=mount(),[packaged,model,unknown]=rows(root);
assert.equal(calls.length,0,'Rendering never fetches text, deletes or executes a tool');
assert.ok(packaged.textContent.includes('Installed with the app'));
assert.ok(model.textContent.includes('Created by the model')&&unknown.textContent.includes('Origin unavailable'));
assert.equal(button(packaged,'Delete'),undefined);assert.equal(button(unknown,'Delete'),undefined);
assert.ok(button(model,'Delete')&&model.textContent.includes('<img onerror=x>'));
assert.equal(model.all().filter(node=>['script','img'].includes(node.tag)).length,0);
const view=button(model,'View');await view.onclick();
assert.equal(calls.at(-1).path,'/api/admin/skills/node/%3Cimg%20onerror%3Dx%3E');
assert.ok(!pre(model).hidden&&pre(model).textContent.startsWith('<script>'));
assert.equal(globalThis.executed,undefined);assert.equal(view.getAttribute('aria-expanded'),'true');
assert.equal(view.getAttribute('aria-label'),'Hide guide <img onerror=x>');
const beforeHide=calls.length;await view.onclick();assert.equal(calls.length,beforeHide);assert.ok(pre(model).hidden);
assert.equal(view.getAttribute('aria-expanded'),'false');
const dialogButton = index => body.all().find(node => node.tag === 'dialog').children[2].children[index];
let declined = button(model,'Delete').onclick(); dialogButton(0).onclick(); await declined;
assert.equal(calls.length,beforeHide);assert.equal(refreshes,0);
let deleting = button(model,'Delete').onclick(); dialogButton(1).onclick(); await deleting;
assert.equal(calls.at(-1).method,'DELETE');assert.equal(refreshes,1);
assert.ok(body.all().find(node => node.tag === 'dialog').children[1].textContent.includes('Saved chats stay unchanged'));
root=mount();model=rows(root)[1];failure='Storage unavailable';
await button(model,'View').onclick();assert.equal(messages.at(-1),'Storage unavailable');assert.ok(pre(model).hidden);
const failingDelete = button(model,'Delete').onclick(); dialogButton(1).onclick(); await failingDelete;assert.ok(messages.at(-1).includes('Refresh skills'));assert.equal(refreshes,1);
failure=null;pending=deferred();const deleteButton=button(model,'Delete');
const firstDelete = deleteButton.onclick(); dialogButton(1).onclick(); await Promise.resolve(); await Promise.resolve();
const count=calls.length;await deleteButton.onclick();assert.equal(calls.length,count,'No duplicate deletion while pending');
pending.resolve({deleted:true});await firstDelete;pending=null;
root=mount();model=rows(root)[1];pending=deferred();
const viewing=button(model,'View').onclick();const messageCount=messages.length;active=false;
pending.resolve({content:'late old-owner body'});await viewing;
assert.ok(pre(model).hidden);assert.equal(messages.length,messageCount,'Unmount drops late content and status');
active=true;pending=deferred();root=mount();model=rows(root)[1];
const stale=button(model,'View').onclick();root.clear();pending.resolve({content:'detached list body'});await stale;
assert.ok(pre(model).hidden,'Refreshing the list invalidates old row responses');
pending=null;root=mount();model=rows(root)[1];pending=deferred();
const lateDelete=button(model,'Delete').onclick();dialogButton(1).onclick();await Promise.resolve();await Promise.resolve();active=false;const beforeRefresh=refreshes;
pending.resolve({deleted:true});await lateDelete;assert.equal(refreshes,beforeRefresh,'Late deletion cannot refresh another screen');
assert.ok(calls.every(call=>call.path.startsWith('/api/admin/skills/node/')),'No job/tool/permission mutation');
// A model guide without an owner has no delete path to send to the node: no Delete button; a shared one keeps it.
{
  const root=new Node('div');body.append(root);
  append(root,[{name:'orphan-guide',description:'Model guide',source:'model'},{name:'shared-guide',description:'Shared guide',source:'model',owner:'shared'}],
    async()=>({content:'text'}),{active:()=>true,status:()=>{},refresh:async()=>{}});
  const [orphan,shared]=rows(root);
  assert.equal(button(orphan,'Delete'),undefined,'no Delete without a known owner');
  assert.ok(button(shared,'Delete'),'shared model guide keeps Delete');
}
console.log('Node skill UI checks passed: literal origin/name/body, explicit View/Hide, model-only confirmed deletion, failures, duplicate prevention, late owner/list/DELETE responses and no execution');
