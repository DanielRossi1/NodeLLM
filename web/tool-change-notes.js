// Plain-English result of an Undo: names each file and the version it now holds, so the card says what really happened.
/** Sentence shown after Undo. [outcome] is the value returned by undoMove for moves, or the restored version otherwise. */
export function undoNote(name,args,outcome){
  if(name!=='project.move_file')return `${args.path} restored to version ${outcome} as a new version.`;
  const source=`${args.path} restored to version ${outcome.source}.`;
  const target=outcome.target.removed
    ?`${args.to} removed (it can be restored from Deleted files).`
    :`${args.to} restored to its text before the replacement (version ${outcome.target.version}).`;
  return `${source} ${target}`;
}
