// Selection is memory-only and is reset on authentication changes; projects persist on the node.
import { onUserReset } from './api.js';
let mode='chat',project=null,conversation=false;
export const state=()=>({mode,project,conversation});
export const projectId=()=>mode==='work'?project:null;
export function select(next,id=null,chat=false){mode=next;project=next==='work'?id:null;conversation=next==='work'&&!!id&&chat;}
export function showChat(value){conversation=!!project&&value;}
export function clear(){select('chat');}
onUserReset(() => clear());
/** A project deleted elsewhere leaves Work at the project list; other selections are unaffected. */
export function forget(id){if(mode==='work'&&project===id)select('work');}
/** Pure Back decision inside Work: the step up from the current page, or null when Work does not take Back. */
export function backStep(state, pageView, filesOpen) {
  if (pageView !== 'chat' || state.mode !== 'work') return null;
  if (!state.project) return 'chat';
  if (filesOpen) return 'files';
  if (state.conversation) return 'project';
  return 'landing';
}
