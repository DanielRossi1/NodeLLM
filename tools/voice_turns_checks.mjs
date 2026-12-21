// Browser turn runner with a fake authenticated client: request shape, event delivery by ticket, DELETE on cancel
// (immediately when the node has named the turn, else on its start event), next POST waits for pending cancels,
// connection loss and HTTP refusals reported as failed.
import assert from 'node:assert/strict';
import { createTurnRunner } from '../web/voice-turns.js';

const encoder = new TextEncoder();
function sseResponse(chunks, { status = 200, hold = null, afterHold = [] } = {}) {
  const body = new ReadableStream({
    async start(controller) {
      for (const chunk of chunks) controller.enqueue(encoder.encode(chunk));
      if (hold) await hold;
      for (const chunk of afterHold) controller.enqueue(encoder.encode(chunk));
      controller.close();
    },
  });
  return { ok: status < 400, status, body, json: async () => ({}) };
}
const wait = () => new Promise(resolve => setTimeout(resolve, 0));

function fakeClient(script) {
  const calls = [];
  const client = async (path, options = {}) => {
    calls.push({ path, method: options.method ?? 'GET', body: options.body });
    return script(path, options, calls);
  };
  return { client, calls };
}

// Happy path: request is multipart with file, language and request JSON without messages; events are delivered in order.
{
  const delivered = [];
  const { client, calls } = fakeClient(() => sseResponse([
    'event: start\ndata: {"id":"turn-1"}\n\n',
    'event: transcribing\ndata: {"stage":"stt","state":"QUEUED"}\n\n',
    'event: transcript\ndata: {"text":"ciao","language":"it"}\n\n',
    'event: answering\ndata: {"stage":"llm","run":"run-1"}\n\n',
    'event: answer\ndata: {"text":"Ciao!","run":"run-1"}\n\n',
    'event: speak\ndata: {"text":"Ciao!","language":"it"}\n\n',
    'event: done\ndata: {}\n\n',
  ]));
  const runner = createTurnRunner({ client, deliver: (ticket, event, data) => delivered.push([ticket, event, data]) });
  await runner.start({ ticket: 1, file: new Blob([new Uint8Array([1, 2])], { type: 'audio/wav' }), language: 'auto', request: { tools: [], parameters: { thinkingEffort: 'low' } } });
  assert.equal(calls.length, 1);
  assert.equal(calls[0].path, '/api/voice/turn');
  assert.equal(calls[0].method, 'POST');
  assert.ok(calls[0].body instanceof FormData);
  assert.equal(calls[0].body.get('language'), 'auto');
  assert.equal(JSON.parse(calls[0].body.get('request')).messages, undefined, 'the request never carries messages');
  assert.equal(calls[0].body.get('file').type, 'audio/wav');
  assert.deepEqual(delivered.map(([ticket, event]) => `${ticket}:${event}`), ['1:start', '1:transcribing', '1:transcript', '1:answering', '1:answer', '1:speak', '1:done']);
  assert.equal(delivered[2][2].text, 'ciao');
}

// Cancel before the node names the turn: nothing is sent yet; on its start event the DELETE is sent, the stream drains
{
  let release;
  const hold = new Promise(resolve => { release = resolve; });
  const delivered = [];
  const { client, calls } = fakeClient((path, options) => {
    if (options.method === 'DELETE') return { ok: true, status: 200, json: async () => ({ cancelled: true }) };
    // The node names the turn first; the cancelled event follows the DELETE, as the node answers it.
    return sseResponse(['event: start\ndata: {"id":"turn-2"}\n\n'], { hold, afterHold: ['event: cancelled\ndata: {"stage":"stt"}\n\n'] });
  });
  const runner = createTurnRunner({ client, deliver: (ticket, event, data) => delivered.push([ticket, event]) });
  const running = runner.start({ ticket: 2, file: new Blob([]) });
  await wait();
  runner.cancel(2);
  await wait();
  assert.ok(calls.some(call => call.method === 'DELETE' && call.path === '/api/voice/turn/turn-2'), 'DELETE once the start event named the turn');
  release();
  await running;
  assert.equal(calls.filter(call => call.method === 'DELETE').length, 1, 'one DELETE only');
  assert.deepEqual(delivered.map(([, event]) => event), ['start', 'cancelled'], 'events of a cancelled turn still reach the machine, which drops them by ticket');
}

// A new POST waits for pending cancels (the node allows two active turns per user)
{
  const order = [];
  let finishDelete, releaseFirst;
  const firstHold = new Promise(resolve => { releaseFirst = resolve; });
  const { client } = fakeClient((path, options) => {
    if (options.method === 'DELETE') { order.push('delete'); return new Promise(resolve => { finishDelete = () => resolve({ ok: true, status: 200, json: async () => ({}) }); }); }
    order.push(`post:${path}`);
    const first = order.length === 1;
    return sseResponse([`event: start\ndata: {"id":"t-${order.length}"}\n\n`], first ? { hold: firstHold, afterHold: ['event: cancelled\ndata: {"stage":"stt"}\n\n'] } : { afterHold: ['event: done\ndata: {}\n\n'] });
  });
  const runner = createTurnRunner({ client, deliver: () => {} });
  const first = runner.start({ ticket: 1, file: new Blob([]) });
  await wait();
  runner.cancel(1);
  await wait();
  const second = runner.start({ ticket: 2, file: new Blob([]) });
  await wait();
  assert.deepEqual(order, ['post:/api/voice/turn', 'delete'], 'the second POST has not started while the DELETE is in flight');
  finishDelete();
  await wait();
  assert.deepEqual(order, ['post:/api/voice/turn', 'delete', 'post:/api/voice/turn'], 'the second POST starts after the DELETE finished');
  releaseFirst();
  await Promise.all([first, second]);
}

// HTTP refusal (e.g. the node has no speech model) is reported as a failed event with the node's code
{
  const delivered = [];
  const runner = createTurnRunner({
    client: async () => ({ ok: false, status: 503, json: async () => ({ code: 'SPEECH_UNAVAILABLE', message: 'No speech-to-text model is installed' }) }),
    deliver: (ticket, event, data) => delivered.push([ticket, event, data]),
  });
  await runner.start({ ticket: 3, file: new Blob([]) });
  assert.equal(delivered.length, 1);
  assert.equal(delivered[0][1], 'failed');
  assert.equal(delivered[0][2].code, 'SPEECH_UNAVAILABLE');
  assert.match(delivered[0][2].message, /No speech-to-text model/);
}

// Stream ends without a terminal event: connection lost is a failed event
{
  const delivered = [];
  const runner = createTurnRunner({
    client: async () => sseResponse(['event: start\ndata: {"id":"t-x"}\n\n']),
    deliver: (ticket, event, data) => delivered.push([event, data]),
  });
  await runner.start({ ticket: 4, file: new Blob([]) });
  assert.equal(delivered.at(-1)[0], 'failed');
  assert.equal(delivered.at(-1)[1].code, 'CONNECTION_LOST');
}

// A client that throws (signed out, native bridge) is a failed event, not an unhandled rejection
{
  const delivered = [];
  const runner = createTurnRunner({
    client: async () => { throw Object.assign(new Error('The session ended. Sign in again.'), { code: 'SESSION_ENDED' }); },
    deliver: (ticket, event, data) => delivered.push([event, data]),
  });
  await runner.start({ ticket: 5, file: new Blob([]) });
  assert.equal(delivered[0][0], 'failed');
  assert.equal(delivered[0][1].code, 'SESSION_ENDED');
}

console.log('Voice turn checks passed: multipart request without messages, ticketed event order, DELETE on cancel, next POST after cancels, HTTP refusal, lost connection, signed-out client');
