import * as native from './native.js';
import * as saved from './remembered-access.js';

let token = '';
let nativeConnected = false, epoch=0, persistent=false, warning='';
const browser=()=>!native.available() && globalThis.location?.origin?.startsWith('https://');
export const remembered=()=>persistent;
export const storageWarning=()=>warning;
export const hasSavedAccess=()=>!!browser() && !!saved.read();
export class RequestError extends Error {
  constructor(message,status,code,retryAfter=null,details={}){super(message);this.name='RequestError';this.status=status;this.code=code;this.retryAfter=retryAfter;this.details=details;}
}
export function disconnect({forget=true}={}) {
  epoch++;token='';nativeConnected=false;persistent=false;warning='';
  return !forget || !browser() || saved.clear();
}
export function savedAccessChanged(event) {
  if(!browser() || !persistent || (event.key!==saved.key && event.key!==null) || saved.read()===token)return false;
  disconnect({forget:false});return true;
}
export function connected() { return nativeConnected || token.length > 0; }
export function sessionClient() { const secret = token; return (path, options) => request(path, options, secret); }
/** A reply body that is not JSON (a bridge or proxy error page) becomes a message, never a SyntaxError. */
function parseBody(text, status) {
  try { return JSON.parse(text); } catch { return { message: text.trim().slice(0, 200) || `HTTP error ${status}` }; }
}
export async function request(path, options = {}, secret = token) {
  const controller = new AbortController();
  const historyTransfer=path.startsWith('/api/history/');
  // RAM estimates read a GGUF header (up to 30 s on the node) and must report that timeout before the browser gives up.
  const deadline=historyTransfer?120000:path==='/api/admin/models/estimate'?45000:10000;
  const timeout = setTimeout(() => controller.abort(), deadline);
  try {
    if (native.available()) {
      const reply = await native.request(options.method || 'GET', path, options.body || '', historyTransfer||path === '/api/admin/models/estimate' ? 120000 : 15000);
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
  token=secret;nativeConnected=session.nativeMasterAccess===true && native.available();persistent=false;warning='';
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
