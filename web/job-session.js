import * as admission from './admission.js';
import * as native from './native.js';
import {isTerminal} from './request-state.js';
import {throttleDelay, pause} from './poll-backoff.js';

/** Streamed text reaches the page at most this often; the first and the terminal delta are never held back. */
export const COALESCE_MS = 50;

/**
 * Turns native push deltas into job snapshots. A queued delta carries no model status, so it re-reads the job:
 * otherwise a request parked for a model would show only "Queued…" instead of the waiting notice.
 * Running deltas are coalesced to one repaint per [COALESCE_MS]: the text of skipped deltas is kept and shown by the
 * next repaint (a trailing timer), so no token is lost and a fast stream does not re-render the page per token.
 */
export function pushUpdates(read, update, active = () => true, clock = { now: () => Date.now(), set: (callback, millis) => setTimeout(callback, millis), clear: id => clearTimeout(id) }) {
  let output = '', chain = Promise.resolve(), lastPaint = null, held = null, timer = null;
  const paint = (state, shown) => {
    lastPaint = clock.now();
    chain = chain.then(() => { if (active()) update({ state, output: shown }); }).catch(() => {});
  };
  const flush = () => {
    if (timer !== null) { clock.clear(timer); timer = null; }
    if (held !== null) { const state = held; held = null; paint(state, output); }
  };
  const receive = delta => {
    output += delta.text || '';
    const shown = output; // Each queued delta keeps its own text: a later delta must not change an earlier, still pending update.
    if (delta.state === 'QUEUED') {
      flush();
      chain = chain.then(async () => {
        if (!active()) return;
        const result = await read();
        if (active()) update({ ...result, output: shown });
      }).catch(() => {}); // A failed re-read keeps the last shown status; polling continues once the channel closes.
      return;
    }
    held = delta.state;
    const wait = lastPaint === null || isTerminal(delta.state) ? 0 : COALESCE_MS - (clock.now() - lastPaint);
    if (wait <= 0) { flush(); return; }
    if (timer === null) timer = clock.set(() => { timer = null; flush(); }, wait);
  };
  return { receive, settled: () => { flush(); return chain; } };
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
      catch (error) { if (error?.code === 'SESSION_ENDED') return null; const wait = throttleDelay(error, throttled++); if (wait === null) throw error; await pause(wait); continue; }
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
