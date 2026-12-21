// SSE parser for the voice turn stream: chunk boundaries, CRLF/CR endings, comments, multi-line data, incomplete tails.
import assert from 'node:assert/strict';
import { createSseParser, readSseEvents } from '../web/voice-sse.js';

const parseAll = chunks => { const parser = createSseParser(); return chunks.flatMap(chunk => parser.push(chunk)); };

// Events in order, with event names and JSON data
{
  const events = parseAll(['event: start\ndata: {"id":"t1"}\n\n', 'event: transcribing\ndata: {"stage":"stt","state":"QUEUED"}\n\n']);
  assert.deepEqual(events, [{ event: 'start', data: '{"id":"t1"}' }, { event: 'transcribing', data: '{"stage":"stt","state":"QUEUED"}' }]);
}

// A split at every possible byte offset gives the same events
{
  const text = 'event: transcript\ndata: {"text":"ciao"}\n\nevent: done\ndata: {}\n\n';
  const expected = parseAll([text]);
  for (let cut = 1; cut < text.length; cut++) assert.deepEqual(parseAll([text.slice(0, cut), text.slice(cut)]), expected, `split at ${cut}`);
  assert.equal(expected.length, 2);
}

// CRLF and bare CR line endings, including a CR at the end of a chunk followed by LF in the next one
{
  assert.deepEqual(parseAll(['event: done\r\ndata: {}\r\n\r\n']), [{ event: 'done', data: '{}' }]);
  assert.deepEqual(parseAll(['event: done\rdata: {}\r\r']), [{ event: 'done', data: '{}' }]);
  assert.deepEqual(parseAll(['event: done\rdata: {}\r\r', '\n']), [{ event: 'done', data: '{}' }], 'a CR ending a blank line, then its LF in the next chunk, is one ending');
}

// Comments, unknown fields, several data lines, missing event name (message), and an event without data is ignored
{
  const events = parseAll([': keep-alive\nid: 7\ndata: first\ndata: second\n\n\ndata: plain\n\n', 'event: nodata\n\n']);
  assert.deepEqual(events, [{ event: 'message', data: 'first\nsecond' }, { event: 'message', data: 'plain' }]);
}

// Leading single space after the colon is removed, one only
{
  assert.deepEqual(parseAll(['data:  two spaces\n\n']), [{ event: 'message', data: ' two spaces' }]);
  assert.deepEqual(parseAll(['data:nospace\n\n']), [{ event: 'message', data: 'nospace' }]);
}

// An unterminated event at the end of the stream is not dispatched (the specification drops it)
{
  assert.deepEqual(parseAll(['event: failed\ndata: {"stage":"llm"}']), []);
}

// readSseEvents over a ReadableStream of bytes, with multi-byte UTF-8 split across chunks
{
  const bytes = new TextEncoder().encode('event: answer\ndata: {"text":"perché è pronto"}\n\n');
  const cut = bytes.indexOf(0xc3) + 1; // split inside the two-byte character
  const stream = new ReadableStream({
    start(controller) { controller.enqueue(bytes.slice(0, cut)); controller.enqueue(bytes.slice(cut)); controller.close(); },
  });
  const seen = [];
  for await (const event of readSseEvents(stream)) seen.push(event);
  assert.deepEqual(seen, [{ event: 'answer', data: '{"text":"perché è pronto"}' }]);
}

console.log('Voice SSE checks passed: event order, split at every byte, CRLF and CR endings, comments, multi-line data, incomplete tail, UTF-8 across chunks');
