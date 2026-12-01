import * as admission from './admission.js';
import * as native from './native.js';
import {isTerminal} from './request-state.js';
import {throttleDelay, pause} from './poll-backoff.js';

/**
 * Turns native push deltas into job snapshots. A queued delta carries no model status, so it re-reads the job:
 * otherwise a request parked for a model would show only "Queued…" instead of the waiting notice.
 */
export function pushUpdates(read, update, active = () => true) {
  let output = '', chain = Promise.resolve();
  const receive = delta => {
    output += delta.text || '';
    const shown = output; // Each delta keeps its own text: a later delta must not change an earlier, still pending update.
    chain = chain.then(async () => {
      if (!active()) return;
      if (delta.state !== 'QUEUED') { update({ state: delta.state, output: shown }); return; }
      const result = await read();
      if (active()) update({ ...result, output: shown });
    }).catch(() => {}); // A failed re-read keeps the last shown status; polling continues once the channel closes.
  };
  return { receive, settled: () => chain };
}

// The client captures credentials when the request starts, including deferred cancellation.
export class JobSession {
  constructor(client,id=null) { this.client = client; this.id = id; this.restored=!!id;this.cancelRequested = false; this.done = false; }
  async submit(body) {
    const job = await admission.submit(this,'/api/jobs',body);
    this.id = job.id;
    if (typeof job.reasoningPrefilled === 'boolean') this.reasoningPrefilled = job.reasoningPrefilled;
    if (this.cancelRequested) await this.cancel();
    return job;
  }
  async read() {
    if(!this.id)await admission.resolve(this,'/api/jobs');
    const result = await this.client(`/api/jobs/${this.id}`);
    this.done = isTerminal(result.state);
    return result;
  }
  /** Token push on the phone's channel, polling over HTTPS; resolves with the final job state. */
  async follow(update, active = () => true) {
    if(!this.id)await admission.resolve(this,'/api/jobs');
    const pushed = native.available();
    if (pushed) {
      if(this.restored){const result=await this.read();if(!active())return null;update(result);if(this.done)return result;}
      const push = pushUpdates(() => this.read(), update, active);
      await native.watch(this.id, push.receive);
      await push.settled();
      // A closed push is not a terminal job; continue with the same-ID polling below.
    }
    let throttled = 0;
    while (active()) {
      let result;
      try { result = await this.read(); throttled = 0; }
      catch (error) { const wait = throttleDelay(error, throttled++); if (wait === null) throw error; await pause(wait); continue; }
      if (!active()) break;
      if (this.done && pushed) return result; // Native terminal deltas already painted this snapshot.
      update(result);
      if (this.done) return result;
      await pause(400);
    }
    return null;
  }
  async cancel() {
    this.cancelRequested = true;
    if (this.id && !this.done) await this.client(`/api/jobs/${this.id}`, { method: 'DELETE' });
  }
}
