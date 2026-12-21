// Browser transport for hands-free turns: POST /api/voice/turn (multipart), the SSE stream, and DELETE to cancel.
// Every event is delivered with the ticket of its turn; the state machine drops stale tickets. A cancel is deterministic:
// the DELETE is sent as soon as the node has named the turn, and the next POST waits for pending cancels to finish.
import { readSseEvents } from './voice-sse.js';

const TERMINAL = new Set(['done', 'failed', 'cancelled']);

export class VoiceTurnError extends Error {
  constructor(message, code = 'VOICE_TURN_FAILED', status = 0) { super(message); this.name = 'VoiceTurnError'; this.code = code; this.status = status; }
}

/**
 * client(path, options) -> Response: an authenticated raw request (see api.js rawClient).
 * deliver(ticket, event, data): called for every event in order; data is the parsed JSON of the event.
 */
export function createTurnRunner({ client, deliver }) {
  const turns = new Map();     // ticket -> { id, cancelled }
  const cancels = new Set();   // DELETE requests in flight

  const remove = (id) => {
    const request = client(`/api/voice/turn/${encodeURIComponent(id)}`, { method: 'DELETE' })
      .catch(() => null) // already finished: the node answers 404, which is the outcome we wanted
      .finally(() => cancels.delete(request));
    cancels.add(request);
    return request;
  };

  return {
    /** Runs one turn to its end. file is a Blob (WAV). request is the conversation options object (no messages). */
    async start({ ticket, file, language = 'auto', request = {}, session = '' }) {
      await Promise.all([...cancels]);
      const entry = { id: null, cancelled: false };
      turns.set(ticket, entry);
      const form = new FormData();
      form.append('file', file, 'utterance.wav');
      if (language) form.append('language', language);
      if (session) form.append('session', session); // one id per hands-free run: the node keeps the language it detected first
      form.append('request', JSON.stringify(request));
      let terminal = false;
      try {
        const response = await client('/api/voice/turn', { method: 'POST', body: form, headers: { Accept: 'text/event-stream' } });
        if (!response.ok) {
          const body = await response.json().catch(() => ({}));
          throw new VoiceTurnError(body.message || `HTTP error ${response.status}`, body.code, response.status);
        }
        for await (const { event, data } of readSseEvents(response.body)) {
          const parsed = parse(data);
          if (event === 'start' && parsed?.id) {
            entry.id = String(parsed.id);
            if (entry.cancelled) remove(entry.id);
          }
          deliver(ticket, event, parsed);
          if (TERMINAL.has(event)) { terminal = true; break; }
        }
        if (!terminal && !entry.cancelled) deliver(ticket, 'failed', { stage: 'stt', code: 'CONNECTION_LOST', message: 'The connection to the node ended.' });
      } catch (error) {
        if (!entry.cancelled) deliver(ticket, 'failed', { code: error.code ?? 'REQUEST_FAILED', message: error.message || 'The turn could not start.' });
      } finally {
        turns.delete(ticket);
      }
    },
    /** Cancels a turn: DELETE now when the node has named it, otherwise when its start event arrives. */
    cancel(ticket) {
      const entry = turns.get(ticket);
      if (!entry || entry.cancelled) return;
      entry.cancelled = true;
      if (entry.id) remove(entry.id);
    },
    pendingCancels: () => cancels.size,
  };
}

function parse(data) {
  if (data === undefined || data === '') return {};
  try { return JSON.parse(data); } catch { return { message: String(data) }; }
}
