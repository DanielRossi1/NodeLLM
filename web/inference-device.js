// Administration → Inference device (master only). The GPU is selectable only after an on-device self-test passed for this
// phone, driver and model; the page shows the measured CPU and GPU speeds from that run. Contract: docs/inference-device.md.
const speed = value => Number.isFinite(value) && value > 0 ? `${value.toFixed(1)} tokens/s` : '—';

export function markup() {
  return `<section data-node-panel="device" hidden aria-labelledby="device-title"><h2 id="device-title">Inference device</h2>
<p class="muted small">Where the model runs. The CPU is always available. The GPU is offered after a self-test on this phone shows it gives the same answers; it is applied when the model is loaded again.</p>
<div class="segmented" role="group" aria-label="Inference device"><button type="button" class="secondary" data-device="cpu" aria-pressed="false">CPU</button><button type="button" class="secondary" data-device="gpu" aria-pressed="false">GPU</button></div>
<p class="small" id="device-active" role="status"></p><p class="muted small" id="device-gpu"></p><p class="muted small" id="device-blocked"></p>
<div id="device-results"></div>
<div class="page-actions"><button class="primary" type="button" id="device-selftest">Run GPU self-test</button></div>
<p class="muted small">The check unloads the model, runs it briefly on the CPU and on the GPU, compares the answers and measures both speeds, then loads the model again. Speculative decoding, parallel requests and storage streaming run on the CPU only.</p>
<h3>Image generation device</h3><p class="muted small">Where SD 1.x/SDXL models run. The GPU is used only after a same-seed CPU/GPU check passes on this phone at the next image-model load.</p>
<div class="segmented" role="group" aria-label="Image generation device"><button type="button" class="secondary" data-diffusion-device="cpu" aria-pressed="true">CPU</button><button type="button" class="secondary" data-diffusion-device="gpu" aria-pressed="false">GPU</button></div>
<p class="small" id="diffusion-device-active" role="status"></p>
<h3>Speech models</h3><p class="muted small">Speech-to-text and text-to-speech run beside the chat model. Automatic keeps the speech-to-text model loaded when the RAM plan says it fits beside the chat model with the safety margin; Always never unloads it; On demand unloads it five minutes after the last use.</p>
<div class="segmented" role="group" aria-label="Keep speech models loaded"><button type="button" class="secondary" data-residency="automatic" aria-pressed="false">Automatic</button><button type="button" class="secondary" data-residency="always" aria-pressed="false">Always</button><button type="button" class="secondary" data-residency="on_demand" aria-pressed="false">On demand</button></div>
<p class="small" id="residency-active" role="status"></p>
<p class="muted small">The speech-to-text model itself is chosen in <button class="secondary" type="button" data-view="models">Models</button>.</p></section>`;
}

export function bind(send) {
  const field = id => document.getElementById(id);
  document.querySelectorAll('[data-device]').forEach(button => button.onclick = () => send('PUT', '/api/admin/inference-device', { device: button.dataset.device }, 'Saved. A loaded model reloads on the selected device.'));
  document.querySelectorAll('[data-diffusion-device]').forEach(button => button.onclick = () => send('PUT', '/api/admin/diffusion-device', { device: button.dataset.diffusionDevice }, 'Saved. A loaded image model reloads on the selected device.'));
  document.querySelectorAll('[data-residency]').forEach(button => button.onclick = () => send('PUT', '/api/admin/speech-residency', { mode: button.dataset.residency }, 'Saved. The speech model follows the new setting from its next use.'));
  field('device-selftest').onclick = () => send('POST', '/api/admin/inference-device/selftest', {}, 'GPU self-test started. The model is unloaded while it runs.');
  return function paint(state) {
    const device = state.inferenceDevice;
    const speech = state.speechModel;
    if (speech) {
      document.querySelectorAll('[data-residency]').forEach(button => button.setAttribute('aria-pressed', String(button.dataset.residency === speech.residencyMode)));
      field('residency-active').textContent = typeof speech.residencyDecision?.reason === 'string' ? `Now: ${speech.residencyDecision.reason}.` : '';
    }
    if (!device) return;
    document.querySelectorAll('[data-device]').forEach(button => {
      const gpu = button.dataset.device === 'gpu';
      button.setAttribute('aria-pressed', String(button.dataset.device.toUpperCase() === device.selected));
      button.disabled = gpu && !device.canSelectGpu && device.selected !== 'GPU';
    });
    document.querySelectorAll('[data-diffusion-device]').forEach(button => button.setAttribute('aria-pressed', String(button.dataset.diffusionDevice === (state.diffusionDevice || 'cpu'))));
    const diffusionActive = field('diffusion-device-active'); if (diffusionActive) diffusionActive.textContent = `Image device: ${(state.diffusionDevice || 'cpu').toUpperCase()}.`;
    field('device-active').textContent = state.runtimeReady ? `Running on the ${device.active} now.${device.fallbackReason ? ` ${device.fallbackReason}` : ''}` : 'No model is loaded.';
    field('device-gpu').textContent = device.gpuAvailable ? `GPU found: ${device.gpuDevice || 'OpenCL device'}${device.gpuDriver ? `, driver ${device.gpuDriver}` : ''}.` : (device.gpuReason || 'No GPU backend is available on this phone.');
    field('device-blocked').textContent = device.canSelectGpu ? '' : (device.gpuBlockedReason || '');
    field('device-selftest').disabled = !device.gpuAvailable || device.selfTestRunning;
    const results = field('device-results'); results.replaceChildren();
    const test = device.selfTest;
    if (!test) return;
    const lines = [`Self-test ${test.passed ? 'passed' : 'failed'}${test.reason ? `: ${test.reason}` : ''}.`,
      `Prompt processing: CPU ${speed(test.cpuPrefillTps)}, GPU ${speed(test.gpuPrefillTps)}.`,
      `Generation: CPU ${speed(test.cpuDecodeTps)}, GPU ${speed(test.gpuDecodeTps)}.`];
    if (test.decodeTokens) lines.push(`Agreement: ${test.agreeingTokens} of ${test.decodeTokens} greedy tokens, largest first-step logit difference ${test.maxLogitDiff.toFixed(2)}.`);
    for (const line of lines) { const paragraph = document.createElement('p'); paragraph.className = 'small'; paragraph.textContent = line; results.append(paragraph); }
  };
}
