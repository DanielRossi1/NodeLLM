// Classic script loaded before deferred modules: retain the first native port even
// when Android finishes the document before the module graph has been evaluated.
(() => {
  if (globalThis.location?.origin !== 'https://nodellm.local') return;
  let port = null;
  let consumer = null;
  globalThis.addEventListener('message', event => {
    if (event.source != null && event.source !== globalThis) return;
    if (event.data !== 'nodellm:port' || event.ports?.length !== 1 || port) return;
    port = event.ports[0];
    consumer?.(port);
  });
  Object.defineProperty(globalThis, '__nodellmPortInbox', {
    value: Object.freeze({ listen(handler) { consumer = handler; if (port) handler(port); } }),
  });
})();
