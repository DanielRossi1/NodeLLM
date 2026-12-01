import * as native from './native.js';
export const maximumBytes=16*1024*1024;
export const digest=async text=>[...new Uint8Array(await crypto.subtle.digest('SHA-256',new TextEncoder().encode(text)))].map(value=>value.toString(16).padStart(2,'0')).join('');
const post=(client,path,data)=>client(path,{method:'POST',body:JSON.stringify(data)});
const path=id=>`/api/history/transfers/${id}`;
const check=active=>{if(!active())throw Error('History transfer cancelled.');};
export async function exportHistory(client,chatId,progress,active,save=saveBackup,versionOnly=false){
 let id;
 try{
  check(active);const transfer=await post(client,'/api/history/export',chatId?{chatId,...(versionOnly?{versionOnly:true}:{})}:{});id=transfer.id;check(active);
  // Android saves directly from the bounded server buffer through the system document picker.
  if(native.available()&&save===saveBackup){
   const reply=await native.saveHistory(id);const result=JSON.parse(reply.body);if(reply.status>=400)throw Error(result.message);
   check(active);return result.saved;
  }
  let offset=0;const parts=[];
  while(true){
   check(active);const chunk=await client(`${path(id)}/chunks/${offset}`);check(active);
   if(!Number.isSafeInteger(chunk.next)||chunk.next!==offset+chunk.text.length||chunk.next<=offset&&!chunk.done)throw Error('Invalid history chunk.');
   parts.push(chunk.text);offset=chunk.next;progress(`Preparing backup… ${Math.round(offset/transfer.characters*100)}%`);
   if(chunk.done)break;
  }
  const text=parts.join('');if(new TextEncoder().encode(text).length!==transfer.bytes||await digest(text)!==transfer.sha256)throw Error('Backup checksum mismatch. Export again.');
  check(active);await save(text);return true;
 }finally{if(id)await client(path(id),{method:'DELETE'}).catch(()=>{});}
}
export async function importHistory(client,text,progress,active){
 let id;
 try{
  check(active);const bytes=new TextEncoder().encode(text).length;if(bytes>maximumBytes)throw Error('Backups are limited to 16 MiB.');
  const sha256=await digest(text);check(active);const transfer=await post(client,'/api/history/import',{bytes,sha256});id=transfer.id;
  let offset=0;
  while(offset<text.length){
   check(active);let end=Math.min(offset+6000,text.length);if(end<text.length&&/[\uD800-\uDBFF]/.test(text[end-1]))end--;
   const reply=await post(client,`${path(id)}/chunks`,{offset,text:text.slice(offset,end)});check(active);
   if(reply.next!==end)throw Error('Import offset changed. Restart the import.');offset=end;progress(`Uploading backup… ${Math.round(offset/text.length*100)}%`);
  }
  check(active);progress('Validating and importing…');return await post(client,`${path(id)}/commit`,{});
 }finally{if(id)await client(path(id),{method:'DELETE'}).catch(()=>{});}
}
async function saveBackup(text){
 const url=URL.createObjectURL(new Blob([text],{type:'application/json'}));const anchor=document.createElement('a');
 anchor.href=url;anchor.download=`nodellm-history-${new Date().toISOString().slice(0,10)}.json`;anchor.hidden=true;
 document.body.append(anchor);anchor.click();anchor.remove();setTimeout(()=>URL.revokeObjectURL(url),30000);
}
