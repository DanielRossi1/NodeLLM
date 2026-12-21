// The context control next to Load/Reload: one compact line ("Context 16K · All in RAM"); tapping it opens the slider with a two-line preview.
// Every number comes from /context-choice, which uses the loader's own planner; nothing here is computed from the model file.
export const mib = value => value >= 2 ** 30 ? `${(value / 2 ** 30).toFixed(2)} GiB` : `${Math.round(value / 2 ** 20)} MiB`;
const tokens = value => `${value.toLocaleString('en-US')} tokens`;
/** 2048 -> 2K, 16384 -> 16K, 131072 -> 128K, 1048576 -> 1M; halves keep one decimal (2.5K). Exact values stay in the readout. */
export const compact = value => {
  if (value >= 2 ** 20 && value % 2 ** 20 === 0) return `${value / 2 ** 20}M`;
  if (value >= 1024) return `${Number((value / 1024).toFixed(1))}K`;
  return String(value);
};
const node = (tag, text, className) => { const item = document.createElement(tag); if (text != null) item.textContent = text; if (className) item.className = className; return item; };
const PLACEMENT = { RAM: 'All in RAM', MAPPED: 'Mapped from storage — slower', STREAMED: 'Streaming — slower', IMPOSSIBLE: 'Cannot run' };
const LONG = { RAM: 'All in RAM', MAPPED: 'Fits, mapped from storage (slower)', STREAMED: 'Streaming from storage — slower', IMPOSSIBLE: 'Cannot run at this size' };
const REFRESH_MS = 3000;

/** [client] fetches the master route; the owner sets `onChange` to learn when the selection or its verdict changes. */
export function create(id, client) {
  const root = node('div', null, 'model-context'), line = node('button', null, 'model-context-line'), panel = node('div', null, 'model-context-panel');
  const title = node('label', 'Context window', 'model-context-label'), value = node('output', '', 'model-context-value'), input = node('input');
  const info = node('button', 'i', 'model-context-info'), note = node('p', '', 'small muted model-context-note');
  const ends = node('div', null, 'model-context-ends'), low = node('span'), high = node('span');
  const vision = node('p', '', 'small model-context-preview'), weights = node('p', '', 'small model-context-preview'), memory = node('p', '', 'small muted model-context-preview'), problem = node('p', '', 'small error');
  line.type = 'button'; line.setAttribute('aria-expanded', 'false'); line.disabled = true; line.textContent = 'Context …';
  info.type = 'button'; info.setAttribute('aria-label', 'About this context range'); info.setAttribute('aria-expanded', 'false'); note.hidden = true;
  input.type = 'range'; input.min = 0; input.max = 0; input.step = 1; input.disabled = true; input.setAttribute('aria-label', 'Context window');
  title.append(value); ends.append(low, high); panel.hidden = true; problem.hidden = true;
  const head = node('div', null, 'model-context-head'); head.append(title, info);
  panel.append(head, input, ends, weights, memory, vision, problem, note); root.append(line, panel); root.dataset.contextChoice = id;
  const state = { data: null, touched: false, fetchedAt: 0, context: null, failed: false };
  const row = () => state.data?.rows[Number(input.value)] ?? null;
  function show() {
    const data = state.data, current = row();
    if (!data || !current) return;
    state.context = current.context;
    value.textContent = tokens(current.context); input.setAttribute('aria-valuetext', tokens(current.context));
    line.textContent = `Context ${compact(current.context)} · ${PLACEMENT[current.placement] ?? current.placement}`; line.dataset.placement = current.placement;
    weights.textContent = current.placement === 'MAPPED' ? `${LONG.MAPPED} · weights ${mib(current.streamedWeightsBytes)} in the page cache, evicted by Android when RAM is needed`
      : `${LONG[current.placement] ?? current.placement} · weights ${mib(current.residentWeightsBytes)} in RAM, ${mib(current.streamedWeightsBytes)} streamed`;
    const kv = current.kvBytes == null ? 'KV size unknown' : `KV ${data.kvFormat} ${mib(current.kvBytes)}`;
    memory.textContent = `Estimate: ${kv} · compute buffer ${mib(current.marginBytes)} · RAM budget ${mib(current.budgetBytes)} · answer up to ${tokens(current.maximumTokens)}`;
    const v = data.vision; vision.hidden = !v;
    if (v) vision.textContent = !v.usable ? `Vision projector: ${v.reason}` : v.layoutKnown === false ? `Vision projector (+${mib(v.extraBytes)}, estimate): the KV cache of this architecture cannot be sized, so the joint fit is judged on weights only. The load attaches it only when the projector fits; otherwise the model loads text-only.` : !v.fits ? 'Vision projector: it does not fit in RAM at any window now, so the model would load text-only.' :
      current.context <= v.maxContext ? `Vision projector fits at this window (+${mib(v.extraBytes)}, estimate).` : `Vision projector: above ${tokens(v.maxContext)} the model loads text-only.`;
    problem.hidden = !(current.placement === 'IMPOSSIBLE' && current.reason); problem.textContent = current.reason ?? '';
    api.onChange?.();
  }
  /** One English line, in the control and the panel; the control stays tappable, and a repeated failure keeps the same message. */
  function fail(reason) {
    state.failed = true; line.disabled = false; line.textContent = 'Context unavailable · tap to retry';
    const message = `Could not load the context choices (${reason}). Tap Context to retry.`;
    if (problem.textContent !== message) problem.textContent = message;
    problem.hidden = false;
  }
  async function refresh(force = false) {
    if (!force && Date.now() - state.fetchedAt < REFRESH_MS) return;
    state.fetchedAt = Date.now();
    let data; try { data = await client(`/api/admin/models/${id}/context-choice`); } catch (error) { return fail(error?.message || 'unknown error'); }
    if (!data?.rows?.length) return fail('the answer had no context choices');
    state.failed = false; state.data = data; input.max = data.rows.length - 1; input.disabled = false; line.disabled = false;
    // The context in use is the natural start for a loaded model; otherwise the planner's default.
    const wanted = state.touched && state.context != null ? state.context : data.loaded && data.loadedContext && !data.savedManual ? data.loadedContext : data.default;
    input.value = Math.max(0, data.rows.findLastIndex(item => item.context <= wanted));
    low.textContent = compact(data.minimum); high.textContent = compact(data.maximum);
    const counted = data.fixedPromptEstimated ? 'estimated from the text' : "counted with this model's tokenizer";
    note.textContent = `Lowest ${tokens(data.minimum)}: ${data.minimumReason} Highest ${tokens(data.maximum)}: ${data.maximumReason} ` +
      `Fixed instructions: about ${data.fixedPromptTokens} tokens (${counted}). Numbers are estimates from the model file and current free RAM; the engine reports what it allocated after the load.`;
    show();
  }
  const toggle = (button, target) => { target.hidden = !target.hidden; button.setAttribute('aria-expanded', String(!target.hidden)); };
  line.addEventListener('click', () => state.failed ? refresh(true) : toggle(line, panel));
  info.addEventListener('click', () => toggle(info, note));
  input.addEventListener('input', () => { state.touched = true; show(); });
  const api = {
    node: root, refresh, row, onChange: null,
    /** Load body: the chosen window once the master moved the slider or already keeps a manual context; empty keeps Automatic. */
    body: () => state.data && (state.touched || state.data.savedManual) && row() ? { contextSize: row().context } : null,
    blocked: () => row()?.placement === 'IMPOSSIBLE',
  };
  return api;
}

/** What the engine reported after the load: allocations as measured, never as estimated. */
export function measured(library) {
  const memory = library.engineMemory ?? {}, load = library.weightLoad ?? {};
  if (!memory.contextSize) return null;
  const placement = !load.loadMode ? '' : load.loadMode === 'RESIDENT' ? ' · weights all in RAM' : ' · weights streamed from storage';
  const buffers = [['model buffers', memory.weightsBufferBytes], ['KV buffers', memory.kvBufferBytes]].filter(([, bytes]) => bytes > 0).map(([name, bytes]) => `${name} ${mib(bytes)}`);
  return node('p', `Measured after load: ${tokens(memory.contextSize)}${buffers.length ? ' · ' + buffers.join(' · ') : ''}${placement}.`, 'small muted model-measured');
}
