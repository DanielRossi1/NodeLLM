// Dictation failures: one stable code per cause and one actionable English hint per code. The phone reports these codes in
// {type:'dictation.error', code, message}; the browser transport maps its own failures onto the same codes.

export const ENGINE_UNAVAILABLE_TEXT = 'The speech engine could not start on this phone.';

export const DICTATION_MESSAGES = Object.freeze({
  PERMISSION_DENIED: 'Microphone permission was denied. Allow the microphone for this app or site and try again.',
  MIC_MUTED: "The microphone returned only silence. It may be turned off in the phone's privacy settings.",
  MIC_BUSY: 'The microphone is in use: hands-free or another tool is using it. Stop it and try again.',
  MIC_FAILED: 'The microphone could not be used. Try again.',
  NO_SPEECH: 'Nothing was heard. Hold the button and speak, then release.',
  NO_MODEL: 'Install a speech model in Models to dictate.',
  STARTING: 'The speech model is still loading. Try again in a moment.',
  STT_UNAVAILABLE: ENGINE_UNAVAILABLE_TEXT,
  NOT_VISIBLE: 'Open the app to dictate: the microphone is only available while it is on screen.',
  INSECURE: 'Dictation needs a secure connection. Open the node over HTTPS to use the microphone.',
  UNSUPPORTED: 'This browser cannot use the microphone for dictation.',
  FORBIDDEN: 'This key is not allowed to transcribe audio.',
  QUEUE_FULL: 'The node queue is full. Try again in a moment.',
  QUEUE_REFUSED: 'The node is busy. Try again in a moment.',
  TRANSCRIPTION_FAILED: 'Transcription failed. Check the speech model and free RAM.',
  TIMEOUT: 'The transcription took too long. Try again.',
  FAILED: 'Dictation failed. Try again.',
});

/** The node's (and the phone's) wording for "no speech model is selected or installed": used only by the no-code fallback. */
const NO_MODEL_TEXT = /no speech[- ]to[- ]text model|no speech model/i;

/** Older nodes and phones send no stable code: their wording decides. No text at all means no model is installed. */
const wordingHint = text => (!text || NO_MODEL_TEXT.test(text) ? DICTATION_MESSAGES.NO_MODEL : text);

/**
 * The text for "speech-to-text cannot run", from the stable code first:
 *   NO_MODEL -> the install hint, whatever the text says;
 *   STARTING -> the transient "still loading" hint (the model is being loaded, nothing is missing);
 *   any other code (ENGINE_UNAVAILABLE, or one this web build does not know) -> the node's or phone's own text, else the engine hint;
 *   no code (older nodes) -> the wording of the text (install hint only when it says no model or is empty).
 */
export function speechUnavailableText({ code, text } = {}) {
  const reason = String(text ?? '').trim();
  if (code === undefined || code === null || code === '') return wordingHint(reason);
  if (code === 'NO_MODEL') return DICTATION_MESSAGES.NO_MODEL;
  if (code === 'STARTING') return DICTATION_MESSAGES.STARTING;
  return reason || ENGINE_UNAVAILABLE_TEXT;
}

export class DictationError extends Error {
  /** `message` is kept when given (the node or phone already wrote it); otherwise the code's hint is used. */
  constructor(code, message) {
    const known = code in DICTATION_MESSAGES ? code : 'FAILED';
    super(DICTATION_MESSAGES[known] && !message ? DICTATION_MESSAGES[known] : message || DICTATION_MESSAGES[known]);
    this.name = 'DictationError';
    this.code = code;
  }
}

/**
 * A phone error: a known code shows its web hint (one wording on every surface), except the codes whose own text is informative:
 * STT_UNAVAILABLE keeps the engine's text, MIC_MUTED and MIC_FAILED keep the phone's text (it explains what happened to the
 * microphone), and TRANSCRIPTION_FAILED keeps the engine's message. An unknown code shows the phone's text.
 */
export function fromPhone({ code, message } = {}) {
  const text = String(message ?? '').trim();
  if (code === 'NO_MODEL') return new DictationError('NO_MODEL');
  if (code === 'STARTING') return new DictationError('STARTING');
  if (code === 'STT_UNAVAILABLE') return new DictationError('STT_UNAVAILABLE', text || ENGINE_UNAVAILABLE_TEXT);
  if (code === 'MIC_MUTED' || code === 'MIC_FAILED') return new DictationError(code, text || undefined);
  if (code === 'TRANSCRIPTION_FAILED') return new DictationError('TRANSCRIPTION_FAILED', text || undefined);
  if (code in DICTATION_MESSAGES) return new DictationError(code);
  return new DictationError('FAILED', text || undefined);
}

const SPEECH_CODES = Object.freeze(['NO_MODEL', 'ENGINE_UNAVAILABLE']);

/**
 * Maps a failed /v1/audio/transcriptions reply (HTTP status and the node's error body) onto a dictation error. A 503 for an
 * unavailable engine has `code: SPEECH_UNAVAILABLE` and `speechCode` (NO_MODEL, ENGINE_UNAVAILABLE, STARTING): the speech code decides.
 * STARTING is transient (the page asks again on its own); TRANSCRIPTION_FAILED is the engine failing on this audio, not "unavailable".
 */
export function fromNode(status, body = {}) {
  const code = body.code ?? body.error?.code;
  const speechCode = body.speechCode ?? (SPEECH_CODES.includes(code) || code === 'STARTING' ? code : undefined);
  const text = body.message ?? body.error?.message;
  if (speechCode === 'STARTING') return new DictationError('STARTING');
  if (SPEECH_CODES.includes(speechCode)) return new DictationError('STT_UNAVAILABLE', speechUnavailableText({ code: speechCode, text }));
  if (code === 'TRANSCRIPTION_FAILED') return new DictationError('TRANSCRIPTION_FAILED', text || undefined);
  if (code === 'SPEECH_UNAVAILABLE' || status === 503 && code !== 'TRANSCRIPTION_TIMEOUT' && code !== 'TRANSCRIPTION_CANCELLED') {
    return new DictationError('STT_UNAVAILABLE', speechUnavailableText({ text }));
  }
  if (code === 'TRANSCRIPTION_TIMEOUT') return new DictationError('TIMEOUT');
  if (status === 403 || code === 'SCOPE_REQUIRED') return new DictationError('FORBIDDEN');
  if (status === 429 || code === 'QUEUE_FULL') return new DictationError('QUEUE_FULL');
  return new DictationError('FAILED', body.message || body.error?.message || `HTTP error ${status}`);
}
