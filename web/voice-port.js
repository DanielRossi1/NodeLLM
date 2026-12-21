// App transport for hands-free: the WebMessagePort the app posts after loading the local page, under 'nodellm:voice-port'.
// Same origin rule and handshake as the speech port (speech-output.js): only https://nodellm.local, only one port.
// Messages are JSON strings: page to app {type:'handsfree.start', language, request} and {type:'handsfree.stop'};
// app to page {type:'handsfree.state', state, level?, message?} and {type:'voice.event', event, data}.

const ORIGIN = 'https://nodellm.local';
export const VOICE_PORT_HANDSHAKE = 'nodellm:voice-port';

export function createVoicePort() {
  let port = null;
  const listeners = new Set();
  return {
    attach(incoming) {
      port?.close?.();
      port = incoming;
      port.onmessage = event => {
        let message;
        try { message = typeof event.data === 'string' ? JSON.parse(event.data) : event.data; } catch { return; }
        if (message && typeof message === 'object') for (const listener of listeners) listener(message);
      };
    },
    available: () => port !== null,
    send(message) { if (port) port.postMessage(JSON.stringify(message)); return port !== null; },
    subscribe(listener) { listeners.add(listener); return () => listeners.delete(listener); },
  };
}

export const voicePort = createVoicePort();

globalThis.addEventListener?.('message', event => {
  if (event.source != null && event.source !== globalThis) return;
  if (globalThis.location?.origin !== ORIGIN || event.data !== VOICE_PORT_HANDSHAKE || event.ports?.length !== 1) return;
  voicePort.attach(event.ports[0]);
});
