const limit={chats:100,projects:32};
const identifier=/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
export function catalog(data,kind='chats'){
 if(!Object.hasOwn(limit,kind))throw Error('Unknown saved-data view.');
 const ids=Object.hasOwn(data,'unreadable')?data.unreadable:[];
 if(!Array.isArray(ids)||ids.length>limit[kind]||ids.some(id=>typeof id!=='string'||!identifier.test(id))||new Set(ids).size!==ids.length)
  throw Error('The saved-data status could not be read. Refresh this view.');
 if(!ids.length)return null;
 return notice(`${ids.length} saved ${kind==='chats'?(ids.length===1?'conversation':'conversations'):(ids.length===1?'project':'projects')} cannot be read.`,kind);
}
export function suspended(){return notice('Some saved conversations cannot be read.','chats');}
function notice(title,kind){
 return {title,body:kind==='chats'
  ?'Available conversations can still be opened. Searching message text, versions, deletion and complete backups need all conversations to be readable. Unreadable files have been kept. Recovery is not available in the app yet.'
  :'Available projects can still be opened. Unreadable project files have been kept and still count toward the project limit. Backups containing an unreadable project are unavailable. Recovery is not available in the app yet.'};
}
export function render(root,value){
 if(!root)return;
 const signature=JSON.stringify(value);
 if(root.dataset.integritySignature===signature)return;
 root.dataset.integritySignature=signature;root.replaceChildren();root.hidden=!value;
 root.setAttribute('role','status');root.setAttribute('aria-live','polite');
 if(!value)return;
 const details=document.createElement('details'),summary=document.createElement('summary'),body=document.createElement('p');
 details.className='workspace-integrity';summary.textContent=value.title;body.textContent=value.body;
 details.append(summary,body);root.append(details);
}
export function append(root,value){
 if(!value)return;
 const slot=document.createElement('div');slot.dataset.workspaceIntegrity='';render(slot,value);root.append(slot);
}
