import {chatListScope} from './chat-list-scope.js';
import * as api from './api.js';
import * as native from './native.js';
import * as work from './work-ui.js';
import * as titles from './history-title.js';
import * as bodies from './history-body-search.js';
import * as integrity from './workspace-integrity.js';
import {holdable} from './history-hold.js';
import {placeMenu} from './menu-place.js';
import {confirmAction} from './confirm-dialog.js';
import * as imageGeneration from './image-generation.js';
import {kindOf, LABELS} from './chat-kind.js';
import {effectiveFilter, savedFilter, rememberFilter, visibleChats, kindCounts, kindLabel, pillState} from './history-kind.js';
import {navigationIcon} from './navigation-icons.js';
let open = false, archived = false, version = 0;
export function bind(choose, fresh, notify) {
  const drawer = document.querySelector('#history-drawer'), backdrop = document.querySelector('#drawer-backdrop');
  const toggle = document.querySelector('#history-toggle'), menu = document.querySelector('#history-menu');
  let menuAnchor = null, chats=[],loaded=false,bodyState={matches:[],searching:false,error:''};
  const rename=titles.bind(()=>window.dispatchEvent(new Event('nodellm:history')));
  const search=document.querySelector('#history-search'),warning=document.querySelector('#history-integrity');
  const currentFilter = () => effectiveFilter(savedFilter(), {imageModel: !!imageGeneration.imageModel(), textModel: imageGeneration.textModelLoaded()});
  const chooseKind = value => { rememberFilter(value); renderItems(); if (api.connected()) api.sessionClient()('/api/profile', {method: 'PATCH', body: JSON.stringify({historyKind: value})}).catch(() => {}); };
  document.querySelectorAll('[data-history-kind]').forEach(button => button.onclick = () => chooseKind(button.dataset.historyKind));
  let unavailable=false;const clearWarning=()=>{unavailable=false;integrity.render(warning,null);};
  const hideMenu = () => { const focused = menu.contains(document.activeElement); menu.hidden = true; if (focused && menuAnchor?.isConnected) menuAnchor.focus(); };
  const pinned = () => !native.available() && typeof matchMedia === 'function' && matchMedia('(min-width:1024px)').matches;
  // Only the overlay drawer is modal: a pinned sidebar sits beside the page, so it neither traps Tab nor hides the rest from screen readers.
  const modal = () => { backdrop.hidden = pinned(); drawer.setAttribute('aria-modal', String(!pinned())); };
  const close = () => { rename.cancel();bodySearch.cancel();clearWarning();open = false;chats=[];loaded=false; version++; hideMenu(); drawer.classList.remove('open'); drawer.inert = true; backdrop.hidden = true; toggle.setAttribute('aria-expanded','false'); toggle.focus(); };
  const show = () => { chats=[];loaded=false;search.value='';document.querySelector('#history-list').replaceChildren(); document.querySelector('#history-status').textContent = 'Loading…'; open = true; drawer.inert = false; drawer.classList.add('open'); modal();  toggle.setAttribute('aria-expanded','true'); refresh(); if (!pinned()) document.querySelector('#history-close').focus(); };
  // Sign-out or another key: the previous user's rows and search text are dropped and an open drawer repaints; the archive view is a view preference, not user data.
  api.onUserReset(() => { search.value = ''; chats = []; loaded = false; bodySearch.cancel(); bodyState = {matches:[],searching:false,error:''}; document.querySelector('#history-list').replaceChildren(); renderItems(); });
  const bodySearch=bodies.bind(api.sessionClient,()=>open&&loaded&&!unavailable&&api.connected()&&!work.enabled(),state=>{bodyState=state;renderItems();});
  search.oninput=()=>{hideMenu();if(work.enabled())refresh();else{if(!unavailable)bodySearch.update(search.value,archived);renderItems();}};
  toggle.onclick = () => open ? close() : show(); backdrop.onclick = close;
  globalThis.matchMedia?.('(min-width:1024px)')?.addEventListener?.('change', () => { if (open) modal(); });
  document.querySelector('#history-close').onclick = close;
  document.querySelector('#new-chat').onclick = async () => { close(); try{if(work.enabled())work.create();else await fresh();}catch(error){notify(error.message);} };
  document.querySelectorAll('[data-history-filter]').forEach(button => button.onclick = () => {
    archived = button.dataset.historyFilter === 'archived';
    document.querySelectorAll('[data-history-filter]').forEach(item => item.setAttribute('aria-pressed',String(item === button))); refresh();
  });
  /** Shared row menu for chats and projects: options are {label, run, disabled}; errors from run are shown as notices. */
  function showMenu(button, options) {
    if (!open || !button.isConnected) return;
    menuAnchor = button; menu.replaceChildren();
    for (const {label, run, disabled} of options) {
      const option = document.createElement('button'); option.setAttribute('role','menuitem'); option.textContent = label; option.disabled = !!disabled;
      option.onclick = async () => { hideMenu(); if (disabled) return; try { await run(); } catch (error) { notify(error.message); } };
      menu.append(option);
    }
    const bounds = button.getBoundingClientRect(); menu.hidden = false;
    placeMenu(menu, {left: bounds.left + 20, top: bounds.bottom, flipTop: bounds.top});
    menu.querySelector('button').focus();
  }
  async function chatAction(item, action, button) {
    if (action === 'rename') { await rename.open(item,api.sessionClient(),button); return; }
    if (action === 'delete' && !await confirmAction({ title: 'Delete this chat?', text: 'Delete this chat and all its versions?' })) return;
    const client = api.sessionClient();
    await client(`/api/chats/${item.id}/family`, action === 'delete' ? {method:'DELETE'} : {method:'PATCH',body:JSON.stringify({archived:!item.archived})});
    if(action==='delete')window.dispatchEvent(new CustomEvent('nodellm:chat-deleted',{detail:{familyId:item.familyId||item.id}}));
    window.dispatchEvent(new Event('nodellm:history')); await refresh();
  }
  function context(item, button) {
    showMenu(button, [['Rename','rename'],[item.archived ? 'Restore' : 'Archive','archive'],['Delete','delete']].map(([label,action]) => ({
      label, disabled: unavailable && action !== 'rename', run: () => chatAction(item, action, button) })));
  }
  async function refresh() {
    if (!open) return;
    bodySearch.cancel();bodyState={matches:[],searching:false,error:''};clearWarning();chats=[];loaded=false;hideMenu();
    const isWork=work.enabled();document.querySelector('#history-heading').textContent=isWork?'Your projects':'Your chats';
    drawer.setAttribute('aria-label',isWork?'Projects':'Your chats');document.querySelector('#new-chat').textContent=isWork?'New project':'New chat';
    document.querySelector('#history-filter').hidden=isWork;const kinds=document.querySelector('#history-kind-filter');if(kinds)kinds.hidden=isWork;search.placeholder=isWork?'Search projects':'Search chats';
    search.setAttribute('aria-label',isWork?'Search projects':'Search chats');
    const captured = ++version, client = api.sessionClient(), list = document.querySelector('#history-list'), status = document.querySelector('#history-status');
    list.replaceChildren();status.textContent='Loading…';
    if (!api.connected()) { chats=[];loaded=false;list.replaceChildren(); status.textContent = 'Sign in to view your chats.'; return; }
    try {
      if(isWork){const count=await work.drawer(list,search.value,close,{current:()=>open&&captured===version,warn:value=>integrity.render(warning,value),menu:(button,project)=>showMenu(button,work.projectActions(project).map(([label,run])=>({label,run})))});if(open&&captured===version)status.textContent=count?'':'No projects found.';return;}
      const [data,projects]=await Promise.all([client('/api/chats'),client('/api/projects').catch(()=>null)]); if (!open || captured !== version) return;
      const notice=integrity.catalog(data);unavailable=!!notice;integrity.render(warning,notice);
      search.placeholder=unavailable?'Search available titles':'Search chats';search.setAttribute('aria-label',search.placeholder);
      loaded=true;chats=chatListScope(data.chats,projects);renderItems();if(!unavailable)bodySearch.update(search.value,archived);
    } catch (error) { if (open&&captured === version) status.textContent = error.message; }
  }
  function renderItems(){
    if(!open||work.enabled())return;
    const list=document.querySelector('#history-list'),status=document.querySelector('#history-status');
    if(!api.connected()){chats=[];loaded=false;list.replaceChildren();status.textContent='Sign in to view your chats.';return;}
    if(!loaded)return;
      list.replaceChildren();const filter=currentFilter();const items=visibleChats(chats,archived,search.value,bodyState.matches,filter);
      const counts=kindCounts(chats,archived,search.value,bodyState.matches);
      const searching=!!search.value.trim();
      document.querySelectorAll('[data-history-kind]').forEach(button => { const kind=button.dataset.historyKind, state=pillState(kind,filter,searching); button.textContent=`${LABELS[kind]} ${counts[kind]}`; button.setAttribute('aria-pressed',String(state.pressed)); button.disabled=state.disabled; });
      status.textContent = bodyState.error || (bodyState.searching ? 'Searching messages…' : items.length ? '' : search.value.trim() ? 'No matching chats.' : unavailable ? 'No available chats in this view.' : filter!=='all' ? `No ${archived?'archived ':''}${filter} chats.` : archived ? 'No archived chats.' : 'No saved chats.');
      for (const item of items) {
        const button = document.createElement('button'); button.className = 'history-entry'; button.textContent = item.title; button.prepend(navigationIcon(kindOf(item)==='image'?'image':'chat',kindLabel(item))); button.setAttribute('aria-haspopup','menu');
        const held = holdable(button, () => context(item, button));
        button.onclick = async () => { if (held()) return; close(); try { await choose(item.id); } catch (error) { notify(error.message); } };
        list.append(button);
      }
  }
  document.addEventListener('pointerdown',event => { if (!menu.contains(event.target) && !event.target.closest('.history-entry')) hideMenu(); });
  document.addEventListener('keydown',event => {
    // Escape belongs to the innermost surface: a dialog or the file viewer that already handled it (or sits above) keeps it, and a pinned sidebar is part of the page, not an overlay.
    if (event.key === 'Escape' && (!menu.hidden || open)) {
      if (event.defaultPrevented || event.target?.closest?.('dialog[open], #file-viewer') || document.querySelector('#file-viewer')) return;
      if (!menu.hidden) { event.preventDefault(); hideMenu(); return; }
      if (!pinned()) { event.preventDefault(); close(); }
      return;
    }
    if (open && !menu.hidden && ['Tab','ArrowDown','ArrowUp'].includes(event.key)) {
      const items = [...menu.querySelectorAll('button')], index = items.indexOf(document.activeElement), direction = event.shiftKey || event.key === 'ArrowUp' ? -1 : 1;
      event.preventDefault(); items[(index + direction + items.length) % items.length].focus(); return;
    }
    if (open && !pinned() && event.key === 'Tab') {
      const controls = [...drawer.querySelectorAll('button:not(:disabled),input:not(:disabled),summary')], first = controls[0], last = controls.at(-1);
      if (event.shiftKey && document.activeElement === first) { event.preventDefault(); last.focus(); }
      else if (!event.shiftKey && document.activeElement === last) { event.preventDefault(); first.focus(); }
    }
  });
  window.addEventListener('nodellm:work',()=>{close();});
  window.addEventListener('nodellm:history',() => { if (open) refresh(); });
  return { open:show, close };
}
