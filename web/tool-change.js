import {boundedText} from './message-budget.js';
import {lineDiff,parseUnified} from './diff-lines.js';
// Project file changes made by the model: bounded result fields, diff sources, undo version choice and the node calls.
export const changeTools=['project.write_file','project.edit_file','project.delete_file','project.move_file'];
export const undoTools=['project.write_file','project.edit_file','project.move_file'];
const maxDiffBytes=24000,previewLines=60;
const sha=value=>typeof value==='string'?value.slice(0,80):null;

/** Keeps only the fields the cards use from a file-change result; the diff is bounded like every other saved detail. */
export function changeMeta(metadata){
  if(!metadata||typeof metadata.path!=='string')return null;
  const diff=typeof metadata.diff==='string'?boundedText(metadata.diff,maxDiffBytes):null;
  return {path:metadata.path.slice(0,160),version:Number.isSafeInteger(metadata.version)?metadata.version:null,
    beforeSha:sha(metadata.beforeSha),afterSha:sha(metadata.afterSha),diff,diffTruncated:diff!==null&&diff!==metadata.diff,
    ...(typeof metadata.from==='string'?{from:metadata.from.slice(0,160),replaced:metadata.replaced===true}:{})};
}
/** Version written by a completed change: the structured one, or the number in the tool's sentence. */
export function appliedVersion(change,output){
  if(Number.isSafeInteger(change?.version))return change.version;
  const found=/version (\d+)/.exec(output||'');return found?Number(found[1]):null;
}
/** Diff shown on a card: the node's unified diff when present, otherwise computed from the arguments. */
export function storedOps(name,args={},change){
  if(change?.diff)return parseUnified(change.diff);
  if(name==='project.edit_file')return lineDiff(args.old_text??'',args.new_text??'')??[];
  if(name==='project.write_file')return previewOps(args.content??'');
  return [];
}
/** Adds for the first lines of new content, used when the full comparison is unavailable. */
export function previewOps(content){
  const lines=String(content).split('\n');
  return lines.slice(0,previewLines).map(text=>({type:'add',text})).concat(lines.length>previewLines?[{type:'hunk',text:`… ${lines.length-previewLines} more lines`}]:[]);
}
/** The newest version older than [applied] in a history listed newest first; null when none exists. */
export function previousVersion(versions,applied){
  const earlier=(versions||[]).map(item=>item?.version).filter(version=>Number.isSafeInteger(version)&&version<applied);
  return earlier.length?Math.max(...earlier):null;
}
const base=projectId=>`/api/projects/${encodeURIComponent(projectId)}/files`;
/** Restores the version before [applied]. A 404 means this node keeps no history for the file, so Undo is not offered. */
export async function undoChange(client,projectId,path,applied){
  try{
    const history=await client(`${base(projectId)}/history?path=${encodeURIComponent(path)}`);
    const version=previousVersion(history.versions,applied);
    if(version===null)throw Error('There is no earlier version to restore.');
    await client(`${base(projectId)}/restore`,{method:'POST',body:JSON.stringify({path,version})});
    return version;
  }catch(error){
    if(error.status===404)throw Error('Undo is not available for this file on this node.');
    throw error;
  }
}
async function currentContent(client,projectId,path){
  try{return String((await client(`${base(projectId)}/read`,{method:'POST',body:JSON.stringify({path})})).content??'');}
  catch(error){if(error.status===404)return null;throw error;}
}
/** What the proposal would change, compared with the file as it is now. Errors are returned, never thrown. */
export async function proposal(client,name,args){
  try{
    if(name==='project.delete_file')return {ops:[],note:'The file will be deleted.'};
    if(name==='project.move_file')return moveProposal(client,args);
    const current=await currentContent(client,args.project,args.path);
    if(name==='project.write_file'){
      const ops=lineDiff(current??'',args.content??'');
      return ops?{ops}:{ops:previewOps(args.content??''),note:'The file is too large to compare line by line; the first lines of the new content are shown.'};
    }
    if(current===null)return {ops:[],error:'The file does not exist, so the passage cannot be replaced.'};
    if(!args.old_text)return {ops:[],error:'The passage to replace is empty.'};
    const count=current.split(args.old_text).length-1;
    if(count!==1)return {ops:[],error:count===0?'The passage was not found in the current file.':'The passage appears more than once, so the edit would fail.'};
    return {ops:lineDiff(current,current.replace(args.old_text,()=>args.new_text))??[],note:'The file is too large to compare line by line.'};
  }catch(error){return {ops:[],error:`Preview unavailable: ${error.message}`};}
}
const newest=versions=>{const found=(versions||[]).map(item=>item?.version).filter(Number.isSafeInteger);return found.length?Math.max(...found):null;};
async function restoreNewest(client,projectId,path){
  const history=await client(`${base(projectId)}/history?path=${encodeURIComponent(path)}`);
  const version=newest(history.versions);
  if(version===null)throw Error('There is no earlier version to restore.');
  await client(`${base(projectId)}/restore`,{method:'POST',body:JSON.stringify({path,version})});
  return version;
}
const readFile=async(client,projectId,path)=>{try{return await client(`${base(projectId)}/read`,{method:'POST',body:JSON.stringify({path})});}catch(error){if(error.status===404)return null;throw error;}};
const versionsOf=async(client,projectId,path)=>(await client(`${base(projectId)}/history?path=${encodeURIComponent(path)}`)).versions||[];
const newestOf=versions=>versions.filter(item=>Number.isSafeInteger(item?.version)).reduce((best,item)=>!best||item.version>best.version?item:best,null);
/** The target still holds the text the move wrote: its hash when the card has one, otherwise the version the move produced. */
const stillMoved=(file,change)=>change?.afterSha?file.sha256===change.afterSha:file.version===change?.version;
/**
 * Undo of a move. Returns the restored source version and what happened to the target: its restored version, or removed.
 * Every check runs before the first write, and the base comes from the file as it is now, never from the
 * move's own call: the target must still hold the moved text, and the source text is picked from the history by its hash.
 * If the second write fails, the source is put back to its moved text, so a failed Undo never leaves both files behind.
 */
export async function undoMove(client,projectId,args,change){
  const stopped=(error)=>error.status===404?Error('Undo is not available for this file on this node.'):error;
  try{
    const target=await readFile(client,projectId,args.to);
    if(!target)throw Error(`${args.to} is no longer in the project, so the move cannot be undone. Nothing was changed.`);
    if(!stillMoved(target,change))throw Error(`${args.to} changed after this move, and undoing it would discard those changes. Nothing was changed.`);
    const sourceVersions=await versionsOf(client,projectId,args.path);
    const source=change?.afterSha?newestOf(sourceVersions.filter(item=>item?.sha256===change.afterSha)):newestOf(sourceVersions);
    if(!source)throw Error(`The text of ${args.path} from before the move is no longer kept in the history. Nothing was changed.`);
    const replaced=change?.replaced===true?newestOf(await versionsOf(client,projectId,args.to)):null;
    if(change?.replaced===true&&!replaced)throw Error(`The text ${args.to} had before the move is no longer kept. Nothing was changed.`);
    const restored=await client(`${base(projectId)}/restore`,{method:'POST',body:JSON.stringify({path:args.path,version:source.version})});
    try{
      if(change?.replaced===true)await client(`${base(projectId)}/restore`,{method:'POST',body:JSON.stringify({path:args.to,version:replaced.version})});
      else await client(`${base(projectId)}/delete`,{method:'POST',body:JSON.stringify({path:args.to,expectedVersion:target.version})});
    }catch(error){
      try{await client(`${base(projectId)}/delete`,{method:'POST',body:JSON.stringify({path:args.path,expectedVersion:restored?.version})});}
      catch(rollback){throw Error(`Undo stopped (${error.message}) and ${args.path} could not be put back to its moved text: ${rollback.message}. Check Files and its history.`);}
      throw Error(`Undo stopped and nothing was changed: ${error.message}`);
    }
    return {source:source.version,target:replaced?{path:args.to,version:replaced.version}:{path:args.to,removed:true}};
  }catch(error){throw stopped(error);}
}
/** Preview of a move: the source must exist, and an existing target needs overwrite before the node will accept it. */
async function moveProposal(client,args){
  const current=await currentContent(client,args.project,args.path);
  if(current===null)return {ops:[],error:'The file to move does not exist.'};
  if(args.overwrite!=='true'&&await currentContent(client,args.project,args.to)!==null)return {ops:[],error:'A file already exists at the new path. Overwrite is needed to replace it.'};
  return {ops:[],note:`The content of ${args.path} moves to ${args.to}; the old path is removed.`};
}
/** True when a file exists at [path] now. Only a 404 means missing; other failures are errors. */
export const fileExists = async (client,projectId,path)=>(await currentContent(client,projectId,path))!==null;
/** Undo of a deletion: the newest text kept in the history returns as a new version. A file now at the path blocks it. */
export async function undoDelete(client,projectId,path){
  if(await fileExists(client,projectId,path))throw Error(`A file exists at ${path} now, so the deleted text cannot go back there. Rename or move that file, then restore from Files > Deleted files.`);
  try{return await restoreNewest(client,projectId,path);}
  catch(error){if(error.status===404)throw Error('Undo is not available for this file on this node.');throw error;}
}
