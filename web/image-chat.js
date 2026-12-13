// Chat template for image-generation models: a compact prompt bar docked in place of the text composer,
// with the generation settings in a compact panel above it (open by default, collapsible for a full-height
// timeline). Shown only while a diffusion model is loaded; generation runs as a pollable job in the queue.
import * as generation from './image-generation.js';

const SIZES = {
  sd1: ['512x512', '512x768', '768x512', '768x768'],
  sdxl: ['1024x1024', '1024x768', '768x1024', '512x512'],
};
const SAMPLERS = [['euler_a', 'Euler a'], ['euler', 'Euler'], ['heun', 'Heun'], ['dpm++2m', 'DPM++ 2M'], ['dpm++2s_a', 'DPM++ 2S a'], ['lcm', 'LCM']];
const DEFAULTS = { sd1: { steps: 20, cfg: 7 }, sdxl: { steps: 25, cfg: 5 } };

function element(tag, text, className) {
  const node = document.createElement(tag);
  if (text != null) node.textContent = text;
  if (className) node.className = className;
  return node;
}

export function bind({ client, busy, appendExchange, appendError, record }) {
  const composer = document.querySelector('#composer');
  if (!composer?.parentElement || typeof composer.parentElement.insertBefore !== 'function') return () => {};
  const dock = element('section', null, 'image-dock'); dock.id = 'image-dock'; dock.hidden = true;
  const form = document.createElement('form');
  const prompt = element('textarea');
  prompt.id = 'image-prompt'; prompt.placeholder = 'Describe the image…'; prompt.rows = 2; prompt.maxLength = 1000; prompt.setAttribute('aria-label', 'Image prompt');
  const negative = element('input');
  negative.id = 'image-negative'; negative.placeholder = 'Negative prompt (optional)'; negative.maxLength = 1000; negative.setAttribute('aria-label', 'Negative prompt');
  const size = element('select'); size.id = 'image-size'; size.setAttribute('aria-label', 'Image size');
  const steps = element('input'); steps.type = 'range'; steps.min = 1; steps.max = 50; steps.id = 'image-steps';
  steps.setAttribute('aria-label', 'Steps');
  const stepsOut = element('output', '', 'small');
  const cfg = element('input'); cfg.type = 'range'; cfg.min = 1; cfg.max = 20; cfg.step = 0.5; cfg.id = 'image-cfg';
  cfg.setAttribute('aria-label', 'CFG scale');
  const cfgOut = element('output', '', 'small');
  const sampler = element('select'); sampler.id = 'image-sampler'; sampler.setAttribute('aria-label', 'Sampler');
  for (const [value, label] of SAMPLERS) { const option = element('option', label); option.value = value; sampler.append(option); }
  const seed = element('input'); seed.type = 'number'; seed.id = 'image-seed'; seed.placeholder = 'Seed (-1 = random)'; seed.setAttribute('aria-label', 'Seed');
  const dice = element('button', 'Random seed', 'secondary'); dice.type = 'button';
  const generate = element('button', 'Generate image', 'primary'); generate.type = 'submit'; generate.id = 'image-generate';
  const cancel = element('button', 'Stop', 'secondary'); cancel.type = 'button'; cancel.hidden = true; cancel.id = 'image-cancel';
  const vary = element('button', 'Vary', 'secondary'); vary.type = 'button'; vary.hidden = true; vary.id = 'image-vary';
  const toggle = element('button', 'Options', 'secondary'); toggle.type = 'button'; toggle.id = 'image-options';
  toggle.setAttribute('aria-expanded', 'true'); toggle.setAttribute('aria-controls', 'image-panel');
  const progress = element('progress'); progress.id = 'image-progress'; progress.max = 100; progress.value = 0;
  const status = element('p', '', 'small'); status.id = 'image-status'; status.setAttribute('role', 'status');
  const panel = element('div', null, 'image-panel'); panel.id = 'image-panel'; panel.hidden = false;
  const bar = element('div', null, 'image-bar');
  const statusRow = element('div', null, 'image-status-row');
  const sliders = element('div', null, 'image-sliders');
  const seedRow = element('div', null, 'image-seed-row');
  steps.oninput = () => { stepsOut.textContent = `Steps ${steps.value}`; refreshSummary(); };
  cfg.oninput = () => { cfgOut.textContent = `CFG ${Number(cfg.value).toFixed(1)}`; refreshSummary(); };
  size.onchange = () => refreshSummary(); sampler.onchange = () => refreshSummary();
  toggle.onclick = () => { panel.hidden = !panel.hidden; toggle.setAttribute('aria-expanded', String(!panel.hidden)); };
  dice.onclick = () => { seed.value = ''; seed.focus(); };
  vary.onclick = () => { if (lastImage) { seed.value = String(lastImage.seed + 1); form.requestSubmit(); } };
  cancel.onclick = async () => {
    if (!currentJob) return;
    try { await client()(`/api/jobs/${currentJob}`, { method: 'DELETE' }); } catch { /* the poll observes the state */ }
  };
  seedRow.append(seed, dice);
  const stepsGroup = element('div', null, 'image-slider-group'); stepsGroup.append(element('label', 'Steps'), steps, stepsOut);
  const cfgGroup = element('div', null, 'image-slider-group'); cfgGroup.append(element('label', 'CFG scale'), cfg, cfgOut);
  sliders.append(stepsGroup, cfgGroup);
  const selectRow = element('div', null, 'image-row'); selectRow.append(size, sampler);
  panel.append(negative, selectRow, sliders, seedRow);
  bar.append(prompt, toggle, generate);
  statusRow.append(status, cancel, vary);
  form.append(panel, bar, progress, statusRow);
  dock.append(form);
  composer.parentElement.insertBefore(dock, composer);

  let timer = null, currentJob = null, lastImage = null, isRunning = false;
  const stopPolling = () => { if (timer) clearInterval(timer); timer = null; };
  const setRunning = running => { isRunning = running; cancel.hidden = !running; generate.disabled = running; };
  function refreshSummary() {
    if (isRunning) return;
    const model = generation.imageModel();
    if (model) status.textContent = `Image model: ${model.name || model.id} · ${size.value.replace('x', '×')} · ${steps.value} steps · CFG ${Number(cfg.value).toFixed(1)} · ${sampler.value}`;
  }
  const params = () => {
    const [width, height] = size.value.split('x').map(Number);
    return {
      prompt: prompt.value.trim(), negativePrompt: negative.value.trim(), width, height,
      steps: Number(steps.value), cfgScale: Number(cfg.value),
      seed: seed.value.trim() === '' ? -1 : Number(seed.value),
      sampler: sampler.value, scheduler: 'auto',
    };
  };
  form.onsubmit = async event => {
    event.preventDefault();
    const wanted = params();
    if (!wanted.prompt) { status.textContent = 'Describe the image first.'; return; }
    if (busy()) { status.textContent = 'Wait for the current response to finish.'; return; }
    setRunning(true); progress.value = 0; status.textContent = 'Starting…';
    let job;
    try {
      const reply = await client()('/api/images/generate', { method: 'POST', body: JSON.stringify(wanted) });
      job = reply.id; currentJob = job;
    } catch (e) {
      setRunning(false);
      await appendError(wanted.prompt, e.message || 'Image generation could not start.');
      status.textContent = e.message || 'Image generation could not start.';
      return;
    }
    const finish = async (assistant) => {
      stopPolling(); currentJob = null; setRunning(false);
      await appendExchange(wanted.prompt, assistant);
    };
    timer = setInterval(async () => {
      try {
        const result = await client()(`/api/jobs/${job}`);
        progress.value = Math.round((result.progress || 0) * 100);
        status.textContent = result.error || `Generating… ${Math.round((result.progress || 0) * 100)}%`;
        if (result.state === 'COMPLETED') {
          lastImage = { id: result.imageId, seed: result.seed };
          vary.hidden = false;
          await finish(record('assistant', '', {
            complete: true,
            attachments: [{ id: result.imageId, name: 'generated.png', bytes: result.bytes || 0, kind: 'image' }],
          }));
          status.textContent = `${result.width}×${result.height} · seed ${result.seed} · ${result.steps} steps`;
        } else if (['FAILED', 'INTERRUPTED', 'CANCELLED'].includes(result.state)) {
          await finish(record('error', result.error || 'Image generation was stopped.'));
          status.textContent = result.error || 'Image generation was stopped.';
        }
      } catch (e) {
        stopPolling(); currentJob = null; setRunning(false);
        status.textContent = e.message || 'Lost track of the generation.';
      }
    }, 1200);
  };

  const apply = model => {
    dock.hidden = !model;
    if (!model) return;
    const family = model.family === 'sdxl' ? 'sdxl' : 'sd1';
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
  return () => { unsubscribe(); stopPolling(); dock.remove(); };
}
