import { openDialog } from './dialog-open.js';
import { confirmAction } from './confirm-dialog.js';
import { handoff } from './key-handoff.js';   // first import: evaluated before every other module, so the #key= fragment is gone before any of them runs
import * as views from './views.js';
import * as work from './work-ui.js';
import * as api from './api.js';
import * as native from './native.js';
import * as chat from './chat.js';
import * as draft from './chat-draft.js';
import * as history from './history-drawer.js';
import * as status from './status-page.js';
import * as models from './models-page.js';
import * as administration from './administration.js';
import * as personal from './personal-settings.js';
import * as skillsLibrary from './skills-library.js';
import * as nodeState from './node-state.js';
import { initializeTheme } from './theme.js';
import { syncThemeWithAccount } from './theme-sync.js';
import { navigationIcon } from './navigation-icons.js';
import * as back from './back-navigation.js';
import { isEditableElement, keyboardTracker } from './keyboard-viewport.js';
const handoffError = handoff.cleared ? '' : 'The sign-in code could not be removed from this tab. Close the tab, then open the node address again without the code.';
// The Skills page is reached from Profile and the composer, so it is not a navigation tab.
const pages = {chat:['Chat'],node:['Status'],models:['Models'],admin:['Administration'],profile:['Profile'],skills:['Skills']};
const content = document.querySelector('#content'), dialog = document.querySelector('#login-dialog');
let current = 'chat', cleanup = () => {}, toastTimer;
function toast(message) { const element = document.querySelector('#toast'); element.textContent = message; element.hidden = false; clearTimeout(toastTimer); toastTimer = setTimeout(() => {element.hidden = true;},5000); }
const drawer = history.bind(async id => { const loading=await chat.open(id);if(loading===false)return false;render('chat'); },async () => { if(chat.navigationLocked())throw new Error('Wait for the response or stop it.');if(!await chat.discardAllowed())return false;await chat.reset(); render('chat'); },toast);
const drawerProfile = document.querySelector('#drawer-profile'), drawerSkills = document.querySelector('#drawer-skills');
if (drawerProfile) drawerProfile.onclick = () => { drawer.close(); render('profile'); };
if (drawerSkills) drawerSkills.onclick = () => { drawer.close(); render('skills'); };
function maybePinSidebar(force = false) {
  if (native.available() || typeof matchMedia !== 'function' || !matchMedia('(min-width:1024px)').matches) return;
  if (force || !document.querySelector('#history-drawer')?.classList.contains('open')) drawer.open();
}
globalThis.matchMedia?.('(min-width:1024px)')?.addEventListener?.('change', event => { if (event.matches) maybePinSidebar(); });
work.install({busy:chat.busy,reset:chat.reset,discard:chat.discardAllowed,navigate:()=>render('chat'),open:async(id,beforeOpen)=>{const loading=await chat.open(id,beforeOpen);if(loading===false)return false;render('chat');return loading;},notify:toast});
function allowed(view) { return view in pages && (native.available() || !['node','admin','models'].includes(view)); }
function navigation() {
  const nav = document.querySelector('#main-nav'); nav.replaceChildren(); nav.hidden = !native.available();
  if (!native.available()) return;
  for (const [id,[label]] of Object.entries(pages)) {
    if (!allowed(id) || id === 'skills') continue;
    const button = document.createElement('button'); button.dataset.view = id; button.setAttribute('aria-current',id === current ? 'page' : 'false');
    button.append(navigationIcon(id),document.createTextNode(label)); button.onclick = () => render(id); nav.append(button);
  }
}
async function access() {
  if (!api.connected()) { openDialog(dialog); return; }
  if (native.available()) return;
  if (!await confirmAction({title:'Disconnect this device?',text:'Disconnect this device from the node?',confirmLabel:'Disconnect',danger:false})) return;
  const forgotten=api.disconnect();render('profile');if(!forgotten)toast('Signed out for now. Clear this site’s data to remove saved access.');
}
/** The + menu's Skills sheet opens the Skills page on one guide (or on the list). */
window.addEventListener('nodellm:open-skills', event => { skillsLibrary.focus(event.detail); render('skills'); });
/** The image dock's notice links here when no text model is known; Models is a master page, so only the master can reach it. */
window.addEventListener('nodellm:open-models', () => render('models'));
function render(view) {
  if (view === 'history') { drawer.open(); return; }
  const aliases = {server:'admin',clients:'admin',queue:'node',settings:'profile'};
  view = aliases[view] || view;
  cleanup(); current = allowed(view) ? view : 'chat';
  document.body.dataset.view = current; document.body.dataset.native = String(native.available());
  document.querySelector('#page-title').textContent = pages[current][0];document.querySelector('#page-title').hidden=current==='chat';document.querySelector('#chat-mode').hidden=current!=='chat';document.querySelector('#handsfree-toggle').hidden=current!=='chat'; document.querySelector('#chat-model').hidden = current !== 'chat';
  content.innerHTML = views[current](); navigation();
  if (current === 'chat') {const a=chat.bind(() => openDialog(dialog)),b=work.bind();cleanup=()=>{b();a();};}
  else if (current === 'node') cleanup = status.bind();
  else if (current === 'models') cleanup = models.bind();
  else if (current === 'admin') cleanup = administration.bind(render);
  else if (current === 'skills') cleanup = skillsLibrary.bind();
  else { cleanup = personal.bind(); document.querySelector('#profile-access')?.addEventListener('click',access); }
  content.querySelectorAll('[data-native-only]').forEach(element => element.hidden = !native.available());
  content.querySelectorAll('[data-client-only]').forEach(element => element.hidden = native.available());
  content.querySelectorAll('[data-view]').forEach(button => button.onclick = () => render(button.dataset.view));
  nodeState.refresh(); if (current !== 'chat') content.scrollTop = 0;
}
/** The one reset of the screens for a user change: sign-out, a key change, a revoked key or access changed in another tab. Drops the open chat, drawers, draft and work state. */
function resetScreens() { drawer.close(); work.clear(); draft.clear(); render('chat'); }
window.addEventListener('nodellm:user-reset', event => { resetScreens(); if (event.detail?.reason === 'revoked') toast('Saved access has expired or was revoked. Sign in with a valid key.'); });
document.querySelector('#login-close').onclick = () => dialog.close();
document.querySelector('#login-form').onsubmit = async event => {
  event.preventDefault(); if(handoffError){document.querySelector('#login-error').textContent=handoffError;return;} const input = document.querySelector('#api-key'), button = event.currentTarget.querySelector('[type=submit]'); button.disabled = true;
  try { await api.connect(input.value.replace(/\s+/g,''),{remember:document.querySelector('#remember-access').checked}); resetScreens(); input.value = ''; document.querySelector('#login-error').textContent = ''; dialog.close(); render(current); maybePinSidebar(true); syncThemeWithAccount(); if(api.storageWarning())toast(api.storageWarning()==='save'?'Signed in for this session. Browser storage is unavailable.':'Clear this site’s data to remove previously saved access.'); }
  catch (error) { if(error.code!=='SIGN_IN_SUPERSEDED')document.querySelector('#login-error').textContent = error.message + (error.status===401?' Check that you pasted the full key copied from the app.':''); }
  finally { button.disabled = false; }
};
initializeTheme(); render('chat'); back.install(render);
draft.install({connected:api.connected,client:api.sessionClient,busy:chat.busy,navigate:()=>render('chat'),report:toast,confirmReplace:message=>confirmAction({title:'Replace the draft?',text:message,confirmLabel:'Replace',danger:false})});
window.addEventListener('nodellm:updated',() => { nodeState.refresh(); });
if (native.available()) {
  dialog.querySelectorAll('[data-client-only]').forEach(element=>element.hidden=true);
  api.connect('').then(() => { render(current); return syncThemeWithAccount(); }).catch(error => toast(error.message));
} else {
  const restore=()=>api.restoreSavedAccess().then(session=>{if(session){render(current);maybePinSidebar(true);syncThemeWithAccount();}}).catch(error=>{
    if(error.code!=='SIGN_IN_SUPERSEDED')toast(error.status===401?'Saved access has expired or was revoked. Sign in with a valid key.':'Could not restore access. Reconnect to the node and reload, or sign in.');
  });
  // A key handed over by QR waits for the user: saved access is not restored (no request leaves) until the dialog closes without signing in.
  if(handoffError){document.querySelector('#login-error').textContent=handoffError;document.querySelector('#remember-access').checked=false;openDialog(dialog);}
  else if(handoff.key){document.querySelector('#api-key').value=handoff.key;document.querySelector('#remember-access').checked=false;
    if(api.hasSavedAccess())document.querySelector('#login-error').textContent='This device already has saved access. Signing in with this key replaces it; Cancel keeps the saved access.';
    dialog.addEventListener('close',()=>{if(!api.connected())restore();},{once:true});openDialog(dialog);}
  else{document.querySelector('#remember-access').checked=api.hasSavedAccess();restore();}
  window.addEventListener('storage',event=>{if(api.savedAccessChanged(event)){render('profile');toast('Access changed in another tab. Sign in again.');}});
}
// The keyboard decision lives in keyboard-viewport.js; this only feeds it the visual viewport and toggles the nav.
const keyboard = keyboardTracker();
function updateKeyboardOpen(resetBaseline = false) {
  const viewport = window.visualViewport; if (!viewport) return;
  const editableFocused = isEditableElement(document.activeElement);
  document.body.classList.toggle('keyboard-open', keyboard.update(viewport.width, viewport.height, { editableFocused, reset: resetBaseline }));
}
window.visualViewport?.addEventListener('resize', () => updateKeyboardOpen());
window.addEventListener('orientationchange', () => updateKeyboardOpen(true));
// Focus leaves the element before the focus moves on, so focusout re-checks on the next task.
document.addEventListener('focusin', () => updateKeyboardOpen());
document.addEventListener('focusout', () => setTimeout(() => updateKeyboardOpen()));
updateKeyboardOpen();
