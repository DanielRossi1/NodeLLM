import assert from 'node:assert/strict';
import {available,copyText,selectionHolds} from '../web/message-actions.js';
assert.deepEqual(available({type:'user',text:'Hello'}),['copy','edit','delete']);
assert.deepEqual(available({type:'assistant',complete:false}),[]);
assert.deepEqual(available({type:'assistant',outputStarted:false}),[]);
assert.deepEqual(available({type:'tool',text:'Old result'}),[]);
assert.deepEqual(available({type:'assistant',complete:true}),['copy','read','regenerate','delete']);
assert.equal(copyText({type:'assistant',text:'<think>Private</think>Final',complete:true}),'Final');
assert.equal(copyText({type:'assistant',text:'Private</think>Final',reasoningPrefilled:true}),'Final');
assert.equal(copyText({type:'user',text:'<think>Literal user text'}),'<think>Literal user text');
assert.equal(copyText({type:'assistant',text:'<think>Truncated',finishReason:'LENGTH'}),'');
console.log('Chat action checks passed: valid actions only, final-answer copy excludes reasoning, tool history cannot execute');
const partial={type:'assistant',text:'Private</think>Partial final',jobId:'12345678-1234-1234-1234-123456789abc',jobState:'INTERRUPTED',complete:false,outputStarted:true,reasoningPrefilled:true};
assert.deepEqual(available(partial),['copy','delete']);assert.equal(copyText(partial),'Partial final');
assert.deepEqual(available({...partial,text:'Unclosed private thought'}),['delete']);
assert.deepEqual(available({...partial,jobState:'RUNNING'}),[]);
assert.deepEqual(available({...partial,jobState:'QUEUED'}),[]);
console.log('Interrupted action checks passed: only existing partial final can be copied, no reasoning copy or invalid regeneration');

{ const message={role:'user',content:'x'};
  assert.equal(selectionHolds({busy:false,messages:[message]},{index:0,message}),true);
  assert.equal(selectionHolds({busy:false,messages:[message]},null),false,'a cleared selection is a refusal, never a TypeError');
  assert.equal(selectionHolds({busy:true,messages:[message]},{index:0,message}),false);
  assert.equal(selectionHolds({busy:false,messages:[]},{index:0,message}),false); }
