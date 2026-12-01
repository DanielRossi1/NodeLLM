import {HISTORY_CHECKPOINT_MS} from './save-limit.js';
// Coalesce streaming archive updates; historyStore remains responsible for serial writes and epochs.
export function checkpoint(save,active,interval=HISTORY_CHECKPOINT_MS) {
  let dirty=false,closed=false,timer=null,running=null;
  const schedule=()=>{if(!timer && !closed)timer=setTimeout(()=>{timer=null;flush();},interval);};
  function mark(){if(closed || !active())return;dirty=true;schedule();}
  function flush(){
    clearTimeout(timer);timer=null;
    if(running)return running.then(()=>dirty?flush():undefined);
    if(!dirty || !active())return Promise.resolve();
    dirty=false;
    running=Promise.resolve().then(()=>active()?save():undefined).finally(()=>{running=null;if(dirty && !closed)schedule();});
    return running;
  }
  const hidden=()=>{if(document.visibilityState==='hidden')flush();};
  document.addEventListener?.('visibilitychange',hidden);window.addEventListener?.('pagehide',flush);
  return {mark,flush,async dispose(flushFinal=true){closed=true;clearTimeout(timer);timer=null;if(!flushFinal)dirty=false;document.removeEventListener?.('visibilitychange',hidden);window.removeEventListener?.('pagehide',flush);await (flushFinal?flush():running);}};
}
