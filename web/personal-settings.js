import * as api from './api.js';
import * as native from './native.js';
import * as themePicker from './theme-picker.js';
import { confirmAction } from './confirm-dialog.js';
import * as promptLibrary from './prompt-library.js';
import * as activity from './activity.js';
import * as historyTransfer from './history-transfer-ui.js';
import * as knowledge from './knowledge-ui.js';
import * as licenses from './license-notices.js';
import { toggleSwitch } from './toggle-switch.js';
import { currentOutput } from './speech-output.js';
import { AUTOMATIC, chooseVoice, voicePreferences } from './speech-voice.js';
import { SPEECH_LANGUAGES, speechLanguage } from './speech-language.js';
import { voiceSend } from './voice-send.js';

let section = 'general';
const sections = { general: 'General', personalization: 'Personalization', data: 'Data controls', account: 'Account' };
export function markup() {
  return `
  <div class="preferences-layout"><nav class="preferences-nav" aria-label="Settings sections">${Object.entries(sections).map(([id,label]) => `<button class="secondary" data-preference-section="${id}">${label}</button>`).join('')}</nav>
  <section class="preferences-content"><div data-preference-panel="general"><h2>General</h2><div class="settings-row"><div><h3>Appearance</h3><p>Choose a theme for this device. System follows Light or Dark from your device settings.</p></div></div>${themePicker.markup()}
    <div class="settings-row"><div><h3>Activity</h3><p>Your token usage and most used models.</p></div><button class="secondary" id="profile-activity" ${api.connected()?'':'disabled'}>View activity</button></div><div class="settings-row"><div><h3>Language</h3><p>The interface is in English. You can chat in any language.</p></div></div></div>
  <form id="personalization-form" data-preference-panel="personalization" hidden><h2>Personalization</h2><label for="display-name">What should we call you?</label><input id="display-name" maxlength="64" required>
  <label for="user-occupation">Your role or occupation</label><input id="user-occupation" maxlength="160" placeholder="For example: software engineer, teacher, student">
  <label for="user-expertise">Experience and background</label><textarea id="user-expertise" rows="2" maxlength="320" placeholder="What you know already, and what you are learning"></textarea>
  <label for="user-interests">Interests and goals</label><textarea id="user-interests" rows="2" maxlength="600" placeholder="Topics, projects or goals that matter to you"></textarea>
  <label for="user-response-style">How should NodeLLM respond?</label><textarea id="user-response-style" rows="2" maxlength="320" placeholder="For example: brief explanations with practical examples"></textarea><p class="small muted">Optional. Shared only with your own requests. These details never change node access or permissions.</p>
  <label for="personal-instructions">Custom instructions</label><textarea id="personal-instructions" rows="5" maxlength="4000" placeholder="What should the assistant know to give you better responses?"></textarea>
<button class="primary" type="submit">Save preferences</button></form>
  <div class="settings-row" data-preference-panel="personalization" hidden><div><h3 id="voice-heading">Voice</h3><p>Read-aloud and hands-free use this voice. Only voices installed on this device are listed.</p><p id="voice-notice" class="small muted" role="status" hidden></p></div><label class="voice-choice"><span class="visually-hidden">Voice for read-aloud and hands-free</span><select id="speech-voice" aria-labelledby="voice-heading"></select></label></div>
  <div class="settings-row" data-preference-panel="personalization" hidden><div><h3 id="speech-language-heading">Speech language</h3><p>Used by hands-free and by transcription requests that do not name a language. Automatic uses the phone's language on the phone and lets the engine detect it for other clients.</p></div><label class="voice-choice"><span class="visually-hidden">Speech language</span><select id="speech-language" aria-labelledby="speech-language-heading"></select></label></div>
  <div class="settings-row" data-preference-panel="personalization" hidden><div><h3>Send voice messages right away</h3><p>Off: the transcript goes into the message box so you can edit it first.</p></div><div id="voice-send-slot"></div></div>
  <div class="settings-sheet" data-preference-panel="personalization" hidden><h2>Skills</h2><p class="muted small">Guides the model may read in your chats.</p><button class="secondary" type="button" data-view="skills">Manage skills</button></div>
  ${promptLibrary.markup()}${activity.markup()}
  <div data-preference-panel="data" hidden><h2>Data controls</h2><div class="settings-row"><div><h3>Save chat history</h3><p>Saved conversations stay on the node and are visible only to you.</p></div><div id="history-enabled-slot"></div></div><p class="notice">Turning history off applies to new chats. You can delete individual conversations from history.</p><div class="settings-row"><div><h3>Delete all chats</h3><p>Deletes your conversations only. Projects and their files are kept.</p></div><button class="danger" type="button" id="data-delete-chats">Delete all chats</button></div><div class="settings-row"><div><h3>Delete all projects</h3><p>Deletes your Work projects and their files only. Chats are kept.</p></div><button class="danger" type="button" id="data-delete-projects">Delete all projects</button></div>${historyTransfer.markup()}${knowledge.markup()}</div>
  <div data-preference-panel="account" hidden><h2>Account</h2><p id="preferences-identity">Sign in with your personal key.</p><button class="secondary" id="profile-access" data-client-only>${api.connected()?'Sign out':'Sign in'}</button>
  <div data-client-only><h3>Token limits</h3><p class="small muted">Output tokens are counted when replies complete. These limits apply to your key; change them any time.</p>
  <label for="me-maximum">Output tokens per request</label><input id="me-maximum" type="number" min="1" max="2048">
  <label for="me-daily">Daily output token budget (UTC)</label><input id="me-daily" type="number" min="1" max="100000000">
  <p class="small muted" id="me-used" role="status"></p><button class="secondary" type="button" id="me-limits-save">Save token limits</button></div>
  ${licenses.markup()}</div><p id="preferences-status" role="status"></p></section></div>`;
}
export function bind() {
  let active = true;
  const client = api.sessionClient();
  const status = message => { if (active) document.querySelector('#preferences-status').textContent = message; };
  const show = () => {
    document.querySelectorAll('[data-preference-panel]').forEach(panel => panel.hidden = panel.dataset.preferencePanel !== section);
    document.querySelectorAll('[data-preference-section]').forEach(button => button.setAttribute('aria-pressed', String(button.dataset.preferenceSection === section)));
  };
  document.querySelectorAll('[data-preference-section]').forEach(button => button.onclick = () => { section = button.dataset.preferenceSection; show(); });
  const paintTheme = themePicker.bindThemePicker();
  show();
  const observer = typeof MutationObserver === 'undefined' ? null : new MutationObserver(paintTheme);
  observer?.observe(document.documentElement, { attributes: true, attributeFilter: ['data-theme'] });
  const form = document.querySelector('#personalization-form');
  const historySlot = document.querySelector('#history-enabled-slot');
  const historyToggle = toggleSwitch({ id: 'history-enabled', ariaLabel: 'Save chat history', onChange: saveHistory });
  historySlot.replaceWith(historyToggle);
  const history = historyToggle.querySelector('input');
  const voiceSendToggle = toggleSwitch({ id: 'voice-send', ariaLabel: 'Send voice messages right away', onChange: saveVoiceSend });
  document.querySelector('#voice-send-slot').replaceWith(voiceSendToggle);
  const voiceSendInput = voiceSendToggle.querySelector('input');
  async function saveVoiceSend() {
    voiceSendInput.disabled = true;
    try { await voiceSend.save(voiceSendInput.checked); status('Voice message preference saved.'); }
    catch (error) { voiceSendInput.checked = voiceSend.current(); status(error.message); }
    finally { voiceSendInput.disabled = false; }
  }
  if (api.connected()) voiceSend.load().then(on => { if (active) voiceSendInput.checked = on; }).catch(() => {});
  const NO_VOICE_MODEL = 'No voice model is active. Install one in Models.';
  const voiceSelect = document.querySelector('#speech-voice');
  /** Lists the voices this device holds for the current kind (phone app or browser), selects the saved one or automatic. */
  async function refreshVoices() {
    const output = currentOutput(), list = await output.voiceList().catch(() => ({ voices: [] }));
    if (!voiceSelect.isConnected) return; // the settings page was left while the voices loaded
    const option = (value, label) => Object.assign(document.createElement('option'), { value, textContent: label });
    const saved = voicePreferences.preferred(output.kind), choice = chooseVoice(list.voices, saved);
    voiceSelect.replaceChildren(option(AUTOMATIC, 'Automatic (match the answer\'s language)'),
      ...list.voices.map(voice => option(voice.id, `${voice.name} (${voice.lang})`)));
    voiceSelect.value = choice.fellBack ? AUTOMATIC : saved;
    voiceSelect.closest('.settings-row').querySelector('#voice-heading').textContent = { app: 'Voice on this phone', node: 'Voice from the node', none: 'Voice' }[output.kind] ?? 'Voice in this browser';
    voiceSelect.disabled = output.kind === 'node'; // the node's voice model is chosen by the owner in Models
    const notice = voiceSelect.closest('.settings-row').querySelector('#voice-notice'), text = voicePreferences.takeFallbackNotice(output.kind, choice.fellBack)
      || (output.kind === 'app' && list.voices.length === 0 ? NO_VOICE_MODEL : '');
    notice.hidden = !text; notice.textContent = text;
  }
  voiceSelect.onchange = async () => {
    const kind = currentOutput().kind;
    if (kind === 'node' || kind === 'none') return;
    try { await voicePreferences.save(kind, voiceSelect.value); status('Voice saved.'); }
    catch (error) { status(error.message); await refreshVoicesSafely(); }
  };
  const languageSelect = document.querySelector('#speech-language');
  languageSelect.replaceChildren(...SPEECH_LANGUAGES.map(([code, label]) => Object.assign(document.createElement('option'), { value: code, textContent: label })));
  languageSelect.value = speechLanguage.current();
  languageSelect.onchange = async () => {
    try { await speechLanguage.save(languageSelect.value); status('Speech language saved.'); }
    catch (error) { status(error.message); languageSelect.value = speechLanguage.current(); }
  };
  if (api.connected()) speechLanguage.load().then(code => { if (active) languageSelect.value = code; }).catch(() => {});
  const save = async data => {
    try { await client('/api/profile', { method: 'PATCH', body: JSON.stringify(data) }); status('Preferences saved.'); }
    catch (error) { status(error.message); }
  };
  form.onsubmit = event => {
    event.preventDefault(); save({ displayName: document.querySelector('#display-name').value.trim(),
      instructions: document.querySelector('#personal-instructions').value,...Object.fromEntries(['occupation','expertise','interests','responseStyle'].map(key=>[key,document.querySelector(`#user-${key==='responseStyle'?'response-style':key}`).value])) });
  };
  async function saveHistory() {
    history.disabled = true;
    try { await client('/api/profile', { method: 'PATCH', body: JSON.stringify({ historyEnabled: history.checked }) }); status('History preference saved.'); }
    catch (error) { history.checked = !history.checked; status(error.message); }
    finally { history.disabled = false; history.dispatchEvent(new Event('history-preference')); }
  }
  const deleteAll = (buttonId, path, label, preserved, eventName) => {
    const button = document.querySelector(buttonId); if (!button) return;
    button.onclick = async () => {
      if (!await confirmAction({ title: `Delete all ${label}?`, text: `This cannot be undone. ${preserved}` })) return;
      button.disabled = true;
      try {
        const result = await client(path, { method: 'DELETE' });
        status(`Deleted ${result.count ?? 0} ${label}. ${preserved}`);
        window.dispatchEvent(new CustomEvent(eventName));
        window.dispatchEvent(new CustomEvent('nodellm:updated'));
      } catch (error) { status(error.message); }
      finally { button.disabled = false; }
    };
  };
  deleteAll('#data-delete-chats', '/api/chats', 'chats', 'Projects and their files are kept.', 'nodellm:chats-cleared');
  deleteAll('#data-delete-projects', '/api/projects', 'projects', 'Chats are kept.', 'nodellm:projects-cleared');
  const limitsSave = document.querySelector('#me-limits-save');
  if (limitsSave) {
    if (api.connected()) client('/api/session').then(session => {
      if (!active) return;
      const maximum = document.querySelector('#me-maximum'), daily = document.querySelector('#me-daily'), used = document.querySelector('#me-used');
      if (maximum && session.maximumTokens != null) maximum.value = session.maximumTokens;
      if (daily && session.dailyTokenLimit != null) daily.value = session.dailyTokenLimit;
      if (used) used.textContent = `Used today (UTC): ${session.dailyUsedTokens ?? 0} of ${session.dailyTokenLimit ?? '—'}.`;
    }).catch(error => status(error.message));
    limitsSave.onclick = async () => {
      limitsSave.disabled = true;
      try {
        const saved = await client('/api/me/limits', { method: 'PATCH', body: JSON.stringify({ maximumTokens: Number(document.querySelector('#me-maximum').value), dailyTokenLimit: Number(document.querySelector('#me-daily').value) }) });
        const used = document.querySelector('#me-used');
        if (used) used.textContent = `Used today (UTC): ${saved.dailyUsedTokens ?? 0} of ${saved.dailyTokenLimit ?? '—'}.`;
        status('Token limits saved.');
      } catch (error) { status(error.message); }
      finally { limitsSave.disabled = false; }
    };
  }
  const activityCleanup = activity.bind(client);
  const historyCleanup = historyTransfer.bind(client);
  const knowledgeCleanup = knowledge.bind(client);
  const refreshVoicesSafely = () => refreshVoices().catch(() => status('Could not list the voices on this device.'));
  refreshVoicesSafely();
  const promptCleanup = api.connected() ? promptLibrary.bind(client, status) : () => {};
  if (api.connected()) client('/api/profile').then(profile => {
    if (!active) return;
    document.querySelector('#display-name').value = profile.displayName;
    document.querySelector('#personal-instructions').value = profile.instructions;
    for(const key of ['occupation','expertise','interests','responseStyle'])document.querySelector(`#user-${key==='responseStyle'?'response-style':key}`).value=profile[key]||'';
    const name = document.querySelector('#profile-name'); if (name) name.textContent = profile.displayName;
    const avatar = document.querySelector('#profile-avatar'); if (avatar) avatar.textContent = ([...profile.displayName][0] || '').toUpperCase();
    const role = document.querySelector('#profile-role'); if (role) role.textContent = native.available() ? 'Master on this phone' : 'Client';
    history.checked = profile.historyEnabled;
    voicePreferences.load().then(refreshVoicesSafely).catch(() => {});
    document.querySelector('#preferences-identity').textContent = profile.displayName;
  }).catch(error => status(error.message));
  else status('Sign in to save your preferences.');
  return () => { active = false; observer?.disconnect(); promptCleanup(); activityCleanup(); historyCleanup(); knowledgeCleanup(); };
}
