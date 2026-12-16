// Chat template for image-generation models: a compact prompt bar docked in place of the text composer,
// with the generation settings in a compact panel above it (open by default, collapsible for a full-height
// timeline). Shown only while a diffusion model is loaded; generation runs as a pollable job in the queue.
import * as generation from './image-generation.js';
import { SIZES, SAMPLERS, DEFAULTS, requestFrom, familyOf, modelKey } from './image-params.js';
import { element, backToText } from './image-back-to-text.js';
import { followImage, outcomeRecord, pendingImages } from './image-run.js';

/** chatToken() identifies the open chat. A job follows the chat it was started in: once that chat is replaced, its
 *  outcome is never written to the new one and the job is cancelled on the node. */
export function bind({ client, busy, chatToken = () => 0, record, onRunning, beginImage, replaceImage, startImage = async () => {} }) {
  const composer = document.querySelector('#composer');
  if (!composer?.parentElement || typeof composer.parentElement.insertBefore !== 'function') return { cleanup: () => {}, resume: async () => {} };
  const dock = element('section', null, 'image-dock'); dock.id = 'image-dock'; dock.hidden = true;
  const form = document.createElement('form');
  const prompt = element('textarea');
  prompt.id = 'image-prompt'; prompt.placeholder = 'Describe the image…'; prompt.rows = 2; prompt.maxLength = 1000; prompt.setAttribute('aria-label', 'Image prompt');
  const negative = element('input');
  negative.placeholder = 'Negative prompt (optional)'; negative.maxLength = 1000; negative.setAttribute('aria-label', 'Negative prompt');
  const size = element('select'); size.id = 'image-size'; size.setAttribute('aria-label', 'Image size');
  const steps = element('input'); steps.type = 'range'; steps.min = 1; steps.max = 50; steps.id = 'image-steps';
  steps.setAttribute('aria-label', 'Steps');
  const stepsOut = element('output', '', 'small');
  const cfg = element('input'); cfg.type = 'range'; cfg.min = 1; cfg.max = 20; cfg.step = 0.5; cfg.id = 'image-cfg';
  cfg.setAttribute('aria-label', 'CFG scale');
  const cfgOut = element('output', '', 'small');
  const sampler = element('select'); sampler.setAttribute('aria-label', 'Sampler');
  for (const [value, label] of SAMPLERS) { const option = element('option', label); option.value = value; sampler.append(option); }
  const seed = element('input'); seed.type = 'number'; seed.id = 'image-seed'; seed.placeholder = 'Seed (-1 = random)'; seed.setAttribute('aria-label', 'Seed');
  const dice = element('button', 'Random seed', 'secondary'); dice.type = 'button';
  const generate = element('button', 'Generate image', 'primary'); generate.type = 'submit'; generate.id = 'image-generate';
  const cancel = element('button', 'Stop', 'secondary'); cancel.type = 'button'; cancel.hidden = true;
  const vary = element('button', 'Vary', 'secondary'); vary.type = 'button'; vary.hidden = true; vary.id = 'image-vary';
  const toggle = element('button', 'Options', 'secondary'); toggle.type = 'button'; toggle.id = 'image-options';
  toggle.setAttribute('aria-expanded', 'true'); toggle.setAttribute('aria-controls', 'image-panel');
  const progress = element('progress'); progress.id = 'image-progress'; progress.max = 100; progress.value = 0;
  const status = element('p', '', 'small'); status.id = 'image-status'; status.setAttribute('role', 'status');
  const panel = element('div', null, 'image-panel'); panel.id = 'image-panel'; panel.hidden = false;
  const bar = element('div', null, 'image-bar');
  const statusRow = element('div', null, 'image-status-row');
  const sliders = element('div', null, 'image-sliders');
  const seedRow = element('div', null, 'image-seed-row'); seedRow.append(seed, dice);
  steps.oninput = () => { stepsOut.textContent = `Steps ${steps.value}`; refreshSummary(); };
  cfg.oninput = () => { cfgOut.textContent = `CFG ${Number(cfg.value).toFixed(1)}`; refreshSummary(); };
  size.onchange = () => refreshSummary(); sampler.onchange = () => refreshSummary();
  toggle.onclick = () => { panel.hidden = !panel.hidden; toggle.setAttribute('aria-expanded', String(!panel.hidden)); };
  dice.onclick = () => { seed.value = ''; seed.focus(); };
  vary.onclick = () => { if (lastImage) { seed.value = String(lastImage.seed + 1); form.requestSubmit(); } };
  cancel.onclick = async () => { if (!currentJob) return; status.textContent = 'Stopping…'; await cancelJob(currentJob); };
  const stepsGroup = element('div', null, 'image-slider-group'); stepsGroup.append(element('label', 'Steps'), steps, stepsOut);
  const cfgGroup = element('div', null, 'image-slider-group'); cfgGroup.append(element('label', 'CFG scale'), cfg, cfgOut);
  sliders.append(stepsGroup, cfgGroup);
  const selectRow = element('div', null, 'image-row'); selectRow.append(size, sampler);
  panel.append(negative, selectRow, sliders, seedRow);
  bar.append(prompt, toggle, generate);
  statusRow.append(status, cancel, vary);
  const back = backToText({ client });
  form.append(panel, bar, progress, statusRow, back.row);
  dock.append(form);
  composer.parentElement.insertBefore(dock, composer);
  composer.parentElement.insertBefore(back.notice, composer);

  let currentJob = null, lastImage = null, isRunning = false, disposed = false, appliedKey;
  const setRunning = running => { if (running === isRunning) return; isRunning = running; cancel.hidden = !running; generate.disabled = running; if (running) vary.hidden = true; onRunning?.(running); };
  const cancelJob = async job => { try { await client()(`/api/jobs/${job}`, { method: 'DELETE' }); } catch { /* the poll observes the state */ } };
  function refreshSummary() {
    if (isRunning) return;
    const model = generation.imageModel();
    if (model) status.textContent = `Image model: ${model.name || model.id} · ${size.value.replace('x', '×')} · ${steps.value} steps · CFG ${Number(cfg.value).toFixed(1)} · ${sampler.value}`;
  }
  const showProgress = result => { progress.value = Math.round((result.progress || 0) * 100); status.textContent = result.error || `Generating… ${progress.value}%`; };
  /** Follows one job into its placeholder. The outcome replaces the placeholder once, and only in the chat that owns it. */
  async function track(placeholder, job, owner) {
    const current = () => !disposed && chatToken() === owner;
    setRunning(true); currentJob = job;
    try {
      const result = await followImage(client, job, { active: current, onUpdate: showProgress });
      if (!result) { if (!disposed) { status.textContent = 'Generation stopped because the chat changed.'; await cancelJob(job); } return; }
      if (result.state === 'COMPLETED' && result.imageId) { lastImage = { id: result.imageId, seed: result.seed }; vary.hidden = false; }
      const outcome = outcomeRecord(result, record);
      if (current()) await replaceImage(placeholder, outcome);
      status.textContent = outcome.attachments ? `${result.width}×${result.height} · seed ${result.seed} · ${result.steps} steps` : outcome.text;
    } catch (error) { status.textContent = error.message || 'Lost track of the generation.'; }
    finally { currentJob = null; setRunning(false); }
  }
  form.onsubmit = async event => {
    event.preventDefault();
    const prepared = requestFrom({ prompt: prompt.value, negativePrompt: negative.value, size: size.value, steps: Number(steps.value), cfgScale: Number(cfg.value), seedText: seed.value, sampler: sampler.value });
    if (prepared.error) { status.textContent = prepared.error; return; }
    if (isRunning || busy()) { status.textContent = 'Wait for the current response to finish.'; return; }
    setRunning(true); // claimed before the first await, so a second submit cannot start another generation
    try { await startImage(); } catch (error) { setRunning(false); status.textContent = error.message; return; } // a text chat is never extended with an image
    const wanted = prepared.request, owner = chatToken();
    const placeholder = record('assistant', 'Generating image…', { complete: false, imageJob: true });
    progress.value = 0; status.textContent = 'Starting…';
    let job;
    try {
      await beginImage(wanted.prompt, placeholder); // the prompt and a pending answer are saved before the node is asked
      job = (await client()('/api/images/generate', { method: 'POST', body: JSON.stringify(wanted) })).id;
    } catch (error) {
      const message = error.message || 'Image generation could not start.';
      try { if (chatToken() === owner) await replaceImage(placeholder, record('error', message)); } finally { setRunning(false); }
      status.textContent = message;
      return;
    }
    placeholder.jobId = job;
    if (chatToken() === owner) await replaceImage(placeholder); // the job id is saved, so a reopened chat can follow the job
    void track(placeholder, job, owner); // follows in the background; track never rejects
  };
  /** A reopened chat follows the image jobs still pending in it, one at a time: a job is never followed twice. */
  async function resume(messages) {
    if (isRunning || disposed) return;
    const owner = chatToken();
    for (const placeholder of pendingImages(messages)) {
      if (chatToken() !== owner) return;
      await track(placeholder, placeholder.jobId, owner);
    }
  }

  // Defaults follow the model id and family only: a repeated or renamed snapshot keeps the user's steps, CFG, size and panel.
  const apply = model => {
    dock.hidden = !model;
    const key = modelKey(model);
    if (key === appliedKey) { refreshSummary(); return; }
    appliedKey = key; if (!model) return;
    const family = familyOf(model);
    size.replaceChildren(...SIZES[family].map(value => { const o = element('option', value.replace('x', ' × ')); o.value = value; return o; }));
    const defaults = DEFAULTS[family];
    steps.value = defaults.steps; stepsOut.textContent = `Steps ${defaults.steps}`;
    cfg.value = defaults.cfg; cfgOut.textContent = `CFG ${Number(defaults.cfg).toFixed(1)}`;
    panel.hidden = false; toggle.setAttribute('aria-expanded', 'true');
    vary.hidden = true; lastImage = null;
    refreshSummary();
  };
  const unsubscribe = generation.subscribe(apply);
  apply(generation.imageModel());
  return { resume, cleanup: () => { disposed = true; unsubscribe(); dock.remove(); back.cleanup(); back.notice.remove(); } };
}
