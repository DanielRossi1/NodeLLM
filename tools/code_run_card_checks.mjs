import assert from 'node:assert/strict';
import {render} from '../web/message-tool.js';
import {snapshot} from '../web/tool-display.js';
import {NO_OUTPUT,statusLine} from '../web/code-run-card.js';
class Node {
  constructor(tag='text',value=''){this.tag=tag;this.value=value;this.children=[];this.dataset={};}
  set textContent(value){this.value=value;this.children=[];}
  get textContent(){return this.value+this.children.map(child=>child.textContent).join('');}
  append(...nodes){this.children.push(...nodes);}
  all(){return this.children.flatMap(child=>[child,...child.all()]);}
  querySelectorAll(selector){return this.all().filter(child=>child.tag===selector);}
}
globalThis.document={createElement:tag=>new Node(tag)};
globalThis.location={origin:'https://nodellm.local'};
const card=(tool)=>{const root=new Node();render(root,{toolRunId:'run-1',toolDetails:{startedAt:1000,endedAt:1500,approval:'AUTHORIZED',...tool}},null,true);return root;};
const text=root=>root.textContent;
// A path run with no output on either stream: the card names the file, the status and says that both streams are empty.
const silentPath=card({name:'code.run',arguments:{path:'test_utils.py'},state:'COMPLETED',output:'Source: file test_utils.py\nStatus: ok (exit 0)\nstdout:\n(empty)\nstderr:\n(empty)',
  stdout:'',stderr:'',exitStatus:0,language:'python',source:'file test_utils.py',timedOut:false});
const silentText=text(silentPath);
assert.ok(silentText.includes('Language: python'),silentText);
assert.ok(silentText.includes('Source: file test_utils.py'),silentText);
assert.ok(silentText.includes('Status: ok (exit 0)'),silentText);
assert.equal(silentText.split(NO_OUTPUT).length-1,2,'both streams say so when empty');
assert.ok(silentPath.all().some(node=>node.tag==='h4'&&node.textContent==='Standard output'));
assert.ok(silentPath.all().some(node=>node.tag==='h4'&&node.textContent==='Standard error'));
// A failed inline run keeps its stdout and names the exception; it does not fall back to the generic Error section.
const failed=card({name:'code.run',arguments:{code:'print(x)',language:'python'},state:'FAILED',failed:true,output:'Status: error (exit 1)',
  stdout:'before\n',stderr:"NameError: name 'x' is not defined",exitStatus:1,language:'python',source:'inline code',exception:"NameError: name 'x' is not defined"});
const failedText=text(failed);
assert.ok(failedText.includes('Status: error (exit 1)'),failedText);
assert.ok(failedText.includes("Exception: NameError: name 'x' is not defined"),failedText);
assert.ok(failedText.includes('before'),failedText);
assert.ok(!failed.all().some(node=>node.tag==='h4'&&node.textContent==='Error'),'a code run is not shown as a generic error');
// A timed-out run says so; a legacy record without stream fields keeps the plain result.
assert.equal(statusLine({timedOut:true,exitStatus:1}),'Stopped: the time limit was reached.');
const legacy=card({name:'code.run',arguments:{code:'print(1)'},state:'COMPLETED',output:'1\n'});
assert.ok(legacy.all().some(node=>node.tag==='h4'&&node.textContent==='Result'),'legacy keeps Result');
assert.ok(!text(legacy).includes('Language:'),'legacy has no run details');
// Snapshot: the stream fields and run facts survive the browser save path, empty strings included.
const saved=snapshot({name:'code.run',arguments:{path:'test_utils.py'}},{output:'Source: file test_utils.py',failed:true,
  metadata:{stdout:'',stderr:'NameError: x',exitStatus:1,timedOut:false,language:'python',source:'file test_utils.py',exception:'NameError: x'}});
assert.equal(saved.stdout,''); assert.equal(saved.stderr,'NameError: x'); assert.equal(saved.exitStatus,1); assert.equal(saved.timedOut,false);
assert.equal(saved.language,'python'); assert.equal(saved.source,'file test_utils.py'); assert.equal(saved.exception,'NameError: x');
console.log('Code run card checks passed: language, source, status, exception and both streams are always shown, empty streams say so');
