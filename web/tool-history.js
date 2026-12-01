import {snapshot} from './tool-display.js';
const terminal=new Set(['COMPLETED','FAILED','CANCELLED','INTERRUPTED']);
// Display-only records: neither saved arguments nor saved approval grant execution authority.
/** Run ids of guide reads that failed (usually a guessed name) and were followed by a successful guide read in the same run: the model
 *  retried, so the answer shows one guide card. A failed read with no later success stays visible. */
function supersededGuideReads(run){
  const events=run.events||[];
  const reads=events.filter(item=>item.type==='tool_start'&&item.data?.call?.name==='skills.read').map(item=>{
    const id=item.data.runId,end=events.find(other=>other.type==='tool_end'&&other.data?.runId===id);
    return {id,order:events.indexOf(item),outcome:!end?'open':end.data.result?.failed?'failed':'done'};
  });
  return new Set(reads.filter(read=>read.outcome==='failed'&&reads.some(later=>later.outcome==='done'&&later.order>read.order)).map(read=>read.id));
}
export function append(messages,run) {
  const superseded=supersededGuideReads(run);
  for(let index=messages.length-1;index>=0;index--) if(messages[index].type==='tool'&&superseded.has(messages[index].toolRunId))messages.splice(index,1);
  for(const event of run.events||[]) {
    if(event.type!=='tool_start')continue;
    const id=event.data.runId,call=event.data.call;
    if(superseded.has(id))continue;
    let record=messages.find(message=>message.type==='tool' && message.toolRunId===id);
    const events=run.events.filter(item=>item.data?.runId===id);
    const end=events.find(item=>item.type==='tool_end');
    const states=events.filter(item=>item.type==='tool_state').map(item=>item.data.state);
    let state=states.at(-1)||'QUEUED';
    if(!end && terminal.has(run.state))state='INTERRUPTED';
    const result=end?.data.result;
    if(end && !terminal.has(state))state=result.failed?'FAILED':'COMPLETED';
    const approval=state==='WAITING_APPROVAL'?'PENDING':state==='CANCELLED' || state==='INTERRUPTED'?'UNRESOLVED':'AUTHORIZED';
    const details={...snapshot(call,result),state,approval,startedAt:event.createdAt,
      ...(end?{endedAt:Math.max(event.createdAt,end.createdAt)}:{} ),
      ...(event.data.bound?{bound:event.data.bound}:{}),
      ...(typeof event.data.approvalExpiresAt==='number'?{approvalExpiresAt:event.data.approvalExpiresAt}:{})};
    const text=`${call.name}: ${state}`;
    if(record){Object.defineProperty(record,'approvalCall',{value:call,configurable:true});record.text=text;record.toolDetails=details;record.complete=terminal.has(state);continue;}
    record={type:'tool',text,complete:terminal.has(state),runId:run.id,toolRunId:id,createdAt:event.createdAt,toolDetails:details};
    Object.defineProperty(record,'approvalCall',{value:call,configurable:true});
    const answer=messages.findIndex(message=>message.type==='assistant' && message.runId===run.id);
    messages.splice(answer<0?messages.length:answer,0,record);
  }
}
export function status(state) {
  return ({WAITING_USER:'Waiting for your answer…',WAITING_APPROVAL:'Waiting for approval on the phone…',WAITING_TOOL:'Tool running…',
    GENERATING:'The model is generating a response…',QUEUED:'Queued…'})[state]||'Generating…';
}
