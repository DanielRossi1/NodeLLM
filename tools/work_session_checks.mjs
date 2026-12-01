// Work conversation session: transient errors retry with backoff, one follower, one request per tick while a model turn runs,
// and a Work switch detaches the session so the node keeps the run.
import assert from 'node:assert/strict';
globalThis.setTimeout = fn => { fn(); return 0; }; // pauses are instant; the loops themselves are under test
const {ConversationSession, detachLiveRuns, retryDelay} = await import('../web/conversation-session.js');

assert.equal(retryDelay({status:503},0),1000);
assert.equal(retryDelay({status:503},3),8000);
assert.equal(retryDelay({status:500},7),16000,'the delay is capped');
assert.equal(retryDelay({status:429,retryAfter:2},0),2000,'rate limits keep their advised delay');
assert.equal(retryDelay(new TypeError('Failed to fetch'),0),1000,'a dropped connection is transient');
assert.equal(retryDelay({status:404},0),null,'a missing run is final');
assert.equal(retryDelay(new Error('no status'),0),null,'errors without a status are not guessed to be transient');
assert.equal(retryDelay({status:503},8),null,'a transient error is not retried forever');

// Transient failures are retried; the answer still arrives.
let reads = 0;
const flaky = new ConversationSession(async path => {
  if (path !== '/api/conversations/runs/r') throw new Error(path);
  reads++; if (reads <= 2) throw Object.assign(new Error('down'), {status:503});
  return {id:'r', state:'COMPLETED', output:'Done'};
}, 'r');
assert.equal((await flaky.follow(() => {})).output, 'Done');
assert.equal(reads, 3, 'two transient failures are retried before the answer');

// A final error stops the follower with the error.
const gone = new ConversationSession(async () => { throw Object.assign(new Error('Conversation unavailable.'), {status:404}); }, 'gone');
await assert.rejects(gone.follow(() => {}), /unavailable/);

// One follower per session: a second call joins the running loop.
let polls = 0;
const single = new ConversationSession(async () => { polls++; return {id:'s', state: polls < 3 ? 'GENERATING' : 'COMPLETED', output:'ok'}; }, 's');
const joined = single.follow(() => {}), again = single.follow(() => {});
assert.equal(joined, again, 'a second follower joins the same loop');
await joined; assert.equal(polls, 3, 'one loop polls the run, not two');

// While a model turn runs, each tick reads only its job; the run is read again once the job has ended.
const calls = [], jobStates = [
  {state:'RUNNING', output:'<think>a'}, {state:'RUNNING', output:'<think>ab'}, {state:'COMPLETED', output:'<think>abc'}];
const turn = new ConversationSession(async path => {
  calls.push(path);
  if (path === '/api/jobs/job-1') return jobStates.shift();
  if (path === '/api/conversations/runs/t') return calls.filter(p => p === path).length === 1
    ? {id:'t', state:'GENERATING', activeJob:'job-1'} : {id:'t', state:'COMPLETED', output:'Done', activeJob:null};
  throw new Error(path);
}, 't');
const shown = [];
const final = await turn.follow(run => shown.push(run.live ?? run.state));
assert.deepEqual(calls, ['/api/conversations/runs/t', '/api/jobs/job-1', '/api/jobs/job-1', '/api/jobs/job-1', '/api/conversations/runs/t'],
  'one request per tick while the job runs, then the run');
assert.deepEqual(shown.slice(0, 3), ['GENERATING', '<think>a', '<think>ab'], 'partial text is shown as it grows');
assert.equal(final.output, 'Done');

// A Work switch detaches a submitted session: its cancel leaves the run on the node; a normal cancel still stops it.
const paths = [];
let admit;
const submitting = new ConversationSession(async (path, options) => {
  paths.push(`${options?.method ?? 'GET'} ${path}`);
  if (path === '/api/conversations/runs') return new Promise(resolve => { admit = resolve; });
  return {};
});
const submission = submitting.submit({messages:[{role:'user', content:'x'}]});
detachLiveRuns();
admit({id:'kept'}); await submission;
await submitting.cancel();
assert.equal(paths.some(p => p.startsWith('DELETE')), false, 'a detached run is not cancelled when the Work view switches');

const stopped = new ConversationSession(async (path, options) => {
  paths.push(`${options?.method ?? 'GET'} ${path}`);
  if (path === '/api/conversations/runs') return new Promise(resolve => { admit = resolve; });
  return {};
});
const stoppedSubmission = stopped.submit({messages:[{role:'user', content:'y'}]});
admit({id:'stopped'}); await stoppedSubmission;
await stopped.cancel();
assert.deepEqual(paths.at(-1), 'DELETE /api/conversations/runs/stopped', 'Stop still cancels a run that is not detached');
console.log('Work session checks passed: transient errors retry with backoff, one follower, one request per tick, detached runs keep going, Stop still cancels');
