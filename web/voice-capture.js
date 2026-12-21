// Browser microphone for hands-free: getUserMedia with echo cancellation, an AudioWorklet (same-origin module, the page's
// CSP has no inline scripts), ScriptProcessor only when AudioWorklet is missing. Samples go to onSamples at 16 kHz mono.
import { createResampler, VOICE_RATE } from './voice-audio.js';

export const CAPTURE_WORKLET_URL = '/voice-capture-worklet.js';
export const MICROPHONE_CONSTRAINTS = Object.freeze({ audio: { echoCancellation: true, noiseSuppression: true, autoGainControl: true } });

/** The message a person sees for a failed microphone start (permission, device, secure context). */
export function microphoneError(error, secure = globalThis.isSecureContext !== false) {
  if (!secure) return 'Hands-free needs a secure connection. Open the node over HTTPS to use the microphone.';
  switch (error?.name) {
    case 'NotAllowedError':
    case 'SecurityError': return 'Microphone permission was denied. Allow the microphone for this site and try again.';
    case 'NotFoundError':
    case 'OverconstrainedError': return 'No microphone was found on this device.';
    case 'NotReadableError': return 'The microphone is used by another application.';
    default: return 'The microphone could not be opened.';
  }
}

/**
 * Starts capture. Resolves to {stop()}; stop releases every track and closes the audio context.
 * Dependencies are injectable so the start-up path can be checked without a browser.
 */
export async function startCapture({ onSamples, media = globalThis.navigator?.mediaDevices, AudioContextClass = globalThis.AudioContext, secure = globalThis.isSecureContext !== false, workletUrl = CAPTURE_WORKLET_URL } = {}) {
  if (!secure) throw new Error(microphoneError(null, false));
  if (typeof media?.getUserMedia !== 'function' || typeof AudioContextClass !== 'function') throw new Error('This browser cannot use the microphone for hands-free.');
  let stream;
  try { stream = await media.getUserMedia(MICROPHONE_CONSTRAINTS); } catch (error) { throw new Error(microphoneError(error, true)); }
  let context = null, source = null, node = null, mute = null;
  const release = () => {
    try { mute?.disconnect(); } catch { /* already disconnected */ }
    try { node?.disconnect(); } catch { /* already disconnected */ }
    try { source?.disconnect(); } catch { /* already disconnected */ }
    for (const track of stream.getTracks()) track.stop();
    context?.close?.().catch(() => {});
    node = null; source = null; context = null; mute = null;
  };
  try {
    context = new AudioContextClass();
    await context.resume?.();
    source = context.createMediaStreamSource(stream);
    const resampler = createResampler(context.sampleRate, VOICE_RATE);
    const deliver = block => { const out = resampler.push(block); if (out.length) onSamples(out); };
    if (context.audioWorklet && typeof globalThis.AudioWorkletNode === 'function') {
      await context.audioWorklet.addModule(workletUrl);
      node = new globalThis.AudioWorkletNode(context, 'voice-capture');
      node.port.onmessage = event => deliver(event.data);
      // A silent sink keeps the graph pulled in engines that only run nodes that reach the destination.
      mute = context.createGain();
      mute.gain.value = 0;
      source.connect(node);
      node.connect(mute);
      mute.connect(context.destination);
    } else {
      node = context.createScriptProcessor(4096, 1, 1);
      node.onaudioprocess = event => deliver(new Float32Array(event.inputBuffer.getChannelData(0)));
      source.connect(node);
      node.connect(context.destination); // some engines only run a processor that reaches the destination; its output is silent
    }
  } catch (error) {
    release();
    throw new Error('The microphone pipeline could not start on this browser.');
  }
  // Barge-in during the page's own voice is only safe when the browser really applies echo cancellation to this track.
  const echoCancellation = stream.getAudioTracks?.()[0]?.getSettings?.().echoCancellation === true;
  return { stop: release, echoCancellation };
}
