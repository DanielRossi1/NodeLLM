// Browser-client access only. The calling API module excludes the native master origin.
export const key='nodellm-client-access-v1';
const valid=secret=>typeof secret==='string' && secret.length>=70 && secret.length<=100 && !/[\s\x00-\x1f\x7f]/.test(secret);
export function clear() {
  try { localStorage.removeItem(key);return localStorage.getItem(key)===null; }
  catch { return false; }
}
export function read() {
  try {
    const raw=localStorage.getItem(key);if(raw===null)return '';
    if(raw.length>256){clear();return '';}
    const record=JSON.parse(raw);
    if(!record || record.version!==1 || Object.keys(record).sort().join(',')!=='secret,version' || !valid(record.secret)){clear();return '';}
    return record.secret;
  }catch{clear();return '';}
}
export function save(secret) {
  if(!valid(secret)){clear();return false;}
  try {
    localStorage.setItem(key,JSON.stringify({version:1,secret}));
    return read()===secret;
  }catch{clear();return false;}
}
