// Device timings of one answer, shown only on the phone (master) in a details block. Counts measured by the runtime, never estimates.
import * as native from './native.js';
const labels = { prefillMs: 'Prompt processing', decodeMs: 'Answer generation', completionTokens: 'Generated tokens, answer and reasoning', reasoningTokens: 'Reasoning tokens', promptTokens: 'Prompt tokens, all model turns', reusedTokens: 'Prompt tokens reused from cache', turns: 'Model turns', majorFaults: 'Storage page faults in this answer', prefillMajorFaults: 'Storage page faults, prompt processing', decodeMajorFaults: 'Storage page faults, answer generation' };
/** Tokens per second of the decode phase, or null when the runtime did not report both counts. */
export function decodeRate(timings) {
  return Number.isFinite(timings.decodeMs) && timings.decodeMs > 0 && Number.isFinite(timings.completionTokens) && timings.completionTokens > 0
    ? timings.completionTokens * 1000 / timings.decodeMs : null;
}
export function timingDetails(root, message) {
  root.querySelector('.message-timings')?.remove();
  const timings = message.timings;
  if (!native.available() || !timings || typeof timings !== 'object') return;
  const details = document.createElement('details'); details.className = 'message-timings';
  const summary = document.createElement('summary'); summary.textContent = 'Timings (phone)';
  details.append(summary);
  for (const [key, label] of Object.entries(labels)) {
    if (!Number.isFinite(timings[key])) continue;
    const line = document.createElement('p');
    line.textContent = `${label}: ${key.endsWith('Ms') ? `${(timings[key] / 1000).toFixed(1)} s` : timings[key]}`;
    details.append(line);
  }
  const rate = decodeRate(timings);
  if (rate !== null) { const line = document.createElement('p'); line.textContent = `Decode: ${rate.toFixed(1)} tok/s`; details.append(line); }
  root.append(details);
}
