import { request as skillRequest } from './skill-selection.js';
import * as admission from './admission.js';
import * as native from './native.js';
import {isTerminal} from './request-state.js';
import {throttleDelay, pause, pollPause} from './poll-backoff.js';
import {projectId} from './work-context.js';
import {holdPartialTail} from './message-reasoning-split.js';
import {versions} from './chat-history.js';
import {controller as questions} from './user-question.js';
import {onUserReset} from './api.js';
// Servers older than the bound list omit it: these are the names they bind themselves.
const LEGACY_BOUND=['project','chat','baseSha'];
/** Run options shared by a typed message and a hands-free turn: the enabled tools, the parameters and the previous run (no messages). */
export function runBody(selected, previous, parameters) {
  return { tools: selected, parameters, ...(previous ? { previousRun: previous } : {}) };
}
/** Adds the request-wide options of a conversation run: the skill selection, the project and the saved chat (only with tools). */
export function runRequest(body) {
  const project = body.tools?.some(tool => tool.startsWith('project.')) ? projectId() : null;
  // The saved chat lets the node search its own archive (chat.search); the server checks that it is the caller's.
  const chat = body.tools?.length ? versions().id : null;
  return { ...body, skills: skillRequest(), ...(project ? { project } : {}), ...(chat ? { chat } : {}) };
}
const MAXIMUM_RETRIES = 8;
/** Sessions submitted or followed now. A Work switch detaches them: their runs keep going on the node. */
const live = new Set();
export function detachLiveRuns() { for (const session of live) session.detached = true; }
/** After a sign-out or key change the followers end: each one's next read is refused by the guarded client, so nothing is sent or shown. */
onUserReset(() => live.clear());
/** Delay before the next try of a failed status read; null when the error is final (4xx other than 429, or too many tries). */
export function retryDelay(error, attempt = 0) {
  if (attempt >= MAXIMUM_RETRIES) return null;
  const limited = throttleDelay(error, attempt);
  if (limited !== null) return limited;
  const transient = error?.status === undefined ? error instanceof TypeError : error.status >= 500;
  return transient ? Math.min(30000, 1000 * 2 ** Math.min(attempt, 4)) : null;
}
/** Partial text of the model turn in progress, for display only; a tool call being written is not shown as text. */
export function liveText(output){return holdPartialTail(liveTextRaw(output));}
function liveTextRaw(output){
  const text=typeof output==='string'?output:'',end=text.indexOf('</think>');
  if(end<0&&text.startsWith('<think>'))return text;
  const start=end<0?0:end+8;let offset=start,fence=null;
  for(const line of text.slice(start).split('\n')){
    const mark=/^\s*(`{3,}|~{3,})/.exec(line)?.[1];
    if(mark){if(!fence)fence=mark;else if(mark[0]===fence[0]&&mark.length>=fence.length)fence=null;}
    else if(!fence&&/^\s*<(?:tool_call|function)(?:[\s=>]|$)/.test(line))return text.slice(0,offset).trimEnd();
    offset+=line.length+1;
  }
  return text;
}

export class ConversationSession {
  constructor(client, id = null) { this.client = client; this.id = id; this.cancelRequested = false; this.done = false; this.detached = false; this.following = null; this.approving = new Set(); this.questions=null; this.waitingForUser=false; this.observers = new Set(); }
  /** Other readers of the run (hands-free) receive every run state the follower reads; the chat's own rendering is unchanged. */
  observe(listener) { this.observers.add(listener); return () => this.observers.delete(listener); }
  async submit(body) {
    live.add(this);
    let run;
    // A refused admission never starts follow(), so its session (and the client closure it holds) must leave the live set here.
    try { run = await admission.submit(this,'/api/conversations/runs',runRequest(body)); }
    catch (error) { live.delete(this); throw error; }
    this.id = run.id;
    if (typeof run.reasoningPrefilled === 'boolean') this.reasoningPrefilled = run.reasoningPrefilled;
    if (this.cancelRequested) await this.cancel();
    return run;
  }
  async read() {
    if(!this.id)await admission.resolve(this,'/api/conversations/runs');
    let run = await this.client(`/api/conversations/runs/${this.id}`);
    this.done = isTerminal(run.state);

    return run;
  }
  async approve(id,allow,expected=null) {
    if(expected?.name==='user.ask'&&allow===null){const run=await this.read();if(this.cancelRequested||this.done||run.activeTool!==id||run.state!=='WAITING_USER'||!this.questions)throw Error('This question is no longer active.');return this.questions.open(id);}
    if(!native.available() || this.cancelRequested || this.done)throw new Error('Approval is available only on the phone for an active request.');
    if(this.approving.has(id))throw new Error('Approval is already in progress.');
    this.approving.add(id);
    try {
      const run=await this.read();
      if(run.activeTool!==id || run.state!=='WAITING_APPROVAL')throw new Error('This request is no longer waiting for approval.');
      const tool=await this.client(`/api/tools/runs/${id}`);
      if(this.cancelRequested || tool.id!==id || tool.state!=='WAITING_APPROVAL')throw new Error('Request is no longer available.');
      // Denying never executes anything, so only an Allow must match the call that was shown.
      if(allow){
        // Arguments the server bound itself (never chosen by the model) are not part of the proposed call.
        const bound=new Set(tool.bound??LEGACY_BOUND);
        const proposed=Object.fromEntries(Object.entries(tool.arguments).filter(([key])=>!bound.has(key)));
        const same=expected && expected.name===tool.tool && Object.keys(expected.arguments).length===Object.keys(proposed).length && Object.entries(proposed).every(([key,value])=>expected.arguments[key]===value);
        if(!same)throw new Error('The call has changed: review its details before approving.');
      }
      return await this.client(`/api/admin/tool-approvals/${id}`,{method:'POST',body:JSON.stringify({allow})});
    }finally{this.approving.delete(id);}
  }
  /** One request per tick. While a model turn runs, only its job is read (state and partial text); the run is read otherwise. */
  async refresh(previous) {
    const job = previous?.activeJob;
    if (job) {
      const info = await this.client(`/api/jobs/${job}`).catch(() => null);
      if (info && !isTerminal(info.state)) return { ...previous, live: liveText(info.output) };
    }
    return this.read();
  }
  /** Single follower per session: a second call joins the running loop instead of polling beside it. */
  follow(update, active = () => true) {
    if (!this.following) {
      live.add(this);
      this.following = this.pump(update, active).finally(() => { this.following = null; live.delete(this); });
    }
    return this.following;
  }
  async pump(update, active) {
    let failures = 0, run = null;
    try {
      while (active()) {
        try { run = await this.refresh(run); failures = 0; }
        catch (error) { if (error?.code === 'SESSION_ENDED') return null; const wait = retryDelay(error, failures++); if (wait === null) throw error; await pause(wait); continue; }
        if (!active()) break;
        // A pending question only waits for the person: navigation stays open while the node keeps the turn.
        this.waitingForUser=run.state==='WAITING_USER';
        for (const observer of this.observers) observer(run);
        update(run);
        if(this.waitingForUser)this.questions??=questions(this.client,()=>active()&&!this.done&&!this.cancelRequested);
        this.questions?.update(run);
        if (this.done) return run;
        // 400 ms while the page is visible; a hidden page polls rarely and catches up when it returns. Observers (hands-free) need
        // realtime progress (answer, then speech) with the screen off, so a session that has them never backs off.
        await (this.observers.size ? pause(400) : pollPause());
      }
      return null;
    } finally { this.questions?.dispose(); this.questions=null; this.waitingForUser=false; }
  }
  async cancel() {
    this.cancelRequested = true;
    this.questions?.dispose();this.questions=null;
    // A detached session leaves its run on the node: reopening the conversation reattaches to it.
    if (this.detached) return;
    try { if (this.id && !this.done) await this.client(`/api/conversations/runs/${this.id}`, { method: 'DELETE' }); }
    finally { if (!this.following) live.delete(this); } // a running follower removes itself when it ends
  }
}
