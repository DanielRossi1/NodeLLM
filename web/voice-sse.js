// Server-sent events parser (text/event-stream) for the voice turn stream. Pure: text in, {event, data} out.
// Lines end with LF, CRLF or CR; a blank line dispatches the event; an event without data is ignored;
// an unterminated event at the end of the stream is dropped, as the specification requires.

export function createSseParser() {
  let buffer = '', eventName = '', dataLines = [], skipLineFeed = false;
  const dispatch = () => {
    const event = dataLines.length ? { event: eventName || 'message', data: dataLines.join('\n') } : null;
    eventName = ''; dataLines = [];
    return event;
  };
  const field = line => {
    if (line.startsWith(':')) return null;
    const colon = line.indexOf(':');
    const name = colon < 0 ? line : line.slice(0, colon);
    let value = colon < 0 ? '' : line.slice(colon + 1);
    if (value.startsWith(' ')) value = value.slice(1);
    if (name === 'event') eventName = value;
    else if (name === 'data') dataLines.push(value);
    return null;
  };
  return {
    /** Feeds text; returns the events completed by it, in order. */
    push(text) {
      buffer += text;
      if (skipLineFeed && buffer.length) { // the LF of a CRLF that was split from its CR
        if (buffer[0] === '\n') buffer = buffer.slice(1);
        skipLineFeed = false;
      }
      const events = [];
      let match;
      while ((match = /\r\n|\n|\r/.exec(buffer))) {
        const line = buffer.slice(0, match.index);
        if (match[0] === '\r' && match.index === buffer.length - 1) skipLineFeed = true; // a CR at the end may begin CRLF
        buffer = buffer.slice(match.index + match[0].length);
        if (line === '') { const event = dispatch(); if (event) events.push(event); } else field(line);
      }
      return events;
    },
  };
}

/** Async iterable of {event, data} read from a fetch body (ReadableStream of bytes). */
export async function* readSseEvents(body) {
  const reader = body.getReader();
  const decoder = new TextDecoder();
  const parser = createSseParser();
  try {
    for (;;) {
      const { done, value } = await reader.read();
      if (done) break;
      for (const event of parser.push(decoder.decode(value, { stream: true }))) yield event;
    }
  } finally {
    reader.releaseLock?.();
  }
}
