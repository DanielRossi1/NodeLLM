// Master-only view of the per-model thread tuning from the node snapshot (`threadTuning`, `threadsAutomatic`).
// Every value is written with textContent; the tuner's text never reaches innerHTML.
const REASONS = {
  yielded: 'a chat or API request arrived during the test',
  'thermal:status': 'the phone was too hot (thermal status SEVERE)',
  'thermal:headroom': 'the phone was close to thermal throttling',
  'thermal:cap': 'the CPU reached the safety temperature',
  'thermal:end': 'the CPU reached 80 °C at the end of a test run',
  'thermal:cooldown-timeout': 'the CPU stayed above 48 °C for 3 minutes before a candidate',
  'no accepted candidate': 'no candidate gave a stable result',
  'topology-unreadable': 'the CPU core layout could not be read',
  budget: 'the time budget ended before every candidate was measured',
  error: 'an unexpected error stopped the test (the log has the details)',
  'memory:below-required': 'free memory stayed below what the test needs for 10 minutes (low memory)',
  'low-memory': 'free memory fell below the safety margin during the test',
  'memory-pressure': 'free memory fell sharply during the test',
  'no-room-for-context': 'a model context could not be allocated for the test',
  'model-changed': 'another model was loaded during the test',
  'sanity:implausible-speed': 'a measured speed was above the physical bandwidth ceiling',
  'sanity:identical-samples': 'the timing samples were identical, a sign of a broken timer',
  'sanity:not-faster-than-default': 'no candidate was clearly faster than the current threads',
};
// The tuner records one reason per phase ("decode:budget;batch:budget"); each phase is named in plain words, never by its code.
const PHASES = { decode: 'generation', batch: 'prompt' };
const PHASE_REASONS = {
  budget: 'ran out of time before every option was measured',
  'few-candidates': 'too few options could be measured',
  skipped: 'was skipped after the other test stopped',
  'no-accepted': 'no option gave a stable result',
  'lower-without-advantage': 'a lower thread count was not clearly faster',
  complete: 'finished',
};
/** Plain English for a stop reason: a single reason, or one clause per phase when the tuner recorded phases. */
function reasonText(stop) {
  const phases = String(stop).split(';').map(part => part.split(':'));
  if (phases.length > 1 || phases[0].length === 2 && PHASES[phases[0][0]]) {
    const named = phases.map(([phase, reason]) => ({ name: PHASES[phase] || phase, text: PHASE_REASONS[reason] || REASONS[reason] || reason }));
    // The same reason for every phase is said once: "ran out of time ... (generation and prompt)".
    if (named.every(item => item.text === named[0].text)) return `${named[0].text} (${named.map(item => item.name).join(' and ')})`;
    return named.map(item => `${item.name}: ${item.text}`).join('; ');
  }
  return REASONS[stop] || stop;
}
/** Local date and 24 h time, e.g. "Dec 16, 2026, 09:45"; empty when the measurement time is missing or invalid. */
const when = millis => {
  if (!Number.isFinite(millis)) return '';
  return new Date(millis).toLocaleString('en-US', { year: 'numeric', month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' });
};

const MIB = 1024 * 1024;
/** A kept sweep names the counts in use and why it was not stored: "kept 4 threads (reason)", with the prompt count when it differs. */
function keptText(kept, stop) {
  const prompt = kept.batch !== kept.decode ? `, prompt ${kept.batch}` : '';
  return `Threads: kept ${kept.decode} threads${prompt} (${reasonText(stop)}). It runs again after the next model load, or use Re-tune threads.`;
}
/** Sentence for the page: auto-tuned with its date, waiting for free memory, pending, skipped with a reason, measuring, or manual. */
export function describe(tuning, automatic) {
  if (automatic === false) return 'Threads: manual (the CPU threads value in this preset)';
  if (!tuning) return 'Threads: not tuned yet. The test runs when the phone is idle, after the model is ready.';
  if (tuning.waiting?.reason === 'memory-wait') {
    return `Threads: auto-tune is waiting for free memory (${Math.floor(tuning.waiting.availableBytes / MIB)} MiB free, needs ${Math.floor(tuning.waiting.requiredBytes / MIB)} MiB). Chat and downloads are not affected.`;
  }
  if (tuning.waiting?.reason === 'thermal-wait') {
    const band = tuning.waiting.band ? ` (thermal band ${tuning.waiting.band})` : '';
    return `Waiting for the phone to cool down${band}. The test runs when it is cooler.`;
  }
  if (tuning.state === 'measuring') return 'Threads: tuning in progress; chat and API requests take priority';
  if (tuning.state === 'tuned') {
    const measured = when(tuning.measuredAtMillis);
    return `Threads: auto-tuned — decode ${tuning.decode}, prompt ${tuning.batch}${measured ? ` (measured ${measured})` : ''}`;
  }
  if (tuning.stopReason && tuning.kept) return keptText(tuning.kept, tuning.stopReason);
  if (tuning.stopReason) return `Threads: not tuned yet. The last test stopped: ${reasonText(tuning.stopReason)}. It runs again after the next model load, or use Re-tune threads.`;
  return 'Threads: not tuned yet. The test runs when the phone is idle, after the model is ready.';
}

/** Evidence as "decode: 1→6.4, 2→8.0, 4→8.7 tok/s"; rejected candidates show their reason. Empty when no sweep has run. */
export function evidenceLine(tuning) {
  const rows = tuning?.evidence ?? tuning?.lastAttempt ?? [];
  const phases = [['decode', 'decode'], ['batch', 'prompt']].map(([phase, label]) => {
    const parts = rows.filter(row => row.phase === phase).map(row => (row.accepted
      ? `${row.threads}→${Number(row.median).toFixed(1)}`
      : `${row.threads}→rejected (${row.reason})`));
    return parts.length ? `${label}: ${parts.join(', ')} tok/s` : '';
  });
  return phases.filter(Boolean).join('; ');
}

/** Why Re-tune is unavailable while the GPU runs the model: CPU thread counts do not affect GPU inference. */
export const GPU_RETUNE_REASON = 'Thread tuning measures CPU inference. The model is loaded on the GPU, so CPU threads do not change its speed. Switch the inference device to CPU in Administration to tune threads.';

/** Renders the status line and, for the master, the Re-tune action; [retune] is the caller's POST.
 *  [loadedDevice] is the device the loaded model runs on ("CPU" or "GPU"); the button is disabled with the reason on GPU. */
export function render(root, tuning, automatic, retune, loadedDevice) {
  const stamp = JSON.stringify([tuning, automatic, loadedDevice]);
  if (root.dataset.stamp === stamp) return;
  root.dataset.stamp = stamp;
  root.replaceChildren();
  const text = document.createElement('p');
  text.className = 'muted small';
  text.textContent = describe(tuning, automatic);
  root.append(text);
  const evidence = automatic === false ? '' : evidenceLine(tuning);
  if (evidence) {
    const details = document.createElement('p');
    details.className = 'muted small';
    details.textContent = `Evidence (${evidence})`;
    details.title = evidence;
    root.append(details);
  }
  if (retune && automatic !== false && tuning?.state !== 'measuring') {
    const button = document.createElement('button');
    button.type = 'button';
    button.className = 'secondary';
    button.textContent = 'Re-tune threads';
    if (String(loadedDevice).toUpperCase() === 'GPU') { button.disabled = true; button.title = GPU_RETUNE_REASON; button.setAttribute('aria-description', GPU_RETUNE_REASON); }
    button.onclick = async () => { if (button.disabled) return; button.disabled = true; try { await retune(); } finally { if (button.isConnected) button.disabled = String(loadedDevice).toUpperCase() === 'GPU'; } };
    root.append(button);
  }
}
