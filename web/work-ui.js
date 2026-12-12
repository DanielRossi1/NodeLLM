import { openDialog } from './dialog-open.js';
import * as api from './api.js';
import * as integrity from './workspace-integrity.js';
import * as context from './work-context.js';
import * as editor from './file-viewer.js';
import * as workFiles from './work-files.js';
import * as deletedFiles from './deleted-files.js';
import * as layout from './work-layout.js';
import {fold,select as selectChats} from './history-search.js';
import {register as registerBack} from './back-navigation.js';
import * as archive from './project-archive.js';
import {holdable} from './history-hold.js';
import {openProjectMenu} from './project-menu.js';
import {detachLiveRuns} from './conversation-session.js';
import {projectFileOperations} from './file-operations.js';
import {confirmAction} from './confirm-dialog.js';
let callbacks=null,epoch=0,editing=null,files=false;
export const enabled=()=>context.state().mode==='work';
export const markup=()=>'<div id="work-chat-bar" class="work-chat-bar" hidden></div><section id="work-panel" class="work-panel" hidden></section>';
export function clear(){epoch++;files=false;context.clear();editor.clear();document.querySelector('#project-dialog')?.close();sync();}
function view(state=context.state()){return state.mode!=='work'?'chat':!state.project?'landing':files?'files':state.conversation?'conversation':'project';}
function sync(){const state=context.state();document.body.dataset.workMode=state.mode;document.body.dataset.workHome=String(state.mode==='work'&&!state.conversation);document.body.dataset.workView=view(state);document.querySelector('#history-toggle').setAttribute('aria-label',state.mode==='work'?'Open projects':'Open history');document.querySelectorAll('[data-chat-mode]').forEach(b=>b.setAttribute('aria-pressed',String(b.dataset.chatMode===state.mode)));}
async function guard(){if(editor.busy())throw Error('Stop or wait for the file run before switching projects.');if(editor.dirty()&&!await confirmAction({title:'Discard unsaved changes?',text:'Discard unsaved file changes?',confirmLabel:'Discard'}))return false;return callbacks.discard();}
/** Leaves the open conversation. A response still running keeps going on the node and is reattached when its conversation is reopened. */
function leave(){detachLiveRuns();return callbacks.reset();}
async function switchMode(next){if(!await guard())return;epoch++;files=false;editor.clear();context.select(next);await leave();sync();callbacks.navigate();window.dispatchEvent(new Event('nodellm:work'));}
/** Android Back inside Work: one step up per press (files, project page, project list, Chat); other pages are not Work's. */
function backWork(){
 const step=context.backStep(context.state(),document.body.dataset.view,files);
 if(!step)return false;
 const run=action=>{Promise.resolve().then(action).catch(error=>callbacks.notify(error.message));return true;};
 if(step==='files'){files=false;sync();callbacks.navigate();return true;}
 if(step==='project')return run(async()=>{if(!await guard())return;files=false;context.showChat(false);await leave();sync();callbacks.navigate();});
 if(step==='landing')return run(()=>choose(null));
 return run(()=>switchMode('chat'));
}
async function choose(id){if(!await guard())return;epoch++;files=false;editor.clear();context.select('work',id);await leave();sync();callbacks.navigate();window.dispatchEvent(new Event('nodellm:work'));}
export function install(options){
 callbacks=options;
 registerBack(backWork);
 document.querySelectorAll('[data-chat-mode]').forEach(button=>button.onclick=async()=>{try{if(button.dataset.chatMode===context.state().mode)return;await switchMode(button.dataset.chatMode);}catch(error){callbacks.notify(error.message);}});
 const dialog=document.querySelector('#project-dialog'),form=document.querySelector('#project-form');
 document.querySelector('#project-cancel').onclick=()=>dialog.close();
 form.onsubmit=async event=>{
  event.preventDefault();const captured=epoch,id=editing,client=api.sessionClient(),button=form.querySelector('[type=submit]');button.disabled=true;
  try{const data=await client(id?`/api/projects/${id}`:'/api/projects',{method:id?'PATCH':'POST',body:JSON.stringify({title:document.querySelector('#project-title').value.trim()})});if(captured!==epoch)return;dialog.close();if(id){callbacks.navigate();window.dispatchEvent(new Event('nodellm:work'));}else await choose(data.id);}
  catch(error){if(captured===epoch)document.querySelector('#project-error').textContent=error.message;}finally{button.disabled=false;}
 };sync();
}
export function create(title='',id=null){
 if(!api.connected()){callbacks.notify('Sign in before creating a project.');return;}
 editing=id;document.querySelector('#project-dialog-title').textContent=id?'Rename project':'New coding project';document.querySelector('#project-title').value=title;document.querySelector('#project-error').textContent='';openDialog(document.querySelector('#project-dialog'));document.querySelector('#project-title').focus();
}
/** Project actions shared by the project bar's ⋯ menu and the Work drawer's long press: [label, action] pairs. */
export function projectActions(project){
 const client=api.sessionClient();
 return [['Rename',()=>create(project.title,project.id)],['Export ZIP',()=>archive.exportProject(client,project,{notify:callbacks.notify})],['Delete project',async()=>{
  const current=context.state().project===project.id;
  if(current&&!await guard())return;
  if(!await confirmAction({title:'Delete this project?',text:'Delete this project and all its files? Its conversations will return to Chat.'}))return;
  await client(`/api/projects/${project.id}`,{method:'DELETE'});
  // The landing list is rendered once per visit: a project deleted there is removed from it by re-rendering the page.
  if(current){editor.clear();await choose(null);}else{window.dispatchEvent(new Event('nodellm:history'));if(view()==='landing')callbacks.navigate();}
 }]];
}
export async function drawer(root,query,close,{current=()=>true,warn=()=>{},menu=()=>{}}={}){
 const captured=epoch,data=await api.sessionClient()('/api/projects');if(captured!==epoch||!enabled()||!current())return 0;
 const {projects}=data,notice=integrity.catalog(data,'projects');warn(notice);root.replaceChildren();
 const items=projects.filter(project=>fold(project.title).includes(fold(query)));
 for(const project of items){const button=document.createElement('button');button.className='history-entry';button.textContent=project.title;button.dataset.projectId=project.id;button.setAttribute('aria-haspopup','menu');const held=holdable(button,()=>menu(button,project));button.onclick=async()=>{if(held())return;close();try{await choose(project.id);}catch(error){callbacks.notify(error.message);}};root.append(button);}
 return items.length;
}
export function bind(){
 sync();let active=true,cleanup=()=>{};const state=context.state(),current=view(state),panel=document.querySelector('#work-panel'),bar=document.querySelector('#work-chat-bar');
 panel.hidden=current==='chat'||current==='conversation';bar.hidden=current==='chat'||current==='landing';
 if(current==='chat')return()=>{};
 if(current==='landing'){const captured=epoch;api.sessionClient()('/api/projects').then(data=>{if(active&&captured===epoch){const notice=integrity.catalog(data,'projects');integrity.append(panel,notice);layout.landing(panel,data.projects,()=>create(),choose,callbacks.notify,(anchor,project)=>openProjectMenu(anchor,projectActions(project),callbacks.notify));archive.importControl(panel,{client:api.sessionClient(),notify:callbacks.notify,imported:project=>choose(project.id)});}}).catch(error=>{if(active)panel.textContent=error.message;});return()=>{active=false;};}
 const captured=epoch,client=api.sessionClient(),composer=document.querySelector('#composer');
 // Sending from the project page starts a new conversation of this project; the chat module performs the request.
 const begin=()=>{if(view()!=='project')return;context.showChat(true);sync();panel.hidden=true;};composer?.addEventListener('submit',begin,true);
 const home=async()=>{if(view()==='project')return;if(!await guard())return;files=false;context.showChat(false);await leave();sync();callbacks.navigate();};
 const toggleFiles=()=>{files=!files;sync();callbacks.navigate();};
 // A project deleted from another session or device returns to the project list instead of a dead page.
 const missing=error=>{if(error.status!==404||context.state().project!==state.project)return false;epoch++;files=false;editor.clear();context.forget(state.project);leave().then(()=>{sync();callbacks.navigate();callbacks.notify('This project was deleted or is no longer available.');}).catch(failure=>callbacks.notify(failure.message));return true;};
 const start=async()=>{if(!await guard())return false;files=false;context.showChat(true);await leave();sync();callbacks.navigate();return true;};
 Promise.all([client(`/api/projects/${state.project}`),current==='project'?client('/api/chats'):null,current==='project'?client('/api/profile'):null]).then(([project,list,profile])=>{
  if(!active||captured!==epoch)return;
  layout.bar(bar,project,{files,home,toggleFiles,back:()=>choose(null),actions:projectActions(project)},callbacks.notify);
  const ask=async(path,content)=>{
   const prompt=`Help me with ${path} in this project. Explain it or change it; when you change it, save the complete file with the project file tool.\n\n${content}`;
   if(prompt.length>32000)throw Error('The file is too large for one chat message. Use a smaller file.');
   if(!await start())return;const input=document.querySelector('#prompt');input.value=prompt;input.dispatchEvent(new Event('input',{bubbles:true}));input.focus();
  };
  const options={notify:callbacks.notify,ask,changed:()=>{if(active&&view()==='files')callbacks.navigate();}};
  const open=path=>client(`/api/projects/${project.id}`).then(fresh=>{if(active&&captured===epoch)return editor.open(fresh,path,client,options);}).catch(error=>{if(active&&captured===epoch)callbacks.notify(error.message);});
  // File cards in the conversation open the same viewer; the path is resolved again inside this project only.
  const opened=event=>{if(typeof event.detail?.path==='string')open(event.detail.path);};
  window.addEventListener('nodellm:open-file',opened);cleanup=()=>window.removeEventListener('nodellm:open-file',opened);
  if(current==='project'){const notice=integrity.catalog(list);integrity.append(panel,notice);
   // With history off, files are saved but conversations are not: say so instead of letting chats vanish.
   if(profile&&!profile.historyEnabled){const off=document.createElement('p');off.className='notice';off.setAttribute('role','status');off.textContent='Chat history is off: this project keeps its files, but its conversations are not saved. Turn history on in Profile to keep them.';panel.append(off);}
   layout.conversations(panel,selectChats(list.chats.filter(c=>c.projectId===project.id),false),async id=>{await callbacks.open(id,()=>{context.showChat(true);sync();});},callbacks.notify,notice?'No available conversations in this project.':undefined);return;}
  if(current!=='files')return;
  workFiles.render(panel,project.files,{...projectFileOperations(project,client),open,create:(path,initialContent='')=>editor.open(project,null,client,{...options,newPath:path,initialContent}).catch(error=>callbacks.notify(error.message))});
  panel.append(deletedFiles.deletedSection({client,projectId:project.id,notify:options.notify,changed:options.changed}));
 }).catch(error=>{if(active&&!missing(error)){const note=document.createElement('p');note.className='error';note.textContent=error.message;panel.append(note);}});
 return()=>{active=false;composer?.removeEventListener('submit',begin,true);cleanup();};
}
