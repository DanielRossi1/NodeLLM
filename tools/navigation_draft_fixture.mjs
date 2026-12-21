import vm from 'node:vm';
import {readFile} from 'node:fs/promises';
import {resolve} from 'node:path';

export async function fixture({text='',attachment=false,pending=false,answer=false,mounted=true,presetOnly=false,workState=null,dirty=false,loadPending=false,historyOff=false}={}) {
  const calls=[],dialogs=[],navigations=[],changes=[];
  const element=()=>({value:'',files:[],style:{},listeners:{},dataset:{},children:[],
    addEventListener(k,fn){this.listeners[k]=fn;},removeEventListener(k){delete this.listeners[k];},
    replaceChildren(){this.children=[];},append(...items){this.children.push(...items);},
    setAttribute(){},removeAttribute(){},focus(){},close(){},dispatchEvent(event){this.listeners[event.type]?.();},querySelector(key){this.fields??={};return this.fields[key]??=element();}});
  const controls=Object.fromEntries(['prompt','attachment-file','attach-file','attach-image','attachment-image','take-photo','attachment-camera','attachment-image-note','attachment-note','attach-sheet','attach-sheet-document','attach-sheet-close',
    'chat-preset','history-toggle','project-dialog','project-form','project-cancel','work-panel','work-chat-bar','composer','chat-versions'].map(k=>[k,element()]));
  const buttons=['chat','work'].map(mode=>({...element(),dataset:{chatMode:mode}}));
  let unmounted=false;
  let state=workState||{mode:'chat',project:null,conversation:false},release,releaseLoad,barOptions,openConversation,fileActions,editorOptions;
  const client=async(path,options={})=>{
    calls.push({path,method:options.method||'GET',owner:'synthetic-owner'});
    if(path==='/api/capabilities')return {documentInput:true};
    if(options.method==='DELETE')return {};
    if(path==='/api/projects')return {projects:[]};
    if(path.startsWith('/api/projects/'))return {id:'project',title:'Project',files:[]};
    if(path==='/api/chats')return {chats:[{id:'other-chat',projectId:'project'}]};
    if(path==='/api/profile')return {historyEnabled:!historyOff};
    if(path.startsWith('/api/prompts/'))return {id:path.split('/').at(-1),title:'One-shot preset',parameters:{temperature:0.2}};
    throw Error('Unexpected synthetic API call '+path);
  };
  const context=vm.createContext({console,URL,Date,Set,Map,Promise,setTimeout,clearTimeout,
    Event:class{constructor(type){this.type=type;}},
    fetch(){throw Error('Real network forbidden');},
    document:{body:{dataset:{}},createElement:element,
      querySelector:s=>s==='#prompt'&&unmounted?null:controls[s.slice(1)]||null,
      querySelectorAll:s=>s==='[data-chat-mode]'?buttons:[]},
    window:{confirm:question=>{dialogs.push(question);return answer;},dispatchEvent(){},addEventListener(){},removeEventListener(){}}});
  const noop=()=>{};
  const exports={
    'api.js':{connected:()=>true,sessionClient:()=>client,onUserReset:()=>()=>{}},
    'attachment-upload.js':{upload:async(_client,file,update)=>{
      update({id:'owned-attachment',state:pending?'PREPARING':'READY',usable:true});
      if(pending)await new Promise(done=>{release=done;});
      return {id:'owned-attachment',name:file.name,state:'READY',usable:true};}},
    'chat-kind-view.js':{paintKind:()=>{},isImageChatOpen:()=>false},
    'chat-history.js':{reset:()=>calls.push({method:'HISTORY_RESET'}),claim:()=>true,chatKind:()=>null,
      load:async id=>{calls.push({method:'HISTORY_LOAD',id});if(loadPending)await new Promise(done=>{releaseLoad=done;});return [];}},
    'job-session.js':{JobSession:class{}},'conversation-session.js':{ConversationSession:class{},detachLiveRuns:()=>{calls.push({method:'DETACH'});},runBody:(selected,previous,parameters)=>({tools:selected,parameters,...(previous?{previousRun:previous}:{})}),runRequest:body=>body},
    'chat-follow.js':{follow:async()=>{}},'save-limit.js':{withSaveLimit:save=>save},'chat-recovery.js':{pending:()=>null},
    'work-context.js':{projectId:()=>null,state:()=>state,select:(mode,project)=>{changes.push({mode,project});state={mode,project};},showChat:value=>{changes.push({conversation:value});state={...state,conversation:value};},clear:noop},
    'file-viewer.js':{busy:()=>false,dirty:()=>dirty,clear:noop,open:async(_p,_path,_client,options)=>{editorOptions=options;}},
    'workspace-integrity.js':{catalog:()=>null,append:noop,render:noop},
    'work-layout.js':{bar:(_root,_project,options)=>{barOptions=options;},conversations:(_panel,_chats,open)=>{openConversation=open;}},
    'work-files.js':{render:(_panel,_files,actions)=>{fileActions=actions;}},
    'back-navigation.js':{register:()=>noop},'native.js':{available:()=>false,cameraAvailable:async()=>false},
    'file-operations.js':{projectFileOperations:()=>({})},
    'history-search.js':{fold:value=>value,select:value=>value},
    'history-hold.js':{holdable:()=>()=>false},
    'tool-controls.js':{resetSkills:()=>{},restoreSkills:()=>{}},'confirm-dialog.js':{confirmAction:async({title,text})=>{dialogs.push(text||title);return answer;}},
    'image-generation.js':{imageModel:()=>null,set:()=>{},subscribe:()=>()=>{}},
    'chat-empty-state.js':{paintEmptyState:noop},
    'message-export.js':{deliver:async()=>{}},
    'image-chat.js':{bind:()=>({cleanup:()=>{},resume:async()=>{}})},
    'speech-reader.js':{speech:{cancel(){},restore(){},bindPlayer(){return()=>{};}}},
    'handsfree-chat.js':{createChatHandsfree:()=>({stop(){},bind:()=>()=>{}})},
    'dictation-ui.js':{bindDictation:()=>()=>{}},
    'image-run.js':{INTERRUPTED_TEXT:'Image generation was interrupted.',replaceIn:(list,target,replacement)=>{const index=list.indexOf(target);if(index<0)return false;list[index]=replacement;return true;}}};
  const actual=new Set(['chat.js','composer-action.js','composer-icons.js','chat-draft.js','chat-attachments.js','attachment-view.js','attachment-image.js','image-capability.js','work-ui.js','chat-versions.js','dialog-open.js','project-menu.js','menu-place.js']);
  const modules=new Map();
  async function get(name) {
    if(modules.has(name))return modules.get(name);
    let module;
    if(actual.has(name))module=new vm.SourceTextModule(await readFile(resolve(process.argv[2]||'web',name),'utf8'),{context,identifier:name});
    else {
      const values=exports[name]||{};
      module=new vm.SyntheticModule(Object.keys(values),function(){
        for(const [key,value] of Object.entries(values))this.setExport(key,value);
      },{context,identifier:name});
    }
    modules.set(name,module);return module;
  }
  async function load(name) {
    const module=await get(name);
    if(module.status==='unlinked')await module.link(spec=>get(spec.replace('./','')));
    if(module.status==='linked')await module.evaluate();
    return module.namespace;
  }
  const chat=await load('chat.js'),draft=await load('chat-draft.js');
  const attachments=await load('chat-attachments.js');
  const draftCleanup=draft.bind();controls.prompt.value=text;controls.prompt.listeners.input();
  if(presetOnly){await draft.receive({text:'Preset draft',presetId:'12345678-1234-1234-1234-123456789abc'},
    {client,busy:()=>false,navigate:noop,confirmReplace:()=>true});controls.prompt.value='';controls.prompt.listeners.input();}
  if(!mounted){draftCleanup();unmounted=true;}
  attachments.bind(noop);
  if(attachment){
    controls['attachment-file'].files=[{name:'owned.txt',size:12}];
    controls['attachment-file'].onchange();
    await new Promise(done=>setImmediate(done));
  }
  const work=await load('work-ui.js');
  work.install({busy:chat.busy,reset:chat.reset,discard:chat.discardAllowed,
    navigate:()=>navigations.push('work-render'),open:chat.open,notify:message=>{throw Error(message);}});
  let drawerCallbacks;
  Object.assign(context,{chat,work,history:{bind:(open,fresh)=>{drawerCallbacks={open,fresh};return {};}},
    render:page=>navigations.push(page),toast:noop});
  const appLine=(await readFile(resolve(process.argv[2]||'web','app.js'),'utf8')).split('\n').find(line=>line.startsWith('const drawer = history.bind('));
  if(!appLine)throw Error('Actual app drawer wiring was not found');
  new vm.Script(appLine,{filename:'actual-app-drawer-wiring.js'}).runInContext(context);
  const workLine=(await readFile(resolve(process.argv[2]||'web','app.js'),'utf8')).split('\n').find(line=>line.startsWith('work.install('));
  new vm.Script(workLine,{filename:'actual-app-work-wiring.js'}).runInContext(context);
  const flush=()=>new Promise(done=>setImmediate(done));
  if(workState){work.bind();await flush();}
  calls.length=0;
  return {chat,controls,dialogs,calls,navigations,changes,
    actions:{open:()=>chat.open('other-chat'),drawerOpen:()=>drawerCallbacks.open('other-chat'),fresh:()=>drawerCallbacks.fresh(),
      work:()=>buttons[1].onclick(),forced:()=>chat.reset(),workOpen:()=>openConversation('other-chat'),home:()=>barOptions.home(),
      async fileAsk(){barOptions.toggleFiles();work.bind();await flush();await fileActions.open('owned.txt');calls.length=0;navigations.length=0;changes.length=0;await editorOptions.ask('owned.txt','const n=1;');},
      async version(){const versions=await load('chat-versions.js');versions.update({id:'current',branches:[{id:'current'},{id:'other'}]},false,chat.open);const select=controls['chat-versions'].querySelector('select');select.value='other';await select.onchange();return select.value;}},
    async finish(){release?.();releaseLoad?.();await new Promise(done=>setImmediate(done));},
    observation(){return {text:controls.prompt.value,memoryDraftPending:draft.pending(),dialogs:[...dialogs],
      deletions:calls.filter(c=>c.method==='DELETE'),loads:calls.filter(c=>c.method==='HISTORY_LOAD').length,
      resets:calls.filter(c=>c.method==='HISTORY_RESET').length,
      navigations:[...navigations],contextChanges:[...changes],allCallsSynthetic:true};}};
}
