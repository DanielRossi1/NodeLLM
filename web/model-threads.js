// Master-only view of the per-model thread tuning from the node snapshot (`threadTuning`, `threadsAutomatic`).
// Every value is written with textContent; the tuner's text never reaches innerHTML.
const REASONS = {
  yielded: 'a chat or API request arrived during the test',
  'thermal:status': 'the phone was too hot (thermal status SEVERE)',
  'thermal:headroom': 'the phone was close to thermal throttling',
  'thermal:cap': 'the CPU reached the safety temperature',
  'thermal:rise': 'the CPU warmed by more than 25 °C during the test',
  'no accepted candidate': 'no candidate gave a stable result',
  budget: 'the time budget ended before every candidate was measured',
  error: 'an unexpected error stopped the test (the log has the details)',
  'low-memory': 'free memory fell below the safety margin during the test',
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
export function reasonText(stop) {
  const phases = String(stop).split(';').map(part => part.split(':'));
  if (phases.length > 1 || phases[0].length === 2 && PHASES[phases[0][0]]) {
    const named = phases.map(([phase, reason]) => ({ name: PHASES[phase] || phase, text: PHASE_REASONS[reason] || REASONS[reason] || reason }));
    // The same reason for every phase is said once: "ran out of time ... (generation and prompt)".
    if (named.every(item => item.text === named[0].text)) return `${named[0].text} (${named.map(item => item.name).join(' and ')})`;
    return named.map(item => `${item.name} ${item.text}`).join('; ');
  }
  return REASONS[stop] || stop;
}
const when = millis => new Date(millis).toLocaleDateString('en-US', { year: 'numeric', month: 'short', day: 'numeric' });

/** Sentence for the page: auto-tuned with its date, pending, skipped with a reason, measuring, or manual. */
export function describe(tuning, automatic) {
  if (automatic === false) return 'Threads: manual (the CPU threads value in this preset)';
  if (!tuning) return 'Threads: not tuned yet. The test runs when the phone is idle, after the model is ready.';
  if (tuning.state === 'measuring') return 'Threads: tuning in progress; chat and API requests take priority';
  if (tuning.state === 'tuned') return `Threads: auto-tuned — decode ${tuning.decode}, prompt ${tuning.batch} (measured ${when(tuning.measuredAtMillis)})`;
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

/** Renders the status line and, for the master, the Re-tune action; [retune] is the caller's POST. */
export function render(root, tuning, automatic, retune) {
  const stamp = JSON.stringify([tuning, automatic]);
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
    button.onclick = async () => { button.disabled = true; try { await retune(); } finally { if (button.isConnected) button.disabled = false; } };
    root.append(button);
  }
}
