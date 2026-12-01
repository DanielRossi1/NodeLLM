import assert from 'node:assert/strict';
import {checkpoint} from '../web/chat-checkpoint.js';
const callbacks=new Map();let timers=new Map(),serial=0,active=true,text='',saved=[];
globalThis.setTimeout=fn=>{const id=++serial;timers.set(id,fn);return id;};globalThis.clearTimeout=id=>timers.delete(id);
globalThis.document={visibilityState:'visible',addEventListener:(type,fn)=>callbacks.set(type,fn),removeEventListener:type=>callbacks.delete(type)};
globalThis.window={addEventListener:(type,fn)=>callbacks.set(type,fn),removeEventListener:type=>callbacks.delete(type)};
const state=checkpoint(async()=>saved.push(text),()=>active);
for(let i=0;i<100;i++){text+=String(i);state.mark();}
assert.equal(timers.size,1);assert.equal(saved.length,0);await state.flush();assert.deepEqual(saved,[text]);assert.equal(timers.size,0);
state.mark();document.visibilityState='hidden';callbacks.get('visibilitychange')();await state.flush();assert.equal(saved.length,2);
state.mark();active=false;await state.dispose();assert.equal(saved.length,2);assert.equal(callbacks.size,0);assert.equal(timers.size,0);
let complete,started=0;active=true;const delayed=checkpoint(()=>{started++;return new Promise(resolve=>{complete=resolve;});},()=>active);
delayed.mark();const flushing=delayed.flush();await Promise.resolve();assert.equal(started,1);
delayed.mark();active=false;complete();await flushing;await delayed.dispose();assert.equal(started,1,'Late writes never revive a different chat');
const noDouble=checkpoint(async()=>saved.push('terminal'),()=>true);noDouble.mark();await noDouble.dispose(false);assert.equal(saved.includes('terminal'),false,'Caller owns the single terminal snapshot');
// a streaming run is checkpointed at most every 15 s, and the next tick is armed only after a save.
const { HISTORY_CHECKPOINT_MS } = await import('../web/save-limit.js');
assert.equal(HISTORY_CHECKPOINT_MS, 15000);
const delays = [];globalThis.setTimeout = (fn, ms) => { delays.push(ms); return 1; };
let cadenceSaves = 0;const cadence = checkpoint(async () => { cadenceSaves++; }, () => true);
for (let i = 0; i < 50; i++) cadence.mark();
assert.deepEqual(delays, [15000], 'a burst of streaming updates arms one 15 s tick');
await cadence.dispose(false);
console.log('Checkpoint checks passed: coalesced streaming writes, hidden-page flush, epoch cancellation, in-flight disposal and no duplicate terminal save');
