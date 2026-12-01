import assert from 'node:assert/strict';
const secret='12345678-1234-1234-1234-123456789abc.'+'a'.repeat(43),other=secret.slice(0,-1)+'b';
const values=new Map();let blocked=false,unavailable=false,authStatus=200,resolveAuth,waiting=false;
const local={getItem:key=>{if(blocked)throw Error('blocked');return values.get(key)??null;},setItem:(key,value)=>{if(blocked)throw Error('quota');values.set(key,value);},removeItem:key=>{if(blocked)throw Error('blocked');values.delete(key);}};
globalThis.location={origin:'https://nodellm.local'};
Object.defineProperty(globalThis,'localStorage',{configurable:true,get(){throw Error('Native master must not access browser credentials');}});
const port={postMessage(raw){const request=JSON.parse(raw);queueMicrotask(()=>port.onmessage({data:JSON.stringify({kind:'reply',id:request.id,status:200,body:JSON.stringify({role:'MASTER',nativeMasterAccess:true})})}));}};
globalThis.__nodellmPortInbox={listen:fn=>fn(port)};
const api=await import('../web/api.js');
await api.connect('',{remember:true});assert.ok(api.connected());assert.equal(api.remembered(),false);assert.equal(api.hasSavedAccess(),false);assert.equal(await api.restoreSavedAccess(),null);assert.equal(api.disconnect(),true);
Object.defineProperty(globalThis,'localStorage',{configurable:true,value:local});globalThis.location={origin:'https://client.test:8080'};
const store=await import('../web/remembered-access.js');
globalThis.fetch=async(path,options)=>{
 assert.equal(path,'/api/session');assert.ok(options.headers.Authorization.startsWith('Bearer '));
 if(waiting)return new Promise(resolve=>{resolveAuth=resolve;});
 if(unavailable)throw Error('offline');
 return new Response(JSON.stringify(authStatus===200?{userId:'client',role:'USER'}:{code:'KEY_REVOKED',message:'Revoked'}),{status:authStatus});
};
await api.connect(secret);assert.ok(api.connected());assert.equal(values.has(store.key),false);
await api.connect(secret,{remember:true});assert.ok(api.remembered());assert.equal(store.read(),secret);
const reload=await import('../web/api.js?reload');assert.equal(reload.connected(),false);await reload.restoreSavedAccess();assert.ok(reload.connected()&&reload.remembered());
reload.disconnect();assert.equal(store.read(),'');assert.equal(reload.connected(),false);assert.equal(await reload.restoreSavedAccess(),null);
await api.connect(secret,{remember:true});unavailable=true;const offline=await import('../web/api.js?offline');await assert.rejects(offline.restoreSavedAccess(),/offline/);assert.equal(store.read(),secret);assert.equal(offline.connected(),false);unavailable=false;
authStatus=401;await assert.rejects(offline.restoreSavedAccess(),error=>error.status===401);assert.equal(store.read(),'');authStatus=200;
await api.connect(secret,{remember:true});await api.connect(other);assert.equal(store.read(),'');assert.equal(api.remembered(),false);
blocked=true;await api.connect(secret,{remember:true});assert.ok(api.connected());assert.equal(api.remembered(),false);assert.equal(api.storageWarning(),'save');assert.equal(api.disconnect(),false);blocked=false;
for(const raw of ['null','[]','{bad','x'.repeat(300),JSON.stringify({version:2,secret}),JSON.stringify({version:1,secret,role:'MASTER'}),JSON.stringify({version:1,secret:'short'})]){values.set(store.key,raw);assert.equal(store.read(),'');assert.equal(values.has(store.key),false);}
assert.equal(store.save(secret),true);assert.equal(store.save('short'),false);assert.equal(store.read(),'');
// A slow restore cannot replace a manual login or resurrect a signed-out session.
store.save(secret);waiting=true;const stale=api.restoreSavedAccess();waiting=false;await api.connect(other,{remember:true});resolveAuth(new Response('{"userId":"old"}'));await assert.rejects(stale,error=>error.code==='SIGN_IN_SUPERSEDED');assert.equal(store.read(),other);
waiting=true;const signedOut=api.restoreSavedAccess();api.disconnect();waiting=false;resolveAuth(new Response('{"userId":"old"}'));await assert.rejects(signedOut,error=>error.code==='SIGN_IN_SUPERSEDED');assert.equal(api.connected(),false);assert.equal(store.read(),'');
// A stale 401 must not erase another login; a storage event never copies another tab's identity.
store.save(secret);waiting=true;const revoked=api.restoreSavedAccess();waiting=false;await api.connect(other,{remember:true});resolveAuth(new Response('{"message":"Revoked"}',{status:401}));await assert.rejects(revoked,error=>error.status===401);assert.equal(store.read(),other);
store.save(secret);assert.equal(api.savedAccessChanged({key:'unrelated'}),false);assert.equal(api.savedAccessChanged({key:store.key}),true);assert.equal(api.connected(),false);assert.equal(store.read(),secret);
await api.connect(secret,{remember:true});store.clear();assert.equal(api.savedAccessChanged({key:null}),true);assert.equal(api.connected(),false);
globalThis.location={origin:'http://client.test'};store.save(secret);assert.equal(api.hasSavedAccess(),false);assert.equal(await api.restoreSavedAccess(),null);assert.equal(api.disconnect(),true);assert.equal(store.read(),secret);store.clear();
console.log('Remembered access checks passed: explicit opt-in, reload/restore/logout, offline retention, invalid/401 cleanup, blocked storage, native isolation and stale identity guards');
