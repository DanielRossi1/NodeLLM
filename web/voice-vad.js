// Voice activity detection and utterance segmentation on the capturing device (browser). Mirrors the phone side exactly
// (docs/speech.md, "Voice activity detection and segmentation"): dBFS levels per 20 ms frame, calibration, a noise floor that
// adapts per frame, onset after 8 voiced frames, a candidate that survives gaps of up to 5 frames, a 600 ms hangover,
// trailing silence trimmed to 200 ms, minimum 8 voiced frames, split utterances at 20 s, and digital silence after 2 s.
import { joinSamples, rms, VOICE_RATE } from './voice-audio.js';

export const VAD_PARAMETERS = Object.freeze({
  frameSamples: 320,            // 20 ms at 16 kHz
  calibrationFrames: 10,        // the first 200 ms are never speech
  calibrationFloorMinDb: -90,
  calibrationFloorMaxDb: -40,
  initialFloorDb: -60,
  silenceDb: -120,              // level of an all-zero frame
  voicedMarginDb: 12,           // voiced: level >= max(floor + 12 dB, -56 dBFS)
  voicedMinimumDb: -56,
  longVoicedFrames: 250,        // after 5 s of unbroken voice (steady noise, not speech) the floor follows slowly
  longVoicedRate: 0.05,
  fallRate: 0.3,                // unvoiced and below the floor
  riseRate: 0.02,               // unvoiced and at or above the floor
  floorMinimumDb: -90,
  preRollFrames: 15,            // 300 ms
  onsetFrames: 8,               // 160 ms of voiced frames confirm speech
  maximumGapFrames: 5,          // 100 ms of unvoiced frames abandon a candidate
  hangoverFrames: 30,           // 600 ms of unvoiced frames end an utterance
  trailingSilenceFrames: 10,    // 200 ms kept after the speech
  minimumVoicedFrames: 8,
  confirmFrames: 20,            // 400 ms of voiced frames confirm a barge-in (the shortest utterance that becomes a turn)
  maximumFrames: 1000,          // 20 s: the segment is emitted as a split utterance and speech continues
  digitalSilenceFrames: 100,    // 2 s of exact zeros: the microphone is switched off
  levelFloorDb: -60,            // the level shown to the UI spans -60 dBFS .. 0
});

const levelDb = frame => {
  const value = rms(frame);
  return value === 0 ? VAD_PARAMETERS.silenceDb : 20 * Math.log10(value);
};
/** The indicator value 0..1 of a dBFS level (the browser detector and the app's level report use this one mapping). */
export const levelOfDb = (db, floorDb = VAD_PARAMETERS.levelFloorDb) => Math.max(0, Math.min(1, (db - floorDb) / -floorDb));

/**
 * Creates a segmenter. push(samples) takes samples at 16 kHz of any length and returns events in order:
 * {type:'level', level} (0..1), {type:'speech-start'} (a candidate), {type:'speech-confirmed'} (once per utterance, the barge-in trigger), {type:'utterance', samples, split, durationMs, voicedMs},
 * {type:'microphone-silent'} once after 2 s of exact zeros. Nothing is emitted for a sound that never reaches onset or is too short.
 */
export function createVoiceActivityDetector(p = VAD_PARAMETERS, sampleRate = VOICE_RATE) {
  const frameSize = p.frameSamples;
  let pending = new Float32Array(0);
  let floor = p.initialFloorDb, calibrated = 0, calibrationSum = 0, voicedRun = 0;
  let zeroRun = 0, silenceReported = false;
  let preRoll = [];          // unvoiced frames not in a candidate or segment
  let candidate = null;      // { frames, voiced, gap }
  let segment = null;        // { frames, voiced, trailing, afterSplit }

  const pushPreRoll = frames => { preRoll.push(...frames); if (preRoll.length > p.preRollFrames) preRoll = preRoll.slice(-p.preRollFrames); };
  const newSegment = (frames, voiced, trailing, afterSplit = false) => ({ frames, voiced, trailing, afterSplit });

  function finish(events, split) {
    const seg = segment;
    segment = null;
    // A split part is always closed by its final tail, even a short one (mirrors UtteranceSegmenter).
    if (seg.voiced >= p.minimumVoicedFrames || seg.afterSplit) {
      const cut = Math.max(0, seg.trailing - p.trailingSilenceFrames);
      const kept = seg.frames.slice(0, seg.frames.length - cut);
      const samples = joinSamples(kept);
      events.push({ type: 'utterance', samples, split, durationMs: Math.round(samples.length * 1000 / sampleRate), voicedMs: seg.voiced * p.frameSamples * 1000 / sampleRate });
    }
    preRoll = [];
  }

  function onFrame(frame, events) {
    const db = levelDb(frame);
    events.push({ type: 'level', level: levelOfDb(db, p.levelFloorDb) });
    zeroRun = db === p.silenceDb ? zeroRun + 1 : 0;
    if (zeroRun === p.digitalSilenceFrames && !silenceReported) { silenceReported = true; events.push({ type: 'microphone-silent' }); }
    if (calibrated < p.calibrationFrames) {
      calibrationSum += db; calibrated++;
      if (calibrated === p.calibrationFrames) floor = Math.max(p.calibrationFloorMinDb, Math.min(p.calibrationFloorMaxDb, calibrationSum / calibrated));
      pushPreRoll([frame]);
      return;
    }
    const voiced = db >= Math.max(floor + p.voicedMarginDb, p.voicedMinimumDb);
    if (voiced) { voicedRun++; if (voicedRun > p.longVoicedFrames) floor += p.longVoicedRate * (db - floor); }
    else { voicedRun = 0; floor += (db < floor ? p.fallRate : p.riseRate) * (db - floor); }
    floor = Math.max(p.floorMinimumDb, floor);

    if (segment) {
      segment.frames.push(frame);
      if (voiced) { segment.voiced++; segment.trailing = 0; if (segment.voiced === p.confirmFrames) events.push({ type: 'speech-confirmed' }); } else segment.trailing++;
      if (segment.trailing >= p.hangoverFrames) finish(events, false);
      else if (segment.frames.length >= p.maximumFrames) { finish(events, true); segment = newSegment([], 0, 0, true); }
      return;
    }
    if (candidate) {
      candidate.frames.push(frame);
      if (voiced) { candidate.voiced++; candidate.gap = 0; } else candidate.gap++;
      if (candidate.gap > p.maximumGapFrames) { pushPreRoll(candidate.frames); candidate = null; return; }
      if (candidate.voiced >= p.onsetFrames) {
        segment = newSegment([...preRoll, ...candidate.frames], candidate.voiced, candidate.gap);
        candidate = null;
        events.push({ type: 'speech-start' });
        if (segment.voiced >= p.confirmFrames) events.push({ type: 'speech-confirmed' });
      }
      return;
    }
    if (voiced) candidate = { frames: [frame], voiced: 1, gap: 0 };
    else pushPreRoll([frame]);
  }

  return {
    push(samples) {
      const joined = pending.length ? joinSamples([pending, samples]) : samples;
      const events = [];
      let offset = 0;
      for (; offset + frameSize <= joined.length; offset += frameSize) onFrame(joined.subarray(offset, offset + frameSize), events);
      pending = joined.slice(offset);
      return events;
    },
    /** Drops any partial utterance but keeps the learned noise floor (the phone's UtteranceSegmenter.discardPending): used while the page's own voice plays. */
    discardPending() { pending = new Float32Array(0); preRoll = []; candidate = null; segment = null; voicedRun = 0; },
    state: () => ({ inSpeech: segment !== null, noiseFloorDb: floor, calibrated: calibrated >= p.calibrationFrames }),
  };
}
