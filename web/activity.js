import { openDialog } from './dialog-open.js';
import * as api from './api.js';
import {markup,paint} from './activity-view.js';
export {markup};
export function bind(client){
  const dialog=document.querySelector('#activity-dialog'),button=document.querySelector('#profile-activity');let active=true,data=null,mode='daily',loading=false;
  const scroller=dialog.querySelector('.activity-scroll');
  const observer=new ResizeObserver(()=>{if(dialog.open)scroller.scrollLeft=scroller.scrollWidth;});observer.observe(scroller);
  const status=message=>{if(active)dialog.querySelector('#activity-status').textContent=message;};
  button.onclick=async()=>{
    if(!api.connected() || loading)return;
    openDialog(dialog);loading=true;status('Loading your activity…');dialog.querySelector('#activity-body').hidden=true;
    try{data=await client('/api/activity');if(!active)return;paint(dialog,data,mode);dialog.querySelector('#activity-body').hidden=false;status('');}
    catch(error){status(error.message);}finally{loading=false;}
  };
  dialog.querySelector('#activity-close').onclick=()=>dialog.close();
  // Sign-out or another key: the open activity of the previous user is closed and removed; a late reply is not shown.
  const unregister=api.onUserReset(()=>{active=false;data=null;loading=false;if(dialog.open)dialog.close();dialog.remove();});
  dialog.querySelectorAll('[data-activity-mode]').forEach(control=>control.onclick=()=>{mode=control.dataset.activityMode;if(data)paint(dialog,data,mode);});
  return ()=>{active=false;unregister();observer.disconnect();if(dialog.open)dialog.close();};
}
