import assert from 'node:assert/strict';
import {webcrypto} from 'node:crypto';
import {exportHistory,importHistory,digest} from '../web/history-transfer.js';
import {markup as transferMarkup} from '../web/history-transfer-ui.js';
globalThis.crypto ||=webcrypto;
const sample=JSON.stringify({format:'nodellm-history',version:1,text:'x'.repeat(5990)+'🚀\\\"'.repeat(5000)});
const sha=await digest(sample);let buffer='',deleted=0,commits=0;
const calls=[];
const client=async(path,options={})=>{
 calls.push({path,...options});
 if(path==='/api/history/export')return{id:'fixture',bytes:new TextEncoder().encode(sample).length,characters:sample.length,sha256:sha};
 if(path==='/api/history/import'){const body=JSON.parse(options.body);assert.equal(body.sha256,sha);return{id:'fixture'};}
 if(options.method==='DELETE'){deleted++;return{};}
 if(path.endsWith('/commit')){commits++;assert.equal(buffer,sample);return{importedChats:2};}
 if(options.method==='POST'){
  const {offset,text}=JSON.parse(options.body);assert.equal(offset,buffer.length);assert.ok(new TextEncoder().encode(options.body).length<65536);
  assert.ok(!/[\uD800-\uDBFF]$/.test(text));buffer+=text;return{next:buffer.length};
 }
 const offset=Number(path.split('/').at(-1));let end=Math.min(offset+6000,sample.length);
 if(end<sample.length&&/[\uD800-\uDBFF]/.test(sample[end-1]))end--;
 return{text:sample.slice(offset,end),next:end,done:end===sample.length};
};
let saved='';await exportHistory(client,null,()=>{},()=>true,async text=>{saved=text;});assert.equal(saved,sample);assert.equal(deleted,1);
await importHistory(client,sample,()=>{},()=>true);assert.equal(commits,1);assert.equal(deleted,2);
let active=true;const cancelClient=async(path,options)=>{const result=await client(path,options);if(path.includes('/chunks/'))active=false;return result;};
await assert.rejects(exportHistory(cancelClient,null,()=>{},()=>active,()=>{throw Error('Should never save');}),/cancelled/);assert.equal(deleted,3);
const corrupt=async(path,options)=>path==='/api/history/export'?{...await client(path,options),sha256:'0'.repeat(64)}:client(path,options);
await assert.rejects(exportHistory(corrupt,null,()=>{},()=>true,()=>{}),/checksum/);assert.equal(deleted,4);
assert.equal(commits,1,'Cancellation/checksum failure never imports or executes anything');
console.log('History transfer JS passed: Unicode/escaping chunks below transport cap, checksums, exact roundtrip, explicit commit, cancellation and cleanup');
// The Include other versions switch sits in its own row, and one helper line says when it applies (a single conversation).
const transferHtml=transferMarkup();
const versionsSlot=transferHtml.indexOf('id="history-versions-slot"'),versionsNote=transferHtml.indexOf('id="history-versions-note"');
assert.ok(versionsSlot>0&&versionsNote>versionsSlot&&transferHtml.indexOf('<div class="actions">')>versionsNote,'the helper line follows the versions row and precedes the actions');
assert.match(transferHtml,/<p class="small muted" id="history-versions-note">All saved conversations include every version\. This switch applies when one conversation is selected\.<\/p>/,'the helper line names when the switch applies');
