import * as native from './native.js';
import * as saved from './remembered-access.js';

let token = '';
let nativeConnected = false, epoch=0, persistent=false, warning='';
// Advances whenever the signed-in credential ends or changes. A client captured earlier refuses to send or to hand back data.
let sessionId = 0;
const resets = new Set();
const browser=()=>!native.available() && globalThis.location?.origin?.startsWith('https://');
export const remembered=()=>persistent;
export const storageWarning=()=>warning;
export const hasSavedAccess=()=>!!browser() && !!saved.read();
export class RequestError extends Error {
  constructor(message,status,code,retryAfter=null,details={}){super(message);this.name='RequestError';this.status=status;this.code=code;this.retryAfter=retryAfter;this.details=details;}
}
/** Modules holding per-user memory register a reset here. A reset drops memory only: it must not send requests or start timers.
 * Returns the unregister function. */
export function onUserReset(reset) { resets.add(reset); return () => resets.delete(reset); }
/** Runs every registered reset and invalidates clients captured before it. Called on sign-out, key change, a revoked key and access changed in another tab. */
export function resetUserState(reason) {
  sessionId++;
  for (const reset of [...resets]) {
    try { reset(reason); } catch (error) { globalThis.console?.error?.('User state reset failed', error); }
  }
  globalThis.dispatchEvent?.(new CustomEvent('nodellm:user-reset', { detail: { reason } }));
}
function endSession(reason, {forget}) {
  const had = token.length > 0 || nativeConnected;
  epoch++;token='';nativeConnected=false;persistent=false;warning='';
  if (had) resetUserState(reason);
  return !forget || !browser() || saved.clear();
}
export function disconnect({forget=true}={}) { return endSession('sign-out', {forget}); }
export function savedAccessChanged(event) {
  if(!browser() || !persistent || (event.key!==saved.key && event.key!==null) || saved.read()===token)return false;
  endSession('access-changed', {forget:false});return true;
}
export function connected() { return nativeConnected || token.length > 0; }
const ended = () => Object.assign(new Error('The session ended. Sign in again.'), { code: 'SESSION_ENDED' });
/** A client bound to the credential in force now. After sign-out, key change or revocation it refuses: no request leaves and no reply is returned. */
export function sessionClient() {
  const secret = token, owner = sessionId, current = () => owner === sessionId;
  return async (path, options) => {
    if (!current()) throw ended();
    try {
      const reply = await request(path, options, secret);
      if (!current()) throw ended();
      return reply;
    } catch (error) {
      // A 401 for the credential in use means the key was revoked or expired: the browser forgets it and every module drops its memory.
      if (error?.status === 401 && current() && !native.available()) endSession('revoked', {forget:true});
      throw error;
    }
  };
}
/** Raw authenticated request for bodies and streams that the JSON client cannot carry (multipart upload, SSE). Same guard as sessionClient. */
export function rawClient() {
  const secret = token, owner = sessionId, current = () => owner === sessionId;
  return async (path, options = {}) => {
    if (!current()) throw ended();
    if (native.available()) throw Object.assign(new Error('Hands-free needs the browser connection of this node.'), { code: 'STREAMING_REQUIRED', status: 400 });
    const response = await fetch(path, { ...options, cache: 'no-store', headers: { ...(secret ? { Authorization: `Bearer ${secret}` } : {}), ...options.headers } });
    if (!current()) throw ended();
    return response;
  };
}
/** A reply body that is not JSON (a bridge or proxy error page) becomes a message, never a SyntaxError. */
function parseBody(text, status) {
  try { return JSON.parse(text); } catch { return { message: text.trim().slice(0, 200) || `HTTP error ${status}` }; }
}
/** Browser deadline per path. Hub calls wait on Hugging Face (connect 10 s + read 20 s per round trip) and the estimate on a GGUF header (30 s); the GPU self-test only answers 202 and keeps the default. */
export function deadlineFor(path) {
  if (path.startsWith('/api/history/')) return 120000;
  if (path === '/api/admin/models/estimate' || path === '/api/admin/models/variants') return 45000;
  if (path === '/api/admin/models/search') return 35000;
  return 10000;
}
export async function request(path, options = {}, secret = token) {
  const controller = new AbortController();
  // RAM estimates read a GGUF header (up to 30 s on the node) and must report that timeout before the browser gives up.
  const deadline=deadlineFor(path);
  const timeout = setTimeout(() => controller.abort(), deadline);
  try {
    if (native.available()) {
      const reply = await native.request(options.method || 'GET', path, options.body || '', Math.max(deadline + 5000, 15000));
      const data = parseBody(reply.body, reply.status);
      if (reply.status >= 400) throw new RequestError(data.message || `HTTP error ${reply.status}`,reply.status,data.code,null,data);
      return data;
    }
    const response = await fetch(path, {
      ...options, cache: 'no-store', signal: controller.signal,
      headers: { 'Content-Type': 'application/json',
        ...(secret ? { Authorization: `Bearer ${secret}` } : {}), ...options.headers },
    });
    const data = await response.json().catch(() => ({ message: `HTTP error ${response.status}` }));
    if (!response.ok) throw new RequestError(data.message || `HTTP error ${response.status}`,response.status,data.code,response.headers.get('Retry-After'),data);
    return data;
  } catch (error) {
    if (error.name === 'AbortError') throw new Error(`The node did not respond within ${deadline/1000} seconds.`);
    throw error;
  } finally { clearTimeout(timeout); }
}
export async function connect(secret,{remember=false}={}) {
  const captured=++epoch;
  const session=await request('/api/session',{},secret);
  if(captured!==epoch)throw Object.assign(new Error('Sign-in was superseded. Try again.'),{code:'SIGN_IN_SUPERSEDED'});
  // A different credential (another user, or the same browser after sign-out) starts with no memory of the previous one.
  // The new credential is installed first, so reset handlers and the clients they create see the new user; the reset runs once.
  const switching=secret!==token;
  token=secret;nativeConnected=session.nativeMasterAccess===true && native.available();persistent=false;warning='';
  if(switching)resetUserState('switch');
  if(browser()) {
    if(remember){persistent=saved.save(secret);if(!persistent)warning='save';}
    else if(!saved.clear())warning='clear';
  }
  return session;
}
export async function restoreSavedAccess() {
  if(!browser())return null;
  const secret=saved.read();if(!secret)return null;
  const captured=epoch+1;
  try { return await connect(secret,{remember:true}); }
  catch(error) {
    if(error.status===401 && captured===epoch && saved.read()===secret)saved.clear();
    throw error;
  }
}
