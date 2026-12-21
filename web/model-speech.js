import {assessment} from './model-memory.js';

const mib = value => `${(value / 2 ** 20).toFixed(0)} MiB`;
const gib = value => `${(value / 2 ** 30).toFixed(2)} GiB`;

/** One line for a speech model's RAM verdict: the estimate is labelled as an estimate until the phone measures it. */
export function speechLine(memory) {
  const verdict = assessment(memory);
  const estimate = Number.isFinite(memory?.estimatedBaseBytes) ? `Estimated RAM: ${gib(memory.estimatedBaseBytes)} (estimate)` : 'Estimated RAM unknown';
  return {state: verdict.state, text: [estimate, verdict.label].join(' · ')};
}

/** Breakdown of a speech estimate (weights, decoder caches, encoder compute, runtime margin), as a list for the details disclosure. */
export function speechBreakdown(memory) {
  const list = document.createElement('dl');
  list.className = 'small speech-breakdown';
  const parts = memory?.breakdown ? [['Weights (file)', memory.breakdown.weightsBytes], ['Decoder caches (F16)', memory.breakdown.kvBytes],
    ['Encoder compute', memory.breakdown.computeBytes], ['Runtime margin', memory.breakdown.marginBytes]] : [];
  for (const [label, value] of parts) {
    const term = document.createElement('dt'), detail = document.createElement('dd');
    term.textContent = label; detail.textContent = mib(value); list.append(term, detail);
  }
  const note = document.createElement('p');
  note.className = 'muted small';
  note.textContent = 'Speech model RAM is an estimate from the file header and whisper.cpp buffer sizes. It runs beside the chat model, which stays loaded. It is not measured on the phone yet.';
  const wrapper = document.createElement('div');
  wrapper.append(list, note);
  return wrapper;
}
