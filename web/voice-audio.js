// Hands-free audio helpers (pure, no DOM): streaming resampler to 16 kHz mono and WAV (PCM16) encoding.
// The utterance is the only audio that leaves the browser; it is sent as a WAV file, which the node accepts.

export const VOICE_RATE = 16000;

// Anti-alias low-pass of the downsampler: a Kaiser-windowed sinc FIR evaluated polyphase, like gateway PcmDownsampler (Kotlin) with a shorter filter:
// the passband ends at 45 % of the output rate, the stopband starts at 55 %, where the window gives at least 60 dB, so a 12 kHz tone captured at 48 kHz does
// not fold into the 16 kHz speech band. Its delay is half the filter (a few output samples); the stream starts by repeating its first sample.
const PASS_EDGE = 0.45, STOP_EDGE = 0.55, STOPBAND_DB = 60, MAX_PHASES = 1024;

const gcd = (a, b) => (b === 0 ? a : gcd(b, a % b));
function besselI0(x) {
  let sum = 1, term = 1;
  for (let k = 1; term > 1e-12 * sum; k++) { const half = x / (2 * k); term *= half * half; sum += term; }
  return sum;
}

/** One polyphase row: the low-pass impulse response (cutoff in cycles per input sample) at sub-sample fraction, at unit DC gain. */
function designRow(fraction, halfTaps, cutoff) {
  const beta = 0.1102 * (STOPBAND_DB - 8.7), normaliser = besselI0(beta);
  const row = new Float64Array(2 * halfTaps);
  let total = 0;
  for (let j = 0; j < row.length; j++) {
    const t = halfTaps - 1 - j + fraction, ratio = t / halfTaps;
    const window = Math.abs(ratio) >= 1 ? 0 : besselI0(beta * Math.sqrt(1 - ratio * ratio)) / normaliser;
    const argument = 2 * cutoff * t;
    row[j] = 2 * cutoff * (Math.abs(argument) < 1e-12 ? 1 : Math.sin(Math.PI * argument) / (Math.PI * argument)) * window;
    total += row[j];
  }
  return row.map(value => value / total);
}

/** Streaming resampler: push(chunk at inputRate) returns the samples at outputRate that are ready. Downsampling is low-passed; upsampling is linear. */
export function createResampler(inputRate, outputRate = VOICE_RATE) {
  if (!(inputRate > 0) || !(outputRate > 0)) throw new RangeError('Sample rates must be positive.');
  if (inputRate === outputRate) return { push: chunk => Float32Array.from(chunk) };
  if (outputRate > inputRate) return linearResampler(inputRate, outputRate);
  const divisor = gcd(inputRate, outputRate);
  let phases = outputRate / divisor, step = inputRate / divisor;
  if (phases > MAX_PHASES) { phases = MAX_PHASES; step = Math.round(inputRate * MAX_PHASES / outputRate); }
  const transition = (STOP_EDGE - PASS_EDGE) * outputRate / inputRate;
  const halfTaps = Math.floor((Math.max(8, Math.ceil((STOPBAND_DB - 7.95) / (2.285 * 2 * Math.PI * transition))) + 1) / 2);
  const rows = Array.from({ length: phases }, (_, phase) => designRow(phase / phases, halfTaps, 0.5 * outputRate / inputRate));
  const taps = 2 * halfTaps;
  let history = new Float32Array(0), base = 0, started = false, position = 0; // position: input time of the next output sample, in 1/phases input samples
  return {
    push(chunk) {
      if (!chunk.length) return new Float32Array(0);
      if (!started) { started = true; base = -halfTaps; history = new Float32Array(halfTaps).fill(chunk[0]); }
      history = concatenate(history, chunk);
      const last = base + history.length - 1, output = [];
      for (;;) {
        const whole = Math.floor(position / phases);
        if (whole + halfTaps > last) break;
        const row = rows[position % phases], first = whole - halfTaps + 1 - base;
        let sum = 0;
        for (let j = 0; j < taps; j++) sum += row[j] * history[first + j];
        output.push(sum);
        position += step;
      }
      const drop = Math.floor(position / phases) - halfTaps + 1 - base;
      if (drop > 0) { history = history.slice(drop); base += drop; }
      return Float32Array.from(output);
    },
  };
}

function linearResampler(inputRate, outputRate) {
  const step = inputRate / outputRate;
  let position = 0, carry = new Float32Array(0);
  return {
    push(chunk) {
      const input = concatenate(carry, chunk);
      const output = [];
      while (position + 1 < input.length) {
        const index = Math.floor(position), fraction = position - index;
        output.push(input[index] * (1 - fraction) + input[index + 1] * fraction);
        position += step;
      }
      const drop = Math.min(Math.floor(position), input.length); // never past the end: the next block starts right after this one
      carry = input.slice(drop);
      position -= drop;
      return Float32Array.from(output);
    },
  };
}

function concatenate(first, second) {
  if (!first.length) return second;
  const joined = new Float32Array(first.length + second.length);
  joined.set(first, 0);
  joined.set(second, first.length);
  return joined;
}

/** Joins sample blocks into one array (an utterance is immutable once cut). */
export function joinSamples(blocks) {
  const total = blocks.reduce((sum, block) => sum + block.length, 0);
  const joined = new Float32Array(total);
  let offset = 0;
  for (const block of blocks) { joined.set(block, offset); offset += block.length; }
  return joined;
}

/** Root-mean-square level of a block, 0 to 1 for full-scale input. */
export function rms(samples) {
  if (!samples.length) return 0;
  let sum = 0;
  for (let index = 0; index < samples.length; index++) sum += samples[index] * samples[index];
  return Math.sqrt(sum / samples.length);
}

/** Mono PCM16 WAV bytes (RIFF, 44-byte header) for float samples in [-1, 1]. */
export function encodeWav(samples, sampleRate = VOICE_RATE) {
  const dataBytes = samples.length * 2;
  const bytes = new Uint8Array(44 + dataBytes);
  const view = new DataView(bytes.buffer);
  const text = (offset, value) => { for (let index = 0; index < value.length; index++) bytes[offset + index] = value.charCodeAt(index); };
  text(0, 'RIFF'); view.setUint32(4, 36 + dataBytes, true); text(8, 'WAVE');
  text(12, 'fmt '); view.setUint32(16, 16, true); view.setUint16(20, 1, true); view.setUint16(22, 1, true);
  view.setUint32(24, sampleRate, true); view.setUint32(28, sampleRate * 2, true); view.setUint16(32, 2, true); view.setUint16(34, 16, true);
  text(36, 'data'); view.setUint32(40, dataBytes, true);
  for (let index = 0; index < samples.length; index++) {
    const clamped = Math.max(-1, Math.min(1, samples[index]));
    view.setInt16(44 + index * 2, clamped < 0 ? Math.round(clamped * 32768) : Math.round(clamped * 32767), true);
  }
  return bytes;
}
