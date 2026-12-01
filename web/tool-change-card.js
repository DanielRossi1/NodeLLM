import {renderDiff} from './diff-view.js';
import {appliedVersion,fileExists,proposal,storedOps,undoChange,undoDelete,undoMove,undoTools} from './tool-change.js';
import {undoNote} from './tool-change-notes.js';
const element=(tag,text,className)=>{const node=document.createElement(tag);if(text!=null)node.textContent=text;if(className)node.className=className;return node;};
// Card section for a project file change: the path, the change and, after a completed model edit, Undo.
export function changeSection(tool,args,client){
  const wrap=element('div',null,'tool-change');
  wrap.append(element('h4','Change'),element('p',tool.name==='project.move_file'?`${args.path} → ${args.to}`:args.path||'File','tool-consent'));
  wrap.append(renderDiff(storedOps(tool.name,args,tool.change)));
  if(!tool.change?.diff&&tool.name==='project.write_file')wrap.append(element('p','Shows the new content only; the earlier text is not stored with this result.','tool-duration'));
  if(tool.change?.diffTruncated)wrap.append(element('p','The diff is shortened here; the file keeps the full change.','tool-duration'));
  const applied=appliedVersion(tool.change,tool.output);
  if(tool.state==='COMPLETED'&&tool.name==='project.delete_file'&&args.project&&args.path)wrap.append(...deleteUndo(args,client));
  if(tool.state==='COMPLETED'&&undoTools.includes(tool.name)&&applied!==null&&args.project){
    const undo=element('button','Undo this change','secondary tool-undo'),note=element('p',null,'tool-duration');undo.type='button';note.role='status';
    undo.onclick=async()=>{
      undo.disabled=true;note.textContent='Restoring the earlier version…';
      try{const outcome=tool.name==='project.move_file'?await undoMove(client,args.project,args,tool.change):await undoChange(client,args.project,args.path,applied);undo.textContent='Change undone';note.textContent=undoNote(tool.name,args,outcome);}
      catch(error){note.textContent=error.message;undo.disabled=false;}
    };
    wrap.append(undo,note);
  }
  return wrap;
}
// Undo of a deletion: the reason is shown before any click when a file now exists at the path; the click checks again.
function deleteUndo(args,client){
  const undo=element('button','Undo this deletion','secondary tool-undo'),note=element('p',null,'tool-duration');undo.type='button';note.role='status';
  fileExists(client,args.project,args.path).then(exists=>{if(!exists)return;undo.disabled=true;
    note.textContent=`A file exists at ${args.path} now, so the deleted text cannot be restored here. Rename or move that file, then restore from Files > Deleted files.`;}).catch(()=>{});
  undo.onclick=async()=>{
    undo.disabled=true;note.textContent='Restoring the deleted text…';
    try{const version=await undoDelete(client,args.project,args.path);undo.textContent='Deletion undone';note.textContent=undoNote('project.delete_file',args,version);}
    catch(error){note.textContent=error.message;undo.disabled=false;}
  };
  return [undo,note];
}
// Approval preview: the requested change at once, then the comparison with the file as it is now. onSettled runs once the comparison ends.
export function proposalSection(name,args,client,onSettled=()=>{}){
  const wrap=element('div',null,'tool-change tool-proposal');
  wrap.append(element('h4','Proposed change'),renderDiff(storedOps(name,args)));
  const settle=(result)=>{
    const title=element('h4',result.error?'Comparison unavailable':'Compared with the file now');
    wrap.replaceChildren(title);
    if(result.error)wrap.append(element('p',result.error,'tool-error'));
    else wrap.append(renderDiff(result.ops));
    if(result.note)wrap.append(element('p',result.note,'tool-duration'));
  };
  proposal(client,name,args).then(settle).catch(error=>settle({ops:[],error:error.message})).finally(onSettled);
  return wrap;
}
