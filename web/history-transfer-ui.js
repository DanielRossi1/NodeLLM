import { openDialog } from './dialog-open.js';
import * as transfer from './history-transfer.js';
import * as api from './api.js';
import * as integrity from './workspace-integrity.js';
import { toggleSwitch } from './toggle-switch.js';
export function markup(){return `<section aria-labelledby="history-transfer-title"><h3 id="history-transfer-title">Conversation backups</h3>
<p>Export saved chats and versions, including linked Work projects and text files. Attachment files are excluded; their names and sizes are kept as notes.</p>
<div id="history-transfer-integrity" hidden></div><div id="history-project-integrity" hidden></div>
<label for="history-export-scope">Export</label><select id="history-export-scope"><option value="">All saved conversations</option></select>
<div class="settings-row" id="history-versions-slot"></div><p class="small muted" id="history-versions-note">All saved conversations include every version. This switch applies when one conversation is selected.</p>
<div class="actions"><button type="button" class="secondary" id="history-export" disabled>Export JSON</button><button type="button" class="secondary" id="history-import" disabled>Import JSON</button><button type="button" class="secondary" id="history-transfer-cancel" hidden>Cancel transfer</button></div>
<input type="file" id="history-import-file" accept=".json,application/json" hidden>
<p class="small muted">Maximum 16 MiB and 4096 messages per backup. For larger archives, select a conversation version and turn off Include other versions. Imports create new copies and never run tools, send messages or change permissions. Backups contain private conversation data.</p>
<p id="history-transfer-status" role="status"></p>
<dialog id="history-import-review" aria-labelledby="history-import-title"><h3 id="history-import-title">Import conversation copies?</h3><p data-import-summary></p><p>Existing data stays unchanged. Work projects are copied with new IDs. Original attachment files are not included. Enable Save chat history to import.</p><div class="actions"><button type="button" class="secondary" data-import-cancel>Cancel</button><button type="button" class="primary" data-import-confirm>Import copies</button></div></dialog></section>`;}
export function bind(client){
 let mounted=true,busy=false,enabled=false,exportReady=false,serial=0,loadSerial=0,pending='';
 const root=document.querySelector('#history-transfer-title').parentElement,select=root.querySelector('#history-export-scope');
 const exportButton=root.querySelector('#history-export'),importButton=root.querySelector('#history-import'),cancel=root.querySelector('#history-transfer-cancel');
 const input=root.querySelector('#history-import-file'),dialog=root.querySelector('#history-import-review'),confirm=dialog.querySelector('[data-import-confirm]');
 const versionsRow=toggleSwitch({id:'history-export-versions',label:'Include other versions',checked:true,disabled:true});
 const versions=versionsRow.querySelector('input'),versionsNote=root.querySelector('#history-versions-note');root.querySelector('#history-versions-slot').replaceWith(versionsRow);
 const status=message=>{if(mounted)root.querySelector('#history-transfer-status').textContent=message;};
 const paint=()=>{if(mounted){exportButton.disabled=!api.connected()||busy||!exportReady;importButton.disabled=!api.connected()||busy||!enabled;select.disabled=busy||!exportReady;versions.disabled=busy||!exportReady||!select.value;versionsRow.classList.toggle('is-disabled',versions.disabled);versionsNote.hidden=Boolean(select.value);cancel.hidden=!busy;confirm.disabled=!enabled;}};select.onchange=paint;
 const load=async()=>{
  const captured=++loadSerial;exportReady=false;integrity.render(root.querySelector('#history-transfer-integrity'),null);integrity.render(root.querySelector('#history-project-integrity'),null);paint();
  try{
   const [profile,data,projects]=await Promise.all([client('/api/profile'),client('/api/chats'),client('/api/projects')]);if(!mounted||captured!==loadSerial)return;
   const {chats}=data,notice=integrity.catalog(data),projectNotice=integrity.catalog(projects,'projects');enabled=profile.historyEnabled;exportReady=!notice;
   integrity.render(root.querySelector('#history-transfer-integrity'),notice);integrity.render(root.querySelector('#history-project-integrity'),projectNotice);
   const selected=select.value;select.replaceChildren(new Option('All saved conversations',''));
   for(const chat of chats){const family=chats.filter(c=>(c.familyId||c.id)===(chat.familyId||chat.id)).sort((a,b)=>(a.branchCreatedAt||a.updatedAt)-(b.branchCreatedAt||b.updatedAt));
    const suffix=family.length>1?` · Version ${family.findIndex(c=>c.id===chat.id)+1}/${family.length}`:'';
    select.append(new Option(`${chat.projectId?'Work · ':''}${chat.title}${suffix}`,chat.id));}
   if([...select.options].some(option=>option.value===selected))select.value=selected;paint();
  }catch(error){if(mounted&&captured===loadSerial){exportReady=false;status(error.message);paint();}}
 };
 async function run(action){
  if(busy)return;busy=true;cancel.disabled=false;const captured=++serial;paint();const active=()=>mounted&&captured===serial;
  try{await action(active);}catch(error){if(active())status(`${error.message} If the connection ended during commit, check history before importing again.`);}
  finally{busy=false;paint();}
 }
 exportButton.onclick=()=>exportReady&&run(async active=>{status('Preparing backup…');const saved=await transfer.exportHistory(client,select.value,status,active,undefined,!versions.checked);if(active())status(saved?'Backup saved.':'Save cancelled.');});
 importButton.onclick=()=>input.click();
 cancel.onclick=()=>{serial++;cancel.disabled=true;status('Cancelling transfer. A commit already received by the node may finish; check history before retrying.');};
 input.onchange=async()=>{
  const file=input.files?.[0];input.value='';if(!file||busy)return;const captured=++serial;
  try{
   if(file.size>transfer.maximumBytes)throw Error('Backups are limited to 16 MiB.');
   const text=new TextDecoder('utf-8',{fatal:true}).decode(await file.arrayBuffer());const data=JSON.parse(text);
   if(!mounted||captured!==serial)return;
   if(data.format!=='nodellm-history'||data.version!==1||!Array.isArray(data.chats)||!Array.isArray(data.projects))throw Error('Choose a NodeLLM history JSON backup, version 1.');
   pending=text;dialog.querySelector('[data-import-summary]').textContent=`${data.chats.length} conversation/version copies and ${data.projects.length} Work project copies. The node validates all records before saving.`;
   openDialog(dialog);confirm.focus();
  }catch(error){if(mounted&&captured===serial)status(`Could not read backup: ${error.message}`);}
 };
 const close=()=>{pending='';dialog.close();importButton.focus();};dialog.querySelector('[data-import-cancel]').onclick=close;dialog.addEventListener('cancel',()=>{pending='';});
 confirm.onclick=()=>{if(!pending||!enabled)return;const text=pending;close();run(async active=>{
  const result=await transfer.importHistory(client,text,status,active);
  if(active()){status(`Imported ${result.importedChats} conversation/version copies and ${result.importedProjects} Work projects.`);window.dispatchEvent(new CustomEvent('nodellm:history-imported',{detail:result}));window.dispatchEvent(new Event('nodellm:history'));await load();}
 });};
 const historyChange=()=>{enabled=document.querySelector('#history-enabled')?.checked??enabled;paint();};
 document.querySelector('#history-enabled')?.addEventListener('history-preference',historyChange);if(api.connected())load();
 return()=>{mounted=false;serial++;loadSerial++;pending='';if(dialog.open)dialog.close();document.querySelector('#history-enabled')?.removeEventListener('history-preference',historyChange);};
}
