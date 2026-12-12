import assert from 'node:assert/strict';
import {fixture} from './navigation_draft_fixture.mjs';

const project={mode:'work',project:'project',conversation:false};
const specs=[];
for(const answer of [false,true]){
  for(const action of ['open','drawerOpen','fresh','work','workOpen','home','fileAsk']){
    const workState=['workOpen','fileAsk'].includes(action)?project:
      action==='home'?{...project,conversation:true}:null;
    specs.push({name:`${action}-${answer?'accept':'decline'}`,action,answer,
      text:'Unsent original',attachment:true,workState});
  }
  specs.push({name:`unmounted-${answer?'accept':'decline'}`,action:'drawerOpen',answer,text:'Stored while Models is visible',mounted:false});
  specs.push({name:`preset-only-${answer?'accept':'decline'}`,action:'drawerOpen',answer,presetOnly:true,mounted:false});
  specs.push({name:`pending-attachment-${answer?'accept':'decline'}`,action:'drawerOpen',answer,attachment:true,pending:true});
}
specs.push({name:'version-refusal-restores-selection',action:'version',text:'Keep this draft',answer:false});
specs.push({name:'forced-identity-reset',action:'forced',text:'Must not cross identities',attachment:true});
specs.push({name:'empty-open-no-question',action:'drawerOpen',empty:true});
const results=[];
for(const spec of specs){
  const state=await fixture(spec);
  try{
    const value=await state.actions[spec.action]();const seen=state.observation();
    if(spec.action==='forced'){
      assert.equal(seen.dialogs.length,0);assert.equal(seen.resets,1);
      assert.equal(seen.deletions.length,1);assert.equal(seen.memoryDraftPending,false);
    }else if(spec.empty){
      assert.equal(seen.dialogs.length,0);assert.equal(seen.loads,1);
      assert.equal(seen.navigations.length,1);
    }else{
      assert.equal(seen.dialogs.length,1,'One explicit discard decision');
      if(!spec.answer){
        assert.equal(seen.resets+seen.loads+seen.deletions.length,0);
        assert.equal(seen.navigations.length+seen.contextChanges.length,0);
        assert.equal(seen.text,spec.presetOnly?'':spec.text||'');
        if(spec.text||spec.presetOnly)assert.equal(seen.memoryDraftPending,true);
        if(spec.action==='version')assert.equal(value,'current');
      }else{
        assert.equal(seen.resets,1);assert.equal(seen.deletions.length,spec.attachment?1:0);
        assert.equal(seen.loads,['open','drawerOpen','workOpen'].includes(spec.action)?1:0);
        if(spec.action==='fileAsk'){assert.match(seen.text,/^Help me with owned.txt/);assert.equal(seen.navigations.length,1);assert.equal(seen.contextChanges.length,1);}
        else assert.equal(seen.memoryDraftPending,false);
      }
    }
    assert.ok(seen.deletions.every(call=>call.owner==='synthetic-owner'&&call.path==='/api/attachments/owned-attachment'));
    results.push({name:spec.name,passed:true,observed:seen});
  }catch(error){results.push({name:spec.name,passed:false,error:error.stack,observed:state.observation()});}
  finally{await state.finish();}
}
{
  const state=await fixture({loadPending:true});
  const opening=state.chat.open('first');await new Promise(done=>setImmediate(done));
  const before=state.observation();let refusal;
  try{await state.actions.drawerOpen();}catch(error){refusal=error.message;}
  const after=state.observation();
  const passed=/Stop or wait/.test(refusal||'')&&after.resets===before.resets&&
    after.dialogs.length===0&&after.navigations.length===0;
  results.push({name:'busy-open-refuses-before-render-or-discard',passed,refusal});
  await state.finish();await opening;
}
{
  const state=await fixture({text:'Keep on hook error',attachment:true,answer:true});
  let error;try{await state.chat.open('other',()=>{throw Error('hook refused');});}catch(caught){error=caught.message;}
  const seen=state.observation();
  results.push({name:'hook-failure-before-clear-delete',passed:error==='hook refused'&&seen.resets===0&&
    seen.deletions.length===0&&seen.text==='Keep on hook error',observed:seen});await state.finish();
}
const report={passed:results.every(row=>row.passed),cases:results.length,
  failures:results.filter(row=>!row.passed).length,results,
  source:'Actual navigation modules and app drawer/work callbacks; explicit DOM/API/upload stand-ins.',
  browserExecuted:false,androidExecuted:false,phoneActions:0,networkCalls:0};
console.log(JSON.stringify(report,null,2));process.exitCode=report.passed?0:1;
