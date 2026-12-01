import assert from 'node:assert/strict';
import {runCase} from './chat_follow_fixture.mjs';

// Actual browser modules in an isolated VM with synthetic fetch; no server, model or device is contacted.
const cases=['terminal','transport','first-read','server-error','unauthorized','missing','output-then-missing',
  'history-off','saved-before-off','save-after-attach','lost-save','cancel-ack-lost','cancelled-terminal',
  'interrupted-terminal','failed-terminal','stop-error','reset-error','save-before-admit','rejected','admission-unknown'];
const records=[];
for(const kind of ['job','conversation'])for(const scenario of cases){
  const row=await runCase(kind,scenario);records.push(row);
  assert.equal(row.admissionPosts,scenario==='save-before-admit'?0:1,`${kind}/${scenario}: one admission only`);
  assert.equal(row.busy,false,`${kind}/${scenario}: no stuck client`);
  assert.equal(row.lateStoredBytesUnchanged,true,`${kind}/${scenario}: old identity cannot overwrite the new chat`);
  assert.equal(row.reopenExtraPosts||0,0,`${kind}/${scenario}: reopening never submits again`);
  if(['transport','first-read','server-error'].includes(scenario)){
    assert.equal(row.deletes,0,`${kind}/${scenario}: recoverable saved request stays on the node`);
    assert.equal(row.livePending,true);
    assert.equal(row.reopenCompleted,true);
  }
  if(['history-off','saved-before-off','save-after-attach','lost-save'].includes(scenario)){
    assert.equal(row.deletes,1,`${kind}/${scenario}: no acknowledged saved correlation to leave unattended`);
    if(scenario==='history-off')assert.equal(row.storedMessages,0);
  }
  if(['cancelled-terminal','interrupted-terminal','failed-terminal'].includes(scenario)){
    assert.equal(row.livePending,false);
    assert.equal(row.afterReopenPending,false);
    assert.equal(row.reopenExtraReads,0);
    assert.equal(row.deletes,0);
    assert.equal(row.partialTextContains,true);
    if(kind==='conversation')assert.equal(row.reasoningKept,true);
  }
  if(scenario==='cancel-ack-lost'){
    assert.equal(row.deletes,1);
    assert.equal(row.livePending,true,'An unconfirmed cancellation cannot be called terminal');
  }
  if(scenario==='admission-unknown'){
    assert.equal(row.receiptGets,1);
    assert.equal(row.deletes,0,'Never cancel an unknown admission ID');
  }
  if(['missing','output-then-missing','save-after-attach','saved-before-off','lost-save','stop-error'].includes(scenario)){
    assert.equal(row.afterReopenPending,false,`${kind}/${scenario}: confirmed terminal state becomes inert`);
  }
}
console.log(`Chat follow checks passed: ${records.length} actual-module synthetic flows; no admission replay, saved reconnection, terminal retention, history-off and identity isolation`);
