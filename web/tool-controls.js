import * as api from './api.js';
import {projectId} from './work-context.js';
import {noteMarkup as attachmentNote} from './chat-attachments.js';
import * as skillPicker from './skill-selection.js';
import * as imageCapability from './image-capability.js';
import * as skillSheet from './skill-sheet.js';
export const restoreSkills = id => skillPicker.restore(id), resetSkills = () => skillPicker.reset();
const labels = { 'web.search': 'Web search', 'deep.research': 'Deep research', 'code.run': 'Code execution', 'web.images': 'Images', 'mcp.call': 'MCP', 'browser.open': 'Browser' };
const efforts = ['auto','low','medium','high'];
const effortLabels = ['Auto','Low','Medium','High'];
const approvals = ['ask','auto_read','auto_allowed'];
const approvalLabels = ['Ask','Auto-approve reads','Auto-approve allowed actions'];
let prefilled = false, prefilledLow = false,codeTools=['code.run'],projectTools=[],skillReader=false,questionTool=false,csvTool=false,webTools=[],browserTools=[],mcpTools=[],documentReader=false;
// The tool choices saved in the profile: undefined until the profile is read, null when none was ever saved (the node default applies).
let profileTools = undefined, toolsApplied = false;
let selected = new Set(), profile = { thinkingEffort:'auto', approvalMode:'ask' }, pending = Promise.resolve(), repaint = () => {};
// A sign-out or key change returns the + menu to defaults: the previous user's choices, effort and approvals are not sent with the next request.
api.onUserReset(() => {
  selected.clear(); profileTools = undefined; toolsApplied = false; profile = { thinkingEffort:'auto', approvalMode:'ask' }; prefilled = prefilledLow = false; codeTools = ['code.run'];
  projectTools = []; webTools = []; browserTools = []; mcpTools = []; skillReader = questionTool = csvTool = documentReader = false; pending = Promise.resolve(); retryLoad = null; repaint();
});
// A failed request is shown unless the session ended: a refused request after a reset is not an error for the user.
const notice = error => error?.code === 'SESSION_ENDED' ? '' : error.message;
// A tool is offered only when the node has it available and its policy does not deny it (DENY tools never reach a request).
const offered = (catalog, id) => catalog.tools.some(tool => tool.id === id && tool.available && tool.policy !== 'DENY');
const denied = tool => tool?.policy === 'DENY', OWNER_ONLY = 'Only the node owner can use this';
export const reasoningPrefilled = () => profile.thinkingEffort === 'low' ? prefilledLow : prefilled;
/** Tools the user turned on in the + menu. */
// Work project file tools are not a toggle: every conversation of an open project gets them, presets included.
export const chosen = () => [...new Set([...[...selected].flatMap(tool=>tool==='code.run'?codeTools:tool==='web.search'?webTools:tool==='browser.open'?browserTools:tool==='mcp.call'?mcpTools:[tool]),...(projectId()?projectTools:[])])];
// Offered without a toggle, always under the master policy: node skills in every chat, file writes in a Work project.
export const mode = () => [...new Set([...chosen(),...(skillReader?['skills.read']:[]),...(questionTool?['user.ask']:[]),...(csvTool?['data.csv']:[]),...(documentReader?['documents.read']:[])])];
/** Tools of a hands-free turn: the chat's own choices plus MCP when the node offers it. Spoken requests (timer, alarm, calendar) need the built-in tools and
 *  nothing on screen can be tapped meanwhile; the master's policy and per-call approvals still apply to every call. */
export const voiceMode = () => [...new Set([...mode(), ...mcpTools])];
export const preferences = () => ({ thinkingEffort: profile.thinkingEffort, rollingContext:true });
// Waits for the profile requests. Their errors are already shown in the menu, so a failure never blocks Send; a failed initial
// load is retried here, so one transient error does not leave the effort and approval choices unloaded for the whole session.
let retryLoad = null;
export const flush = async () => {
  await pending.catch(() => {});
  if (retryLoad) { const retry = retryLoad; retryLoad = null; pending = retry(); await pending.catch(() => {}); }
};
export function markup() {
  return `<div id="composer-menu" class="composer-menu" role="dialog" aria-label="Chat options" tabindex="-1" hidden>
<div class="slider-setting"><label for="chat-effort">Thinking effort <output id="chat-effort-value">Auto</output></label><input id="chat-effort" type="range" min="0" max="3" step="1" value="0" disabled></div>
<div class="slider-setting"><label for="chat-approvals">Approvals <output id="chat-approvals-value">Ask</output></label><input id="chat-approvals" type="range" min="0" max="2" step="1" value="0" disabled></div>
${attachmentNote()}<button type="button" id="skill-picker-toggle" class="skill-toggle" aria-haspopup="dialog" aria-controls="skill-sheet" hidden><span>Skills</span><small id="skill-picker-count"></small></button><div class="chat-tool-options">${Object.entries(labels).map(([id,label]) => `<button type="button" data-tool="${id}" aria-pressed="false" disabled><span>${label}</span><small></small></button>`).join('')}</div><p id="tool-selection-note" role="status"></p></div>`;
}
export function bind() {
  const toggle = document.querySelector('#composer-plus'), menu = document.querySelector('#composer-menu');
  if (!toggle || !menu) return () => {};
  let active = true, saved = null;
  const earlier = pending.catch(() => {}); profile = { thinkingEffort:'auto', approvalMode:'ask' };
  const buttons = [...menu.querySelectorAll('[data-tool]')], client = api.sessionClient();
  const note = document.querySelector('#tool-selection-note');
  const skillsCleanup = skillPicker.bind(), skillToggle = menu.querySelector('#skill-picker-toggle');
  skillToggle.onclick = () => { close(); skillSheet.open(); };
  // Focus moves into the menu when it opens and returns to the + button when it closes from inside (Escape, a sheet opened from it); a tap elsewhere keeps the focus where the user put it.
  const close = () => { const inside = menu.contains?.(document.activeElement); menu.hidden = true; toggle.setAttribute('aria-expanded','false'); if (inside) toggle.focus?.(); };
  let availabilityVersion = 0;
  const availability = (catalog,caps) => {
    imageCapability.set(caps); // the + menu's image and camera buttons follow the loaded model
    codeTools=['code.run'].filter(id=>offered(catalog,id));
    prefilled = caps.models.some(model => model.prefilledReasoning); prefilledLow = caps.models.some(model => model.prefilledReasoningLow);
    const modelReady = caps.models.some(model => model.tools);
    // Honest about how tools reach this model: its own template format, the node's generic one, or none.
    note.textContent = caps.models.some(model => model.toolProtocol === 'node-xml-v1') ? 'This model has no tool format of its own: NodeLLM describes the tools, so calls may be less reliable.' :
      caps.models.length && !modelReady ? 'This model cannot use tools: its instructions are fixed by the model.' : '';
    projectTools=modelReady?['project.read_file','project.list_files','project.edit_file','project.write_file','project.move_file','project.delete_file'].filter(id=>offered(catalog,id)):[];
    skillReader = modelReady && offered(catalog,'skills.read');
    skillPicker.refresh(skillReader);
    documentReader=modelReady&&offered(catalog,'documents.read');
    csvTool=modelReady&&offered(catalog,'data.csv');questionTool=modelReady&&offered(catalog,'user.ask');webTools=modelReady?['web.search','web.fetch'].filter(id=>offered(catalog,id)):[];
    browserTools=modelReady?['browser.open','browser.read','browser.find','browser.click','browser.type','browser.back','browser.close'].filter(id=>offered(catalog,id)):[];
    mcpTools=modelReady&&offered(catalog,'mcp.call')?['mcp.tools','mcp.call'].filter(id=>offered(catalog,id)):[];
    buttons.forEach(button => {
      const tool = catalog.tools.find(item => item.id === button.dataset.tool);
      button.disabled = !offered(catalog,button.dataset.tool) || !modelReady;
      if(button.dataset.tool==='code.run')button.disabled=!modelReady || codeTools.length===0;
      if(button.dataset.tool==='mcp.call')button.disabled=mcpTools.length===0;
      if(button.dataset.tool==='web.search'){button.disabled=!modelReady||webTools.length===0;button.querySelector('span').textContent=webTools.includes('web.search')?'Web search':'Read web pages';}
      button.title = !modelReady ? 'Load a model that supports tools' : denied(tool) ? OWNER_ONLY : tool?.reason || 'Unavailable';
      if(button.dataset.tool==='code.run' && !button.disabled)button.title='Runs code in an isolated sandbox, without file or network access';
      button.querySelector('small').textContent = !tool?.ready ? tool?.id === 'web.search' ? 'Setup required' : 'Unavailable' : tool?.policy === 'DENY' ? 'Denied' : '';
      if(button.dataset.tool==='browser.open'){button.disabled=!modelReady||!browserTools.includes('browser.open');if(!button.disabled)button.title='Browse pages that need scripts or clicks, in an isolated browser. Reads only; typing asks the master.';}
      if(button.dataset.tool==='web.search'&&!button.disabled)button.title=webTools.includes('web.search')?'Search and read public pages under node policy':'Read public pages; search is unavailable under node policy';
      if (button.disabled) selected.delete(button.dataset.tool);
    });
    if (buttons.every(button => button.disabled)) toolsApplied = false; // no tool-capable model right now: the saved choices come back with the next one
    paint(); applyStored();
  };
  const refresh = async () => {
    if (!api.connected()) return;
    const captured = ++availabilityVersion; buttons.forEach(button => button.disabled = true);
    try {
      const [catalog,caps] = await Promise.all([client('/api/tools'),client('/api/capabilities')]);
      if (active && captured === availabilityVersion) availability(catalog,caps);
    } catch (error) { if (active && captured === availabilityVersion) { selected.clear(); projectTools=[];webTools=[];browserTools=[];mcpTools=[]; skillReader = questionTool = csvTool = documentReader = false; paint(); note.textContent = notice(error); } }
  };
  toggle.onclick = () => { if (menu.hidden) refresh(); menu.hidden = !menu.hidden; toggle.setAttribute('aria-expanded',String(!menu.hidden)); if (!menu.hidden) menu.focus?.(); };
  const outside = event => { if (!menu.contains(event.target) && !toggle.contains(event.target)) close(); };
  const keyboard = event => { if (event.key === 'Escape' && !event.defaultPrevented && !menu.hidden) { event.preventDefault();close(); toggle.focus(); } };
  document.addEventListener('pointerdown',outside); document.addEventListener('keydown',keyboard);
  window.addEventListener?.('nodellm:updated',refresh);
  // Enabled rows state On or Off; disabled rows keep the reason the availability pass set (Setup required, Denied, Unavailable).
  const paint = () => buttons.forEach(button => {
    const on = selected.has(button.dataset.tool);
    button.setAttribute('aria-pressed',String(on));
    if (!button.disabled) button.querySelector('small').textContent = on ? 'On' : 'Off';
  });
  // New chats start from the saved choices; with none saved, MCP is on whenever the node offers it, so built-in services (timer, alarm, calendar) work without a visit to the menu.
  // Applied once per session, when a model that uses tools is ready, so a choice made in the menu is never overwritten by a later refresh.
  const applyStored = () => {
    if (toolsApplied || profileTools === undefined || buttons.every(button => button.disabled)) return;
    toolsApplied = true;
    const wanted = profileTools ?? (mcpTools.length ? ['mcp.call'] : []);
    buttons.forEach(button => { if (!button.disabled && wanted.includes(button.dataset.tool)) selected.add(button.dataset.tool); });
    paint();
  };
  const saveTools = () => {
    const chatTools = [...selected].filter(id => id in labels).join(',');
    profileTools = chatTools ? chatTools.split(',') : [];
    pending = pending.catch(() => {}).then(() => client('/api/profile',{method:'PATCH',body:JSON.stringify({chatTools})})).catch(error => { if (active) note.textContent = notice(error); });
  };
  repaint = () => { note.textContent = ''; paint(); };
  buttons.forEach(button => button.onclick = () => { if (button.disabled) return; selected.has(button.dataset.tool) ? selected.delete(button.dataset.tool) : selected.add(button.dataset.tool); toolsApplied = true; paint(); saveTools(); });
  for (const [id,key,values,names] of [['chat-effort','thinkingEffort',efforts,effortLabels],['chat-approvals','approvalMode',approvals,approvalLabels]]) {
    const input = document.querySelector(`#${id}`), output = document.querySelector(`#${id}-value`);
    input.oninput = () => { profile[key] = values[Number(input.value)]; output.textContent = names[Number(input.value)]; };
    input.onchange = () => {
      const update = { [key]:profile[key] };
      // A refused save is shown and returns the slider and its label to the value the node still holds.
      pending = pending.catch(() => {}).then(() => client('/api/profile',{method:'PATCH',body:JSON.stringify(update)})).then(() => { if (saved) saved[key] = update[key]; }, error => {
        if (!active) return;
        note.textContent = notice(error);
        if (!saved) return;
        profile[key] = saved[key]; const index = Math.max(0,values.indexOf(saved[key])); input.value = index; output.textContent = names[index];
      });
    };
  }
  const load = () => Promise.all([client('/api/profile'),client('/api/tools'),client('/api/capabilities')]).then(([stored,catalog,caps]) => {
    if (!active) return;
    profile = { thinkingEffort:stored.thinkingEffort || 'auto', approvalMode:stored.approvalMode || 'ask' }; saved = { ...profile };
    for (const [id,key,values,names] of [['chat-effort','thinkingEffort',efforts,effortLabels],['chat-approvals','approvalMode',approvals,approvalLabels]]) {
      const index = Math.max(0,values.indexOf(profile[key]));
      document.querySelector(`#${id}`).value = index; document.querySelector(`#${id}`).disabled = false;
      document.querySelector(`#${id}-value`).textContent = names[index];
    }
    profileTools = typeof stored.chatTools === 'string' ? stored.chatTools.split(',').filter(Boolean) : null;
    if (availabilityVersion === 0) availability(catalog,caps);
    applyStored();
    note.textContent = 'Approvals follow the node permissions.';
  });
  if (api.connected()) {
    pending = earlier.then(load);
    const retry = () => load().catch(error => { if (active) { note.textContent = notice(error); retryLoad = retry; } });
    pending.catch(() => { if (active) retryLoad = retry; });
  } else { selected.clear(); projectTools=[];webTools=[];browserTools=[];mcpTools=[]; skillReader = questionTool = csvTool = documentReader = false; pending = Promise.resolve(); }
  pending.catch(error => { if (active) note.textContent = notice(error); });
  paint();
  return () => { active = false; document.removeEventListener('pointerdown',outside); document.removeEventListener('keydown',keyboard); window.removeEventListener?.('nodellm:updated',refresh); skillsCleanup(); repaint = () => {}; retryLoad = null; };
}
