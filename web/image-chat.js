// Chat template for image-generation models: prompt form docked in place of the text composer.
// Shown only while a diffusion model is loaded; generation runs as a pollable job in the node queue.
import * as generation from './image-generation.js';
import { deliver } from './message-export.js';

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
  const dock = element('section', null, 'image-dock');
  dock.id = 'image-dock';
  dock.hidden = true;
  const form = document.createElement('form');
  const prompt = element('textarea');
  prompt.id = 'image-prompt'; prompt.placeholder = 'Describe the image…'; prompt.rows = 3; prompt.maxLength = 1000;
  prompt.setAttribute('aria-label', 'Image prompt');
  const negative = element('input');
  negative.id = 'image-negative'; negative.placeholder = 'Negative prompt (optional)'; negative.maxLength = 1000;
  negative.setAttribute('aria-label', 'Negative prompt');
  const size = element('select'); size.id = 'image-size'; size.setAttribute('aria-label', 'Image size');
  const steps = element('input'); steps.type = 'range'; steps.min = 1; steps.max = 50; steps.id = 'image-steps';
  steps.setAttribute('aria-label', 'Steps');
  const stepsOut = element('output', '', 'small');
  const cfg = element('input'); cfg.type = 'range'; cfg.min = 1; cfg.max = 20; cfg.step = 0.5; cfg.id = 'image-cfg';
  cfg.setAttribute('aria-label', 'CFG scale');
  const cfgOut = element('output', '', 'small');
  const sampler = element('select'); sampler.id = 'image-sampler'; sampler.setAttribute('aria-label', 'Sampler');
  for (const [value, label] of SAMPLERS) { const option = element('option', label); option.value = value; sampler.append(option); }
  const seed = element('input'); seed.type = 'number'; seed.id = 'image-seed'; seed.placeholder = 'Seed (-1 = random)';
  seed.setAttribute('aria-label', 'Seed');
  const dice = element('button', 'Random seed', 'secondary'); dice.type = 'button';
  const generate = element('button', 'Generate image', 'primary'); generate.type = 'submit'; generate.id = 'image-generate';
  const cancel = element('button', 'Stop', 'secondary'); cancel.type = 'button'; cancel.hidden = true; cancel.id = 'image-cancel';
  const progress = element('progress'); progress.id = 'image-progress'; progress.max = 100; progress.value = 0;
  const status = element('p', '', 'small'); status.id = 'image-status'; status.setAttribute('role', 'status');
  const preview = element('img'); preview.alt = 'Generated image'; preview.hidden = true; preview.id = 'image-preview';
  const save = element('button', 'Save image', 'secondary'); save.type = 'button'; save.hidden = true;
  const share = element('button', 'Share', 'secondary'); share.type = 'button'; share.hidden = true;
  const vary = element('button', 'Vary', 'secondary'); vary.type = 'button'; vary.hidden = true;
  const actions = element('div', null, 'page-actions');
  actions.append(generate, cancel, save, share, vary);
  const sliders = element('div', null, 'image-sliders');
  steps.oninput = () => { stepsOut.textContent = `Steps ${steps.value}`; };
  cfg.oninput = () => { cfgOut.textContent = `CFG ${Number(cfg.value).toFixed(1)}`; };
  sliders.append(element('label', 'Steps'), steps, stepsOut, element('label', 'CFG scale'), cfg, cfgOut);
  form.append(prompt, negative, size, sliders, sampler, seed, dice, actions, progress, status, preview);
  dock.append(form);
  composer.parentElement.insertBefore(dock, composer);

  let timer = null, currentJob = null, lastImage = null, previewUrl = null;
  const stopPolling = () => { if (timer) clearInterval(timer); timer = null; };
  const setRunning = running => { cancel.hidden = !running; generate.disabled = running; };
  const params = () => {
    const [width, height] = size.value.split('x').map(Number);
    return {
      prompt: prompt.value.trim(), negativePrompt: negative.value.trim(), width, height,
      steps: Number(steps.value), cfgScale: Number(cfg.value),
      seed: seed.value.trim() === '' ? -1 : Number(seed.value),
      sampler: sampler.value, scheduler: 'auto',
    };
  };
  const showPreview = (base64, caption) => {
    // A blob URL, not a data URI: the node pages' CSP allows img-src blob: but not data:.
    const bytes = Uint8Array.from(atob(base64), c => c.charCodeAt(0));
    if (previewUrl) URL.revokeObjectURL(previewUrl);
    previewUrl = URL.createObjectURL(new Blob([bytes], { type: 'image/png' })); preview.src = previewUrl;
    preview.hidden = false; save.hidden = share.hidden = vary.hidden = false;
    status.textContent = caption; preview.scrollIntoView?.({ block: 'nearest' });
  };
  const blobOf = () => fetch(preview.src).then(r => r.blob());
  save.onclick = async () => { try { await deliver(await blobOf(), 'generated.png', false); } catch (e) { status.textContent = e.message; } };
  share.onclick = async () => { try { await deliver(await blobOf(), 'generated.png', true); } catch (e) { status.textContent = e.message; } };
  vary.onclick = () => { if (lastImage) { seed.value = String(lastImage.seed + 1); form.requestSubmit(); } };
  dice.onclick = () => { seed.value = ''; seed.focus(); };
  cancel.onclick = async () => {
    if (!currentJob) return;
    try { await client()(`/api/jobs/${currentJob}`, { method: 'DELETE' }); } catch { /* the poll observes the state */ }
  };
  form.onsubmit = async event => {
    event.preventDefault();
    const wanted = params();
    if (!wanted.prompt) { status.textContent = 'Describe the image first.'; return; }
    if (busy()) { status.textContent = 'Wait for the current response to finish.'; return; }
    setRunning(true); progress.value = 0; status.textContent = 'Starting…'; progress.scrollIntoView?.({ block: 'nearest' });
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
          const imageId = result.imageId;
          const full = await client()(`/api/images/${imageId}`);
          lastImage = { id: imageId, seed: result.seed, base64: full.base64, bytes: result.bytes || 0 };
          showPreview(full.base64, `${result.width}×${result.height} · seed ${result.seed} · ${result.steps} steps`);
          await finish(record('assistant', '', {
            complete: true,
            attachments: [{ id: imageId, name: 'generated.png', bytes: result.bytes || 0, kind: 'image' }],
          }));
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
    status.textContent = `Image model: ${model.name || model.id}`;
  };
  const unsubscribe = generation.subscribe(apply);
  apply(generation.imageModel());
  return () => { unsubscribe(); stopPolling(); if (previewUrl) URL.revokeObjectURL(previewUrl); dock.remove(); };
}
