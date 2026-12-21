// Chat side of hands-free: the conversation options of a voice turn, the sink that appends final messages like typed
// exchanges, and the composer binding. chat.js owns the messages; this module receives them through callbacks.
import * as api from './api.js';
import * as historyStore from './chat-history.js';
import * as context from './chat-context.js';
import * as tools from './tool-controls.js';
import { runBody, runRequest } from './conversation-session.js';
import { currentOutput } from './speech-output.js';
import { voicePort } from './voice-port.js';
import { startCapture } from './voice-capture.js';
import { createVoiceActivityDetector } from './voice-vad.js';
import { createTurnRunner } from './voice-turns.js';
import { speechLanguage } from './speech-language.js';
import { nodeWarm } from './dictation-transport.js';
import { createHandsfree } from './handsfree.js';
import { bindHandsfreeUi } from './handsfree-ui.js';

/**
 * messages(): the chat's message list; record(type, text, fields) builds a message; persist() saves the chat; paint() redraws;
 * follow() keeps the newest exchange in view; attachRun(runId, onRun) starts the chat's own follower of a run (chat.js).
 * The voice request is the typed-message request: the same tools (plus MCP when offered, tools.voiceMode), parameters, skills, project and saved chat, and previousRun
 * instead of the messages (the transcript is the only new message).
 */
export function createChatHandsfree({ messages, record, persist, paint, follow, attachRun }) {
  const request = () => {
    const selected = tools.voiceMode(), list = messages();
    const previous = historyStore.contextEdited() ? null : context.previousRun(list);
    return runRequest(runBody(selected, previous, tools.preferences()));
  };
  const readQuestion = async id => {
    const run = await api.sessionClient()(`/api/tools/runs/${id}`);
    const choices = run.questionChoices || JSON.parse(run.arguments.choices);
    return { question: String(run.arguments.question ?? ''), choices: Array.isArray(choices) ? choices.map(String) : [] };
  };
  // The run the chat follows for hands-free. Observers of any other run (an older follower, or a chat that was left) are ignored.
  let followed = null;
  const sink = {
    user(text) { messages().push(record('user', text)); follow(); paint(); void persist(); },
    // The run's own follower renders the answer (markdown, tool cards). A completed answer is never added twice.
    answer(text, run) {
      if (messages().some(message => message.type === 'assistant' && (message.runId === run || message.voiceRun === run))) { paint(); return; }
      // No runId: the run may not be terminal yet, and a message with a runId is what the next request continues from (previousRun).
      messages().push(record('assistant', text, { voiceRun: run, complete: true, outputStarted: true })); paint(); void persist();
    },
    attach(runId) {
      followed = runId;
      controller.forgetRun(); // the wait of the previous run ends before the new run is followed
      attachRun(runId, run => { if (followed === runId) controller.observeRun(run); });
    },
  };
  const controller = createHandsfree({
    startCapture, warm: nodeWarm((path, options) => api.rawClient()(path, options)), createDetector: () => createVoiceActivityDetector(),
    makeTurns: deliver => createTurnRunner({ client: (path, options) => api.rawClient()(path, options), deliver }),
    output: options => currentOutput(options), port: voicePort, sink, request, readQuestion, language: () => speechLanguage.current() || null,
  });
  // Leaving the chat (switch, new chat, sign-out) forgets the followed run: a wait ends (resume in the app) before the stop.
  const stopFollowing = notice => { followed = null; controller.forgetRun(); controller.stop(notice); };
  api.onUserReset(() => stopFollowing('Hands-free stopped.'));
  return {
    stop: notice => stopFollowing(notice),
    /** Binds the composer toggle, the panel and Stop. Starting needs a sign-in, an idle chat and a text chat. */
    bind({ openLogin, busy, note }) {
      return bindHandsfreeUi({
        controller,
        start: async () => {
          if (!api.connected()) { openLogin(); return; }
          if (busy()) return;
          if (!historyStore.claim('text', !messages().length)) { note('This is an image chat. Load a text model to use hands-free here.'); return; }
          // Fresh preference for this session: the profile may have changed on another device since the page loaded.
          await speechLanguage.load().catch(() => {});
          await controller.start();
        },
      });
    },
  };
}
