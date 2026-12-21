import { bytes, element } from './model-library.js';
import { mib as memorySize } from './model-context.js';
import { confirmAction } from './confirm-dialog.js';

/** Text-to-speech voice packages on the Models page: bundled catalog, license gate, download card and the voice selection. Master only. */
export const SPEED_MIN = 0.8, SPEED_MAX = 1.3, SPEED_STEP = 0.05;
const BASE = '/api/admin/models/tts';
const ACTIVE_DOWNLOAD = ['DOWNLOADING', 'VERIFYING', 'PAUSING', 'PAUSED', 'CANCELLING', 'FAILED'];
const labels = { DOWNLOADING: 'Downloading voice model', VERIFYING: 'Verifying files', PAUSING: 'Pausing download',
  PAUSED: 'Download paused', CANCELLING: 'Cancelling download', FAILED: 'Download failed' };
// Per package: what the master typed or ticked survives the re-renders caused by polling.
const ui = new Map();
const state = id => { if (!ui.has(id)) ui.set(id, { accepted: false, licenseOpen: true, voice: null, speed: null, quality: null }); return ui.get(id); };
const QUALITIES = [['fast', 'Fast'], ['standard', 'Standard'], ['high', 'High quality']];

/** Human readable language name; the code itself when the platform does not know it. */
export function languageName(code) {
  try { return new Intl.DisplayNames(['en'], { type: 'language' }).of(code) || code; } catch { return code; }
}

/** Language names with Italian first, then alphabetical. */
export function languageList(codes) {
  const names = [...new Set(codes ?? [])].map(code => ({ code, name: languageName(code) }));
  names.sort((a, b) => (a.code === 'it' ? -1 : b.code === 'it' ? 1 : a.name.localeCompare(b.name)));
  return names.map(entry => entry.name);
}

/** Percent and byte text of a download record, or null while the total is unknown. */
export function progressText(download) {
  const total = Number(download?.total), received = Math.max(0, Number(download?.received) || 0);
  if (!(total > 0)) return { percent: null, value: received, total: null, text: `${bytes(received)} downloaded` };
  const value = Math.min(received, total), percent = Math.floor(value / total * 100);
  return { percent, value, total, text: `${percent}% · ${bytes(value)} of ${bytes(total)}` };
}

/** The structure of the voice section as a string: everything except the changing byte counters, so a progress tick does not rebuild it. */
export function structureStamp(tts) {
  if (!tts) return '';
  const { download, ...rest } = tts;
  const { received, total, ...stable } = download ?? {};
  return JSON.stringify([rest, stable, download?.total > 0]);
}

/** Patches the byte counters of the visible download card in place (no rebuild, so focus and drags survive). */
export function updateProgress(root, download) {
  const bar = root.querySelector?.('.tts-progress progress'), text = root.querySelector?.('.tts-progress-text');
  if (!bar || !text || !download) return;
  const view = progressText(download);
  if (view.total && download.state !== 'VERIFYING') { bar.max = view.total; bar.value = view.value; }
  bar.setAttribute('aria-valuetext', download.state === 'VERIFYING' ? 'Checking the downloaded files' : view.percent == null ? 'Download size unavailable' : `${view.percent}% downloaded`);
  text.textContent = view.text;
}

/** One line for the section header from the engine status. */
export function statusLine(status) {
  if (!status) return { kind: 'muted', text: '' };
  if (status.available) return { kind: 'muted', text: `Voice output is ready${status.model ? ` with ${status.model}` : ''}.` };
  if (status.code === 'ENGINE_UNAVAILABLE') return { kind: 'error', text: `The voice engine is unavailable${status.reason ? `: ${status.reason}` : '.'}` };
  if (status.code === 'STARTING') return { kind: 'muted', text: 'The voice engine is starting…' };
  return { kind: 'muted', text: 'No voice model is in use. Install a package and choose Use for voice.' };
}

/** The RAM line of a voice package: what it takes while speaking, labelled measured or estimate, and the idle unload. Null without a figure. */
export function memoryLine(memory, idleUnloadSeconds) {
  if (!(Number.isFinite(memory?.bytes) && memory.bytes > 0)) return null;
  const idle = Number.isFinite(idleUnloadSeconds) && idleUnloadSeconds > 0 ? `; unloaded after ${Math.round(idleUnloadSeconds / 60)} min idle` : '';
  return `Uses about ${memorySize(memory.bytes)} while speaking (${memory.basis === 'measured' ? 'measured' : 'estimate'})${idle}`;
}

/** Renders the section into [root]. ctx: send(path, body, method, {rethrow}), working, confirm (defaults to the app dialog). */
export function render(root, tts, { send, working = false, confirm = confirmAction }) {
  root.replaceChildren();
  root.setAttribute('aria-label', 'Text to speech voice models');
  const packages = tts?.packages ?? [];
  const heading = element('h3', 'Text to speech');
  const intro = element('p', 'Offline voices that read answers aloud. They run on the phone beside the chat model.', 'small muted');
  const line = statusLine(tts?.status), statusNode = element('p', line.text, `small ${line.kind} tts-status`);
  statusNode.setAttribute('role', line.kind === 'error' ? 'alert' : 'status'); statusNode.dataset.ttsStatus = tts?.status?.code ?? (tts?.status?.available ? 'READY' : '');
  root.append(heading, intro, statusNode);
  if (!packages.length) root.append(element('p', 'No voice packages are available.', 'muted'));
  const download = tts?.download ?? {}, busy = ACTIVE_DOWNLOAD.includes(download.state);
  for (const pkg of packages) root.append(card(pkg, tts, { send, working, confirm, busy: busy && download.package !== pkg.id, download }));
}

function card(pkg, tts, { send, working, confirm, busy, download }) {
  const ours = download.package === pkg.id && ACTIVE_DOWNLOAD.includes(download.state);
  const installed = pkg.installed, selected = !!installed && tts.active?.id === installed.id;
  const section = element('section', null, 'model-library-row tts-package'); section.dataset.ttsPackage = pkg.id;
  if (selected) section.dataset.ttsActive = 'true';
  const memory = memoryLine(pkg.memory, tts.idleUnloadSeconds);
  const head = element('div', null, 'tts-head');
  head.append(element('span', pkg.name, 'model-name'));
  if (selected) head.append(element('span', 'In use for voice', 'model-loaded'));
  const family = pkg.family ? `${pkg.family[0].toUpperCase()}${pkg.family.slice(1)} family` : null;
  section.append(head, element('p', [bytes(pkg.bytes), family, installed ? 'Installed' : 'Not installed'].filter(Boolean).join(' · '), 'model-meta small muted'),
    element('p', `Languages: ${languageList(pkg.languages).join(', ')}`, 'small muted'),
    element('p', `Voices: ${(pkg.voices ?? []).map(voice => voice.name).join(', ') || 'none listed'}`, 'small muted'));
  if (memory) { const line = element('p', memory, 'small muted tts-memory'); line.dataset.ttsMemory = pkg.memory.basis; section.append(line); }
  const failure = element('p', null, 'error small'); failure.setAttribute('role', 'alert');
  const guard = async action => { failure.textContent = ''; try { return await action(); } catch (error) { failure.textContent = error?.message || 'The request failed.'; return null; } };
  if (ours) section.append(progress(download, send, guard));
  else if (installed) section.append(installedControls(pkg, installed, selected, tts, { send, working, confirm, guard }));
  else section.append(license(pkg, { send, working, busy, guard }));
  section.append(failure);
  return section;
}

function license(pkg, { send, working, busy, guard }) {
  const mine = state(pkg.id), box = element('div', null, 'tts-license');
  const details = element('details', null, 'model-disclosure'); details.open = mine.licenseOpen;
  details.ontoggle = () => { mine.licenseOpen = details.open; };
  details.append(element('summary', `License: ${pkg.license?.name ?? 'not stated'}`), element('p', pkg.license?.notice ?? 'The license text is not available.', 'small tts-notice'));
  const note = element('p', pkg.syntheticNotice, 'small muted tts-synthetic');
  const row = element('label', null, 'tts-accept'), check = element('input'); check.type = 'checkbox'; check.checked = mine.accepted;
  check.setAttribute('aria-label', 'Accept the license and use restrictions');
  row.append(check, element('span', 'I have read and accept the license and use restrictions'));
  const button = element('button', 'Download', 'primary tts-download'); button.type = 'button';
  const sync = () => { button.disabled = !check.checked || working || busy; };
  check.onchange = () => { mine.accepted = check.checked; sync(); };
  button.onclick = async () => { if (!check.checked) return; button.disabled = true;
    await guard(() => send(`${BASE}/download`, { package: pkg.id, acceptLicense: true }, 'POST', { rethrow: true })); sync(); };
  sync();
  box.append(details, note, row, button);
  if (busy) box.append(element('p', 'Another voice download is in progress.', 'small muted'));
  return box;
}

function progress(download, send, guard) {
  const box = element('div', null, 'download-progress tts-progress'); box.setAttribute('aria-label', 'Voice model download');
  const view = progressText(download), bar = element('progress'); bar.setAttribute('aria-label', 'Voice model download progress');
  if (view.total && download.state !== 'VERIFYING') { bar.max = view.total; bar.value = view.value; } else bar.removeAttribute('value');
  bar.setAttribute('aria-valuetext', download.state === 'VERIFYING' ? 'Checking the downloaded files' : view.percent == null ? 'Download size unavailable' : `${view.percent}% downloaded`);
  const status = element('p', download.state === 'VERIFYING' ? 'Download received. Checking the files before installing…' :
    download.state === 'PAUSED' ? (download.notice || 'Your partial files are kept. Resume when you are ready.') : download.notice || '', 'small muted'); status.setAttribute('role', 'status');
  const error = element('p', download.error, 'error small'); error.setAttribute('role', 'alert');
  const actions = element('div', null, 'page-actions');
  for (const [label, operation, shown] of [['Pause', 'pause', download.state === 'DOWNLOADING'], ['Resume', 'resume', ['PAUSED', 'FAILED'].includes(download.state)],
    ['Cancel', 'cancel', download.state !== 'CANCELLING']]) {
    if (!shown) continue;
    const button = element('button', label, 'secondary'); button.type = 'button'; button.dataset.ttsOperation = operation;
    button.onclick = async () => { button.disabled = true; await guard(() => send(`${BASE}/download/${operation}`, {}, 'POST', { rethrow: true })); button.disabled = false; };
    actions.append(button);
  }
  box.append(element('h4', labels[download.state] ?? 'Download status'), element('p', download.file ?? '', 'small'), bar, element('p', view.text, 'small tts-progress-text'), status, error, actions);
  return box;
}

function installedControls(pkg, installed, selected, tts, { send, working, confirm, guard }) {
  const mine = state(pkg.id), box = element('div', null, 'tts-controls');
  const voice = selected ? tts.active.voice : mine.voice ?? pkg.defaultVoice ?? pkg.voices?.[0]?.id ?? 0;
  const speed = selected ? tts.active.speed : mine.speed ?? 1;
  const choose = element('select'); choose.id = `tts-voice-${pkg.id}`; choose.setAttribute('aria-label', `Voice for ${pkg.name}`);
  for (const entry of pkg.voices ?? []) { const option = element('option', entry.name); option.value = String(entry.id); choose.append(option); }
  choose.value = String(voice);
  const slider = element('input'); slider.type = 'range'; slider.min = String(SPEED_MIN); slider.max = String(SPEED_MAX); slider.step = String(SPEED_STEP);
  slider.value = String(speed); slider.id = `tts-speed-${pkg.id}`; slider.setAttribute('aria-label', `Speaking speed for ${pkg.name}`);
  const quality = element('select'); quality.id = `tts-quality-${pkg.id}`; quality.setAttribute('aria-label', `Voice quality for ${pkg.name}`);
  for (const [value, label] of QUALITIES) { const option = element('option', label); option.value = value; quality.append(option); }
  quality.value = selected ? tts.active.quality ?? 'standard' : mine.quality ?? 'standard';
  const shown = element('span', `${Number(speed).toFixed(2)}×`, 'tts-speed-value');
  const selection = () => ({ id: installed.id, voice: Number(choose.value), speed: Number(Number(slider.value).toFixed(2)), quality: quality.value });
  const put = body => guard(async () => { const reply = await send(BASE, body, 'PUT', { rethrow: true }); window.dispatchEvent?.(new CustomEvent('nodellm:updated')); return reply; });
  const edit = () => { const body = selection(); mine.voice = body.voice; mine.speed = body.speed; mine.quality = body.quality; shown.textContent = `${body.speed.toFixed(2)}×`; return body; };
  choose.onchange = () => { const body = edit(); if (selected) put(body); };
  quality.onchange = () => { const body = edit(); if (selected) put(body); };
  slider.oninput = () => { edit(); };
  slider.onchange = () => { const body = edit(); if (selected) put(body); };
  const voiceLabel = element('label', 'Voice', 'tts-field'), speedLabel = element('label', 'Speed', 'tts-field'), qualityLabel = element('label', 'Quality', 'tts-field');
  voiceLabel.setAttribute('for', choose.id); speedLabel.setAttribute('for', slider.id); qualityLabel.setAttribute('for', quality.id);
  const toggle = element('button', selected ? 'Stop using for voice' : 'Use for voice', 'primary'); toggle.type = 'button'; toggle.disabled = working;
  toggle.onclick = async () => { toggle.disabled = true; await put(selected ? { id: null, voice: Number(choose.value), speed: selection().speed, quality: quality.value } : selection()); toggle.disabled = working; };
  const remove = element('button', 'Remove', 'danger'); remove.type = 'button'; remove.disabled = working;
  remove.onclick = async () => { if (!await confirm({ title: 'Remove this voice model?', text: `Remove ${pkg.name} from the phone? You can download it again later.` })) return;
    remove.disabled = true; await guard(() => send(`${BASE}/${installed.id}`, {}, 'DELETE', { rethrow: true })); remove.disabled = working; };
  const actions = element('div', null, 'page-actions'); actions.append(toggle, remove);
  box.append(voiceLabel, choose, speedLabel, slider, shown, qualityLabel, quality, actions);
  return box;
}
