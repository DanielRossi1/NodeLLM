// Work file moves in the web UI: bounded change metadata, the approval preview and undo of a rename, with atomic rollback.
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import {changeMeta,proposal,undoMove} from '../web/tool-change.js';
import {undoNote} from '../web/tool-change-notes.js';
const moveArgs={project:'p',path:'utils.py',to:'matematica.py'};
const sha=text=>createHash('sha256').update(text,'utf8').digest('hex');
const httpError=(status,message='HTTP error')=>Object.assign(new Error(message),{status});
// Fake node with the server's semantics: a live file has a version; a replaced text goes to the history under its version;
// delete checks the expected version; restore writes the retained text as a new version. failOn makes one route fail once.
function fakeNode({files={},history={},failOn=null}={}){
  const calls=[];
  const put=(path,content)=>{const current=files[path];const version=(current?.version??Math.max(0,...(history[path]||[]).map(item=>item.version)))+1;
    files[path]={content,version};return version;};
  const retain=(path,file)=>{(history[path]=history[path]||[]).push({version:file.version,sha256:sha(file.content),content:file.content});};
  const client=async(path,options={})=>{
    const body=options.body?JSON.parse(options.body):null;const route=path.split('?')[0].split('/').pop();calls.push({route,body});
    if(failOn===route){failOn=null;throw httpError(409,'The file changed. Reopen it before deleting.');}
    if(route==='read'){const file=files[body.path];if(!file)throw httpError(404,'missing');return {path:body.path,content:file.content,version:file.version,sha256:sha(file.content)};}
    if(route==='history'){const wanted=decodeURIComponent(path.split('=').pop());return {path:wanted,versions:[...(history[wanted]||[])].reverse().map(({version,sha256})=>({version,sha256}))};}
    if(route==='restore'){const entry=(history[body.path]||[]).find(item=>item.version===body.version);if(!entry)throw httpError(404,'Version unavailable');
      if(files[body.path])retain(body.path,files[body.path]);return {path:body.path,version:put(body.path,entry.content)};}
    if(route==='delete'){const file=files[body.path];if(!file)throw httpError(404,'missing');
      if(file.version!==body.expectedVersion)throw httpError(409,'The file changed. Reopen it before deleting.');retain(body.path,file);delete files[body.path];return {deleted:true};}
    throw httpError(404,'unknown route');
  };
  return {client,calls,files,history};
}
const moved=(content)=>sha(content);
const move={project:'p',path:'utils.py',to:'matematica.py'};

const meta=changeMeta({path:'matematica.py',from:'utils.py',replaced:true,version:2,beforeSha:'a',afterSha:'b'});
assert.equal(meta.from,'utils.py');assert.equal(meta.replaced,true);assert.equal(meta.afterSha,'b','the hash of the move reaches the card');
assert.equal('replaced' in changeMeta({path:'a.md',version:1}),false,'a write keeps its metadata shape');
assert.match((await proposal(fakeNode({files:{'utils.py':{content:'x',version:1}}}).client,'project.move_file',move)).note,/moves to matematica\.py/,'a move previews its paths');
assert.match((await proposal(fakeNode({files:{'utils.py':{content:'x',version:1},'matematica.py':{content:'y',version:1}}}).client,'project.move_file',move)).error,/Overwrite is needed/,'an existing target is refused in the preview');
assert.match((await proposal(fakeNode().client,'project.move_file',move)).error,/does not exist/,'a missing source is reported');

// State after the move utils.py -> matematica.py (new target): the moved text is v1 of matematica, utils.py's text is kept as v1.
const afterRename=(extra={})=>fakeNode({files:{'matematica.py':{content:'print(1)',version:1}},history:{'utils.py':[{version:1,sha256:moved('print(1)'),content:'print(1)'}]},...extra});
const renameChange={path:'matematica.py',version:1,afterSha:moved('print(1)'),beforeSha:moved('print(1)'),from:'utils.py',replaced:false};

// 1. Plain rename, target untouched: the source returns, the target goes, and the base is the file as it is now.
let node=afterRename();
const plain=await undoMove(node.client,'p',move,renameChange);
assert.equal(plain.source,1);
assert.equal(undoNote('project.move_file',moveArgs,plain),'utils.py restored to version 1. matematica.py removed (it can be restored from Deleted files).','a plain move names the removed target');
assert.deepEqual(node.files['utils.py'],{content:'print(1)',version:2},'the source is restored as a new version');
assert.equal(node.files['matematica.py'],undefined,'the new target is deleted');
assert.deepEqual(node.calls.at(-1),{route:'delete',body:{path:'matematica.py',expectedVersion:1}});

// 2. The target was saved again later with the same text: the undo uses the file's current version, never the move's.
node=afterRename();node.files['matematica.py'].version=3;
assert.equal((await undoMove(node.client,'p',move,renameChange)).source,1,'a newer version of the same text is not stale');
assert.equal(node.calls.at(-1).body.expectedVersion,3,'the delete base is read from the file now');

// 3. The target was changed after the move: nothing is written, the user keeps the newer text.
node=afterRename();node.files['matematica.py']={content:'print(2)',version:2};
await assert.rejects(undoMove(node.client,'p',move,renameChange),/changed after this move.*Nothing was changed/);
assert.equal(node.calls.some(call=>call.route==='restore'||call.route==='delete'),false,'a refused undo writes nothing');

// 4. Replacing move: the replaced text of matematica (v4) comes back by its own version; nothing is deleted.
node=fakeNode({files:{'matematica.py':{content:'print(1)',version:5}},history:{'utils.py':[{version:1,sha256:moved('print(1)'),content:'print(1)'}],
  'matematica.py':[{version:4,sha256:moved('old'),content:'old'}]}});
const replacing=await undoMove(node.client,'p',move,{...renameChange,version:5,replaced:true});
assert.equal(replacing.source,1);
assert.equal(undoNote('project.move_file',moveArgs,replacing),'utils.py restored to version 1. matematica.py restored to its text before the replacement (version 4).','a replacing move names the target version it got back');
assert.equal(node.files['matematica.py'].content,'old','the replaced text returns');
assert.equal(node.calls.some(call=>call.route==='delete'),false,'a replaced target is restored, not deleted');

// 5. The second write fails: the restored source is put back to its moved text, so the undo leaves no partial state.
node=afterRename({failOn:'delete'});
await assert.rejects(undoMove(node.client,'p',move,renameChange),/Undo stopped and nothing was changed: .*Reopen it before deleting/);
assert.equal(node.files['utils.py'],undefined,'the restored source is removed again');
assert.equal(node.files['matematica.py'].content,'print(1)','the moved text is still in place');

// 6. The moved text is no longer in the source history, or the target is gone: refused before any write.
node=fakeNode({files:{'matematica.py':{content:'print(1)',version:1}},history:{}});
await assert.rejects(undoMove(node.client,'p',move,renameChange),/no longer kept in the history/);
node=fakeNode({history:{'utils.py':[{version:1,sha256:moved('print(1)'),content:'print(1)'}]}});
await assert.rejects(undoMove(node.client,'p',move,renameChange),/no longer in the project/);
assert.equal(node.calls.some(call=>call.route==='restore'),false);

// 7. A card from before the hashes existed falls back to the version the move produced.
node=afterRename();
assert.equal((await undoMove(node.client,'p',move,{version:1,replaced:false})).source,1,'the version fallback still undoes a plain rename');
console.log('Project move checks passed: undo bases come from the current file, changed targets are refused before any write, and a failed second write is rolled back');
