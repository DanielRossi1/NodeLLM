import {thumb} from './attachment-image.js';
import {link} from './message-link.js';
import * as native from './native.js';
import * as api from './api.js';
import {card as fileCard} from './work-files.js';
import {kind} from './file-viewer.js';
import {changeTools,appliedVersion} from './tool-change.js';
import {changeSection,proposalSection} from './tool-change-card.js';
import {section} from './tool-output.js';
import {runSections} from './code-run-card.js';
import {cancelledLabel,expiryText} from './tool-outcome.js';
import {confirmAction} from './confirm-dialog.js';
import {allowAlways,alwaysAllowTarget,alwaysAsks,ALWAYS_ASKS_NOTE} from './mcp-auto-approve.js';
const alwaysAsksTool=(name,args)=>name==='mcp.call'&&alwaysAsks(String(args?.server),String(args?.tool));
const SANDBOX_NOTE='Runs code in the isolated sandbox, without file or network access.';
const NEUTRAL_NOTE='The master must allow this tool before it runs.';
// One descriptor per node tool: its card label and the approval line the master reads. A tool without an entry gets NEUTRAL_NOTE.
const TOOL_TEXT={
  'web.search':{label:'Web search',note:'Sends the query to the search provider configured on the node.'},
  'web.fetch':{label:'Read web page',note:'Reads a public HTTPS page, without credentials or private network access.'},
  'web.images':{label:'Image search',note:'Sends the query to the image search provider.'},
  'deep.research':{label:'Deep research',note:'Lets the model run several web searches and page reads for one question. Pages it reads are untrusted data.'},
  'browser.open':{label:'Open web page',note:'Opens a public https page in an isolated browser, without credentials or private network access.'},
  'browser.read':{label:'Read browser page',note:'Reads the text of the current browser page.'},
  'browser.find':{label:'Find on page',note:'Searches the current browser page for words.'},
  'browser.click':{label:'Click element',note:'Clicks an element of the current browser page.'},
  'browser.type':{label:'Type in element',note:'Types text into a page field. Text you approve can leave the phone.'},
  'browser.back':{label:'Browser back',note:'Goes back one page in the browser.'},
  'browser.close':{label:'Close browser',note:'Closes the browser; its session data is erased.'},
  'code.run':{label:'Code execution',note:SANDBOX_NOTE},
  'code.execute':{label:'JavaScript',note:SANDBOX_NOTE},
  'python.execute':{label:'Python · MicroPython',note:SANDBOX_NOTE},
  'user.ask':{label:'Question for you',note:'Asks for text input. An answer never grants tool permissions.'},
  'documents.read':{label:'Read document',note:'Reads prepared text from your own document.'},
  'data.csv':{label:'Parse CSV',note:'Parses supplied text locally, without executing code.'},
  'skills.read':{label:'Read guide',note:'Reads an installed guide; it grants no permissions.'},
  'skills.run':{label:'Run skill guide',note:'Loads an installed skill guide for the task; it grants no permissions.'},
  'skills.create':{label:'Create skill',note:'Adds the skill {name} for every chat on this node. It grants no permissions.'},
  'project.write_file':{label:'Write project file',note:'Creates or replaces {path} in this project. Nothing else changes.'},
  'project.read_file':{label:'Read project file',note:'Reads a file in this project.'},
  'project.list_files':{label:'List project files',note:'Lists the files of this project. Nothing changes.'},
  'project.edit_file':{label:'Edit project file',note:'Replaces one passage in {path}. Nothing else changes.'},
  'project.move_file':{label:'Move project file',note:'Renames {path} in this project; the old path is removed. Nothing else changes.'},
  'project.delete_file':{label:'Delete project file',note:'Deletes {path} from this project. Nothing else changes.'},
  'chat.search':{label:'Search this conversation',note:'Searches this conversation and returns matching excerpts to the model.'},
  'knowledge.search':{label:'Search your documents',note:'Searches your prepared documents and returns matching excerpts to the model.'},
  'chart.create':{label:'Create chart',note:'Validates chart data on this phone and returns a chart block; it saves no file.'},
  'diagram.create':{label:'Create diagram',note:'Validates diagram data on this phone and returns a diagram block; it saves no file.'},
  'math.calc':{label:'Calculator',note:'Evaluates one arithmetic expression on this phone. It reads and writes nothing.'},
  'mcp.tools':{label:'Find MCP tools',note:'Lists the tools, resources and prompts of the enabled MCP servers. Nothing is called.'},
  'mcp.call':{label:'MCP tool',note:'Calls {tool} on the MCP server {server}, which can act outside the node.'},
};
const describe=name=>Object.hasOwn(TOOL_TEXT,name)?TOOL_TEXT[name]:null;
/** The card label of a tool; an unlisted id is shown as its id. */
export function toolLabel(name){return describe(name)?.label??name;}
/** The approval line for a call: {path}, {name}, {tool} and {server} are filled from its arguments. */
export function approvalNote(name,args){
  const fill={path:args.path||'this file',name:args.name||'',tool:args.tool||'a tool',server:args.server||''};
  return (describe(name)?.note??NEUTRAL_NOTE).replace(/\{(path|name|tool|server)\}/g,(_,key)=>fill[key]);
}
const titles={code:'Code',query:'Search',path:'File',content:'Content',url:'Page',offset:'Text position',id:'Document',question:'Question',choices:'Suggested answers',name:'Guide',text:'Data',delimiter:'Delimiter',old_text:'Replace',new_text:'With',description:'Description',server:'Server',tool:'Tool',arguments:'Arguments',data:'Visual data'};
// A question cancelled on the node ('Not now' or Stop) was not answered: the card says so instead of a generic cancellation.
const questionLabel=tool=>tool.name==='user.ask'&&tool.state==='CANCELLED'&&cancelledLabel(tool.output)==='Cancelled'?'Not answered':null;
const states={WAITING_INPUT:'Waiting for your answer',WAITING_APPROVAL:'Waiting for master',QUEUED:'Queued',RUNNING:'Running',COMPLETED:'Completed',FAILED:'Failed',CANCELLED:'Cancelled',INTERRUPTED:'Interrupted'};
const element=(tag,text,style)=>{const node=document.createElement(tag);if(text!=null)node.textContent=text;if(style)node.className=style;return node;};
const bytes=(text)=>new TextEncoder().encode(String(text??'')).length;
// What the phone master is asked to allow: the path (or move from → to), shown while waiting and kept after an error.
const approvalTarget=(name,args)=>name==='project.move_file'&&args.to!=null?`${args.path} → ${args.to}`:args.path!=null?String(args.path):null;
const approvalSize=(name,args)=>name==='project.write_file'&&typeof args.content==='string'?`New content: ${bytes(args.content)} bytes.`:name==='project.edit_file'&&typeof args.old_text==='string'?`Replaces ${bytes(args.old_text)} bytes with ${bytes(args.new_text)} bytes.`:null;
const runOutput=new Set(['code.run','code.execute','python.execute']);
/** The page preview as a blob image: the page policy allows blob: but not data: images. Made for the user, never sent to the model. */
function preview(dataUrl){
  const image=document.createElement('img');image.className='tool-thumb';image.alt='Page preview, shown only to you';
  try{const bytes=Uint8Array.from(atob(dataUrl.split(',')[1]),c=>c.charCodeAt(0));image.src=URL.createObjectURL(new Blob([bytes],{type:'image/jpeg'}));image.onload=()=>URL.revokeObjectURL(image.src);}catch{image.hidden=true;}
  return image;
}
export function render(root,message,approval,wasOpen=false) {
  const tool=message.toolDetails;if(!tool)return false;
  const args=message.approvalCall?.arguments||tool.arguments||{};
  const moved=tool.name==='project.move_file'&&tool.state==='COMPLETED'&&typeof tool.arguments?.to==='string';
  const written=moved?tool.arguments.to:['project.write_file','project.edit_file'].includes(tool.name)&&tool.state==='COMPLETED'&&typeof tool.arguments?.path==='string'?tool.arguments.path:null;
  if(written){
    // A completed write is shown as the file itself; opening it asks the Work view to show this project's copy.
    const version=appliedVersion(tool.change,tool.output);
    root.append(fileCard(written,`${kind(written)}, ${moved?'moved':tool.name==='project.edit_file'?'edited':version>1?'updated':'created'} by AI`,()=>window.dispatchEvent(new CustomEvent('nodellm:open-file',{detail:{path:written}}))));
  }
  const canApprove=tool.state==='WAITING_APPROVAL'&&native.available()&&!!approval;
  const change=changeTools.includes(tool.name);
  const card=element('details',null,'tool-card');card.open=wasOpen||(change&&tool.state==='COMPLETED');
  const summary=element('summary');const stateLabel=questionLabel(tool)||(tool.state==='CANCELLED'?cancelledLabel(tool.output):states[tool.state]||tool.state);
  const expiry=tool.state==='WAITING_APPROVAL'?expiryText(tool.approvalExpiresAt):null;
  summary.append(element('span',toolLabel(tool.name)),element('span',stateLabel,'tool-state'));
  const body=element('div',null,'tool-body');
  if(tool.approval!=='PENDING')body.append(element('p',change&&tool.approval==='AUTHORIZED'?'Applied under Auto-approve in Profile. Review the change and undo it below.':({PENDING:'Approval required on the phone.',AUTHORIZED:'Execution allowed by the node.',UNRESOLVED:'Execution ended without a confirmed result.'})[tool.approval],'tool-consent'));
  // The approval controls sit outside the collapsed card, so the deadline is shown there; the card body keeps it only without controls.
  if(expiry&&!canApprove)body.append(element('p',expiry,'tool-duration'));
  if(change){if(!canApprove)body.append(changeSection(tool,{...args,...tool.bound},api.request));} // project is bound by the server: it comes from the run event, not from the model
  else for(const [key,value] of Object.entries(args)) {
    if(key==='project'||key==='chat')continue; // bound by the server, not chosen by the model
    body.append(element('h4',tool.name.startsWith('browser.')&&key==='id'?'Element':titles[key]||key),element('pre',value));
  }
  // A code run with stream fields shows its run details and both streams, failed or not; other failures show their error.
  const codeRun=runOutput.has(tool.name)&&(tool.stdout!==undefined||tool.stderr!==undefined);
  if(codeRun)body.append(...runSections(tool,args));
  else if(tool.output!==undefined){
    if(tool.failed)body.append(section('Error',tool.output,{className:'tool-error-text'}));
    else body.append(section('Result',tool.output));
  }
  if(tool.thumbnail)body.append(element('h4','Preview'),preview(tool.thumbnail));
  if(tool.imageIds?.length){const frames=element('div',null,'message-attachments');for(const id of tool.imageIds)frames.append(thumb({id,name:'returned by the tool'},true));body.append(element('h4','Images'),frames);}
  if(tool.sources?.length) {
    const sources=element('ul',null,'tool-sources');
    for(const source of tool.sources){const item=element('li'),url=link(source.title,source.url);item.append(url||element('span',source.title));sources.append(item);}
    body.append(element('h4','Sources'),sources);
  }
  if(tool.truncated)body.append(element('p','Partial view: details exceed the history limit.','tool-duration'));
  if(tool.endedAt)body.append(element('p',`Request time: ${((tool.endedAt-tool.startedAt)/1000).toLocaleString('en',{maximumFractionDigits:1})} s (including wait time).`,'tool-duration'));
  card.append(summary,body);root.append(card);
  if(tool.name==='user.ask'&&tool.state==='WAITING_INPUT'&&approval){const answer=element('button','Answer question');answer.type='button';answer.onclick=()=>approval(message.toolRunId,null).catch(error=>{answer.textContent=error.message;});root.append(answer);}
  if(canApprove) {
    // Only the active live run may offer approval; reopening archived cards cannot execute anything.
    const controls=element('div',null,'tool-approval');const note=element('span',approvalNote(tool.name,args));
    const target=approvalTarget(tool.name,args),size=approvalSize(tool.name,args);
    controls.append(note);
    if(target!==null)controls.append(element('p',target,'tool-consent'));
    if(expiry)controls.append(element('p',expiry,'tool-duration'));
    if(size)controls.append(element('p',size,'tool-duration'));
    let allowButton=null,proposalShown=!change;
    if(change){controls.append(proposalSection(tool.name,args,api.request,()=>{proposalShown=true;if(allowButton)allowButton.disabled=false;}));}
    const failure=element('p',null,'tool-error');controls.append(failure);
    // "Always allow" is offered only for an MCP call that names a tool: it approves this call, then marks the tool for the master.
    const choices=[[false,'Deny'],[true,'Allow once']];
    if(alwaysAllowTarget(tool.name,args))choices.push(['always','Always allow']);
    else if(alwaysAsksTool(tool.name,args))controls.append(element('p',ALWAYS_ASKS_NOTE,'small muted'));
    const reenable=()=>controls.querySelectorAll('button').forEach(item=>{item.disabled=item===allowButton&&!proposalShown;}); // a change tool stays blocked until its proposal has been shown
    for(const [allow,label] of choices) {
      const button=element('button',label);button.type='button';button.dataset.toolApproval=String(allow);
      if(allow===true){allowButton=button;button.disabled=change;} // the proposal must be shown before it can be allowed
      button.onclick=async()=>{controls.querySelectorAll('button').forEach(item=>item.disabled=true);try{
        const outcome=allow==='always'
          ?await allowAlways({client:api.sessionClient(),args,approve:()=>approval(message.toolRunId,true),confirm:confirmAction})
          :await approval(message.toolRunId,allow);
        if(outcome==='cancelled')reenable();
      }catch(error){failure.textContent=error.message;reenable();}};
      controls.append(button);
    }root.append(controls);
  }
  return true;
}
