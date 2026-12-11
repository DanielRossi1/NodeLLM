import {link} from './message-link.js';
import * as native from './native.js';
import * as api from './api.js';
import {card as fileCard} from './work-files.js';
import {kind} from './file-viewer.js';
import {changeTools,appliedVersion} from './tool-change.js';
import {changeSection,proposalSection} from './tool-change-card.js';
import {section} from './tool-output.js';
import {runSections} from './code-run-card.js';
import {dismissed} from './user-question.js';
import {cancelledLabel,expiryText} from './tool-outcome.js';
const labels={'browser.open':'Open web page','browser.read':'Read browser page','browser.find':'Find on page','browser.click':'Click element','browser.type':'Type in element','browser.back':'Browser back','browser.close':'Close browser','code.run':'Code execution','code.execute':'JavaScript','python.execute':'Python · MicroPython','web.search':'Web search','web.fetch':'Read web page','web.images':'Image search','skills.run':'Run skill guide','user.ask':'Question for you','documents.read':'Read document','data.csv':'Parse CSV','skills.read':'Read guide','project.write_file':'Write project file','project.read_file':'Read project file','project.edit_file':'Edit project file','project.move_file':'Move project file','project.delete_file':'Delete project file','chat.search':'Search this conversation','knowledge.search':'Search your documents','chart.create':'Create chart','diagram.create':'Create diagram','skills.create':'Create skill','mcp.tools':'Find MCP tools','mcp.call':'MCP tool'};
const titles={code:'Code',query:'Search',path:'File',content:'Content',url:'Page',offset:'Text position',id:'Document',question:'Question',choices:'Suggested answers',name:'Guide',text:'Data',delimiter:'Delimiter',old_text:'Replace',new_text:'With',description:'Description',server:'Server',tool:'Tool',arguments:'Arguments',data:'Visual data'};
const consent={'browser.open':'Opens a public https page in an isolated browser, without credentials or private network access.','browser.type':'Types text into a page field. Text you approve can leave the phone.','user.ask':'Asks for text input. An answer never grants tool permissions.','web.fetch':'Reads a public HTTPS page, without credentials or private network access.','documents.read':'Reads prepared text from your own document.','data.csv':'Parses supplied text locally, without executing code.','skills.read':'Reads an installed guide; it grants no permissions.','project.read_file':'Reads a file in this project.','chart.create':'Validates chart data on this phone and returns a chart block; it saves no file.','diagram.create':'Validates diagram data on this phone and returns a diagram block; it saves no file.'};
const states={WAITING_INPUT:'Waiting for your answer',WAITING_APPROVAL:'Waiting for master',QUEUED:'Queued',RUNNING:'Running',COMPLETED:'Completed',FAILED:'Failed',CANCELLED:'Cancelled',INTERRUPTED:'Interrupted'};
const notes={'web.search':'Sends the query to the search provider configured on the node.','project.write_file':'Creates or replaces {path} in this project. Nothing else changes.','project.edit_file':'Replaces one passage in {path}. Nothing else changes.','project.delete_file':'Deletes {path} from this project. Nothing else changes.','project.move_file':'Renames {path} in this project; the old path is removed. Nothing else changes.','skills.create':'Adds the skill {name} for every chat on this node. It grants no permissions.','mcp.call':'Calls {tool} on the MCP server {server}, which can act outside the node.'};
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
  const summary=element('summary');const stateLabel=tool.state==='WAITING_INPUT'&&dismissed(message.toolRunId)?'Dismissed, no answer sent':tool.state==='CANCELLED'?cancelledLabel(tool.output):states[tool.state]||tool.state;
  const expiry=tool.state==='WAITING_APPROVAL'?expiryText(tool.approvalExpiresAt):null;
  summary.append(element('span',labels[tool.name]||tool.name),element('span',stateLabel,'tool-state'));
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
    const controls=element('div',null,'tool-approval');const note=element('span',(notes[tool.name]||consent[tool.name]||'Runs code in the isolated sandbox, without file or network access.').replace('{path}',args.path||'this file').replace('{name}',args.name||'').replace('{tool}',args.tool||'a tool').replace('{server}',args.server||''));
    const target=approvalTarget(tool.name,args),size=approvalSize(tool.name,args);
    controls.append(note);
    if(target!==null)controls.append(element('p',target,'tool-consent'));
    if(expiry)controls.append(element('p',expiry,'tool-duration'));
    if(size)controls.append(element('p',size,'tool-duration'));
    let allowButton=null;
    if(change){controls.append(proposalSection(tool.name,args,api.request,()=>{if(allowButton)allowButton.disabled=false;}));}
    const failure=element('p',null,'tool-error');controls.append(failure);
    for(const [allow,label] of [[false,'Deny'],[true,'Allow once']]) {
      const button=element('button',label);button.type='button';button.dataset.toolApproval=String(allow);
      if(allow){allowButton=button;button.disabled=change;} // the proposal must be shown before it can be allowed
      button.onclick=async()=>{controls.querySelectorAll('button').forEach(item=>item.disabled=true);try{await approval(message.toolRunId,allow);}catch(error){failure.textContent=error.message;controls.querySelectorAll('button').forEach(item=>item.disabled=false);}};
      controls.append(button);
    }root.append(controls);
  }
  return true;
}
