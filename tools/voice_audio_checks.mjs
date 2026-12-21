// Hands-free audio and VAD: resampler, WAV encoder and the segmenter on synthetic signals (tone bursts, silence, noise).
import assert from 'node:assert/strict';
import { createResampler, encodeWav, rms, VOICE_RATE } from '../web/voice-audio.js';
import { createVoiceActivityDetector, VAD_PARAMETERS } from '../web/voice-vad.js';

const RATE = VOICE_RATE;
const tone = (milliseconds, amplitude = 0.3, frequency = 220) => Float32Array.from({ length: RATE * milliseconds / 1000 }, (_, index) => amplitude * Math.sin(2 * Math.PI * frequency * index / RATE));
const silence = milliseconds => new Float32Array(RATE * milliseconds / 1000);
let seed = 12345;
const random = () => { seed = (seed * 1103515245 + 12345) & 0x7fffffff; return seed / 0x7fffffff; };
const noise = (milliseconds, amplitude) => Float32Array.from({ length: RATE * milliseconds / 1000 }, () => amplitude * (random() * 2 - 1));
const join = (...parts) => { const out = new Float32Array(parts.reduce((sum, part) => sum + part.length, 0)); let offset = 0; for (const part of parts) { out.set(part, offset); offset += part.length; } return out; };

/** Feeds the signal in irregular chunks (as a capture callback would) and returns all events. */
function segment(signal, chunkSizes = [777, 128, 1000, 480, 333]) {
  const detector = createVoiceActivityDetector();
  const events = [];
  let offset = 0, index = 0;
  while (offset < signal.length) {
    const size = chunkSizes[index++ % chunkSizes.length];
    events.push(...detector.push(signal.slice(offset, offset + size)));
    offset += size;
  }
  return events;
}
const utterances = events => events.filter(event => event.type === 'utterance');
const starts = events => events.filter(event => event.type === 'speech-start').length;
const confirmed = events => events.filter(event => event.type === 'speech-confirmed').length;
const silentEvents = events => events.filter(event => event.type === 'microphone-silent').length;

// Resampler: 48 kHz to 16 kHz keeps the length and a 1 kHz tone; identity keeps samples; chunk boundaries do not change the length.
{
  const source = Float32Array.from({ length: 48000 }, (_, index) => 0.5 * Math.sin(2 * Math.PI * 1000 * index / 48000));
  const resampler = createResampler(48000, RATE);
  const out = resampler.push(source.subarray(0, 24000));
  const rest = resampler.push(source.subarray(24000));
  const total = out.length + rest.length;
  assert.ok(total <= RATE && total >= RATE - 24, `1 s at 48 kHz gives 1 s at 16 kHz less the filter delay (got ${total})`);
  const joined = new Float32Array(total);
  joined.set(out, 0); joined.set(rest, out.length);
  // A 1 kHz tone sampled at 16 kHz has 16 samples per 1 kHz cycle: the sample at index 4 is near the peak (0.5).
  assert.ok(Math.abs(joined[4] - 0.5) < 0.05, `the tone keeps its shape (sample 4 = ${joined[4]})`);
  const direct = createResampler(RATE, RATE).push(Float32Array.from([0.1, 0.2, 0.3, 0.4]));
  assert.ok(direct.length >= 3 && Math.abs(direct[0] - 0.1) < 1e-6 && Math.abs(direct[1] - 0.2) < 1e-6, 'identity rate keeps the samples');
  const chunked = createResampler(44100, RATE);
  let chunkedTotal = 0;
  for (let offset = 0; offset < 44100; offset += 441) chunkedTotal += chunked.push(new Float32Array(441).fill(0.25)).length;
  assert.ok(chunkedTotal <= RATE && chunkedTotal >= RATE - 24, `chunked resampling keeps the length (got ${chunkedTotal})`);
  // Blocks that do not divide the step (100 samples at step 3): no sample is lost at a block boundary, and the chunking never changes the output.
  const whole = Float32Array.from({ length: 48000 }, (_, index) => 0.4 * Math.sin(2 * Math.PI * 500 * index / 48000));
  const blocks = createResampler(48000, RATE); let blockTotal = 0; const pieces = [];
  for (let offset = 0; offset < whole.length; offset += 100) { const out = blocks.push(whole.subarray(offset, offset + 100)); blockTotal += out.length; pieces.push(out); }
  assert.ok(blockTotal <= RATE && blockTotal >= RATE - 24, `100-sample blocks keep every output sample (got ${blockTotal})`);
  const single = createResampler(48000, RATE).push(whole); const joinedPieces = Float32Array.from(pieces.flatMap(piece => [...piece]));
  assert.equal(joinedPieces.length, single.length); for (let index = 0; index < single.length; index++) assert.ok(Math.abs(joinedPieces[index] - single[index]) < 1e-6, `chunking is invisible at ${index}`);
  const up = createResampler(8000, RATE); let upTotal = 0; for (let offset = 0; offset < 8000; offset += 7) upTotal += up.push(new Float32Array(Math.min(7, 8000 - offset)).fill(0.1)).length;
  assert.ok(Math.abs(upTotal - RATE) <= 3, `upsampling in odd blocks keeps the length (got ${upTotal})`);
  // Anti-aliasing: 12 kHz captured at 48 kHz would fold to 4 kHz at full level by decimation; the low-pass removes it. 3 kHz passes.
  const energy = (frequency) => { const tone = Float32Array.from({ length: 48000 }, (_, index) => 0.5 * Math.sin(2 * Math.PI * frequency * index / 48000));
    const out = createResampler(48000, RATE).push(tone).subarray(200); return rms(out) / (0.5 / Math.SQRT2); };
  assert.ok(energy(12000) < 0.02, `a 12 kHz tone does not alias into the speech band (${energy(12000)})`);
  assert.ok(energy(3000) > 0.95, `a 3 kHz tone passes (${energy(3000)})`);
}

// WAV: 44-byte RIFF header, PCM16 mono, rate and data size; clamped samples.
{
  const bytes = encodeWav(Float32Array.from([0, 1, -1, 2, -2]), RATE);
  const view = new DataView(bytes.buffer);
  const text = (offset, length) => String.fromCharCode(...bytes.slice(offset, offset + length));
  assert.equal(bytes.length, 44 + 10);
  assert.equal(text(0, 4), 'RIFF'); assert.equal(text(8, 4), 'WAVE'); assert.equal(text(12, 4), 'fmt '); assert.equal(text(36, 4), 'data');
  assert.equal(view.getUint32(4, true), 36 + 10);
  assert.equal(view.getUint16(20, true), 1, 'PCM');
  assert.equal(view.getUint16(22, true), 1, 'mono');
  assert.equal(view.getUint32(24, true), RATE);
  assert.equal(view.getUint32(28, true), RATE * 2);
  assert.equal(view.getUint16(34, true), 16);
  assert.equal(view.getUint32(40, true), 10);
  assert.equal(view.getInt16(44, true), 0);
  assert.equal(view.getInt16(46, true), 32767, 'full scale positive');
  assert.equal(view.getInt16(48, true), -32768, 'full scale negative');
  assert.equal(view.getInt16(50, true), 32767, 'clamped above 1');
  assert.equal(view.getInt16(52, true), -32768, 'clamped below -1');
  assert.ok(Math.abs(rms(tone(100, 0.5)) - 0.5 / Math.SQRT2) < 0.01);
}

// VAD 1: silence and quiet background (-54 dBFS) produce no utterance and no speech start.
{
  const events = segment(join(silence(1000), noise(3000, 0.002)));
  assert.equal(utterances(events).length, 0, 'silence and quiet noise are not speech');
  assert.equal(starts(events), 0);
}

// VAD 2: a 1 s burst between silences is one utterance; the burst starts after the 200 ms calibration; pre-roll and hangover kept.
{
  const events = segment(join(silence(800), tone(1000), silence(1500)));
  const found = utterances(events);
  assert.equal(found.length, 1, 'one utterance');
  assert.equal(starts(events), 1, 'one speech-start for the candidate');
  assert.equal(confirmed(events), 1, 'one speech-confirmed for barge-in');
  const blip = segment(join(silence(800), tone(300), silence(1500)));
  assert.equal(starts(blip), 1, 'a 300 ms blip starts a candidate');
  assert.equal(confirmed(blip), 0, 'but it is never confirmed, so it cannot stop the voice');
  assert.equal(found[0].split, false);
  const duration = found[0].durationMs;
  assert.ok(duration >= 1000 && duration <= 1000 + 300 + 600 + 60, `covers the burst with pre-roll and trimmed trailing silence (got ${duration} ms)`);
}

// VAD 3: clicks never confirm speech: 100 ms is below the 160 ms onset; 500 ms apart, two clicks are ignored.
{
  const click = segment(join(silence(500), tone(100), silence(1500)));
  assert.equal(starts(click), 0, 'a 100 ms click does not start speech');
  assert.equal(utterances(click).length, 0);
  const clicks = segment(join(silence(500), tone(100), silence(500), tone(100), silence(1500)));
  assert.equal(utterances(clicks).length, 0, 'two clicks 500 ms apart are ignored');
  const accepted = segment(join(silence(500), tone(200), silence(1500)));
  assert.equal(utterances(accepted).length, 1, 'a 200 ms sound (10 voiced frames) is kept');
}

// VAD 4: hangover: a pause of 400 ms keeps one utterance; a pause of 900 ms (more than 600 ms) splits the speech.
{
  assert.equal(utterances(segment(join(silence(500), tone(800), silence(400), tone(800), silence(1500)))).length, 1, 'a 400 ms pause does not end the utterance');
  assert.equal(utterances(segment(join(silence(500), tone(800), silence(900), tone(800), silence(1500)))).length, 2, 'a 900 ms pause ends the utterance');
}

// VAD 5: long speech (45 s) is one start; 20 s parts are split utterances that the controller joins into one turn.
{
  // Syllable-like speech: 300 ms of tone and 100 ms gaps (a continuous tone would be treated as steady noise after 5 s).
  const syllables = Array.from({ length: 45000 / 400 }, () => tone(300));
  const speech = join(...syllables.flatMap(part => [part, silence(100)]));
  const events = segment(join(silence(300), speech, silence(1500)));
  assert.equal(starts(events), 1, 'one speech-start for the whole speech');
  const found = utterances(events);
  assert.ok(found.length >= 3, `long speech is cut into split parts (got ${found.length})`);
  assert.deepEqual(found.slice(0, -1).map(u => u.split), found.slice(0, -1).map(() => true), 'all parts but the last are split');
  assert.equal(found.at(-1).split, false);
  assert.ok(found[0].durationMs >= 19800 && found[0].durationMs <= 20100, `a split part is about 20 s (got ${found[0].durationMs} ms)`);
}

// VAD 6: a split part is closed by a final utterance even when its speech tail is too short to count alone (as UtteranceSegmenter).
{
  let splits = 0;
  for (let units = 49; units <= 53; units++) {
    const speech = join(...Array.from({ length: units }, () => join(tone(300), silence(100))));
    for (const extra of [0, 60, 120, 180, 240]) {
      const events = segment(join(silence(300), speech, tone(extra), silence(1500)));
      const found = utterances(events);
      if (found.some(u => u.split)) {
        splits++;
        assert.equal(found.at(-1).split, false, `units ${units}, extra ${extra} ms: the split part is closed by a final utterance`);
      }
    }
  }
  assert.ok(splits > 0, 'the sweep reaches the split point');
}

// VAD 6: the result does not depend on how the input is chunked
{
  const signal = join(silence(700), tone(900), silence(900), tone(400), silence(1200));
  const reference = JSON.stringify(segment(signal, [320]).map(e => e.type === 'utterance' ? [e.type, e.durationMs, e.split, e.samples.length] : [e.type, e.level ?? null]));
  for (const sizes of [[1], [777, 128, 1000, 480, 333], [4096], [160, 480]]) {
    const other = JSON.stringify(segment(signal, sizes).map(e => e.type === 'utterance' ? [e.type, e.durationMs, e.split, e.samples.length] : [e.type, e.level ?? null]));
    assert.equal(other, reference, `identical events for chunk sizes ${sizes.join(',')}`);
  }
}

// VAD 7: a steady loud background does not count as speech once the floor has adapted (-30 dBFS noise)
{
  const events = segment(join(noise(4000, 0.03), silence(300)));
  assert.equal(starts(events), 0, 'steady noise is not speech');
}

// VAD 8: a voice over background noise is one utterance
{
  const events = segment(join(noise(3000, 0.01), silence(200), tone(1200, 0.4), silence(1500)));
  assert.equal(utterances(events).length, 1, 'one voice over background noise is one utterance');
}

// VAD 9: two seconds of exact zeros report the microphone as switched off, once
{
  const events = segment(join(silence(2500), tone(300), silence(2500)));
  assert.equal(silentEvents(events), 1, 'digital silence is reported once');
  assert.equal(silentEvents(segment(join(tone(300), silence(1000)))), 0, 'short silence is not reported');
}

// Levels are per 20 ms frame in 0..1 (50 frames per second)
{
  const events = segment(tone(400, 0.1));
  const levels = events.filter(event => event.type === 'level').map(event => event.level);
  assert.equal(levels.length, 20, 'one level per 20 ms frame');
  assert.ok(levels.every(level => level >= 0 && level <= 1));
}

console.log('Voice audio checks passed: resampler, WAV encoding, VAD onset, clicks, hangover, split utterances, split tails, chunk independence, noise floor, digital silence, levels');
