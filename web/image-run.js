// One image job followed to its outcome, and the chat record that replaces its pending placeholder.
import { isTerminal } from './request-state.js';
import { pause } from './poll-backoff.js';
import { IMAGE_NOTES } from './chat-kind.js';

const POLL_MILLIS = 1200, MAX_POLL_FAILURES = 10;
export const INTERRUPTED_TEXT = IMAGE_NOTES.interrupted;

/** Polls the job until it is terminal, one read at a time. Resolves null once active() is false; a job the node no
 *  longer knows (404) is interrupted. Repeated read failures are thrown to the caller. */
export async function followImage(client, job, { active = () => true, onUpdate = () => {} } = {}) {
  let failures = 0;
  while (active()) {
    let result;
    try { result = await client()(`/api/jobs/${job}`); failures = 0; }
    catch (error) {
      if (error?.status === 404) return { state: 'INTERRUPTED' };
      if (++failures >= MAX_POLL_FAILURES) throw error;
      await pause(POLL_MILLIS); continue;
    }
    if (!active()) return null;
    onUpdate(result);
    if (isTerminal(result.state)) return result;
    await pause(POLL_MILLIS);
  }
  return null;
}

/** The record that replaces a placeholder once its job is final. A settled note carries imageNote, the marker the node reads as image evidence. */
export function outcomeRecord(result, record) {
  const note = text => record('error', text, { imageNote: true });
  if (result.state === 'COMPLETED' && result.imageId) return record('assistant', '', { complete: true, attachments: [{ id: result.imageId, name: 'generated.png', bytes: result.bytes || 0, kind: 'image' }] });
  if (result.state === 'COMPLETED') return note(IMAGE_NOTES.noImage);
  if (result.state === 'INTERRUPTED') return note(INTERRUPTED_TEXT);
  return note(result.error || IMAGE_NOTES.stopped);
}

/** Placeholders whose job may still be on the node: the only ones a reopened chat follows. */
export const pendingImages = messages => messages.filter(message => message.imageJob && message.complete === false && message.jobId);

/** Replaces the target row in place; false when it is no longer in this transcript (already settled, or another chat). */
export function replaceIn(messages, target, replacement) {
  const index = messages.indexOf(target);
  if (index < 0) return false;
  messages[index] = replacement;
  return true;
}
