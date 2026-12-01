import {holdable} from './history-hold.js';
// Presentation only: callers own navigation, admission and persistence.
export function button(label,action,notify,className='secondary'){
 const element=document.createElement('button');element.type='button';element.textContent=label;element.className=className;
 element.onclick=async()=>{try{await action();}catch(error){notify(error.message);}};return element;
}
export function landing(panel,projects,create,choose,notify,menu=()=>{}){
 panel.classList.add('work-landing');
 const title=document.createElement('h2'),note=document.createElement('p'),list=document.createElement('div');
 title.textContent='What will you build?';note.textContent='A space for your code, files and conversations.';note.className='muted';list.className='work-project-list';
 panel.append(title,note,button('New project',create,notify,'primary'));
 if(projects.length){const label=document.createElement('h3');label.textContent='Your projects';list.append(label);}
 for(const project of projects){const item=button(project.title,()=>choose(project.id),notify,'work-project-link');item.dataset.projectId=project.id;item.setAttribute('aria-haspopup','menu');const held=holdable(item,()=>menu(item,project));item.onclick=async()=>{if(held())return;try{await choose(project.id);}catch(error){notify(error.message);}};list.append(item);}
 panel.append(list);
}
/** Project bar: back to all projects, project title (project home), Files toggle and secondary actions. */
export function bar(root,project,{files,home,back,toggleFiles,actions},notify){
 const leave=button('←',back,notify,'icon-button work-back'),title=button(project.title,home,notify,'work-project-title');
 leave.setAttribute('aria-label','All projects');title.dataset.projectView='conversations';title.setAttribute('aria-label',`${project.title}: project conversations`);
 const open=button('Files',toggleFiles,notify,'work-files-toggle');open.id='work-files';open.dataset.projectView='files';open.setAttribute('aria-pressed',String(files));
 const menu=document.createElement('details'),summary=document.createElement('summary'),options=document.createElement('div');
 menu.className='work-project-menu';summary.textContent='⋯';summary.setAttribute('aria-label','Project actions');options.className='work-project-options';
 for(const [label,action] of actions)options.append(button(label,()=>{menu.open=false;return action();},notify,label==='Delete project'?'danger':'secondary'));
 menu.append(summary,options);root.replaceChildren(leave,title,open,menu);
}
export function conversations(panel,chats,open,notify,empty='Write below to start the first conversation in this project.'){
 const section=document.createElement('section'),label=document.createElement('h3');
 section.className='work-conversations';label.textContent='Conversations';section.append(label);
 for(const chat of chats)section.append(button(chat.title,()=>open(chat.id),notify));
 if(!chats.length){const note=document.createElement('p');note.className='muted work-empty';note.textContent=empty;section.append(note);}
 panel.append(section);
}
