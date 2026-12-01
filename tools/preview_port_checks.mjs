// The new opaque HTML iframe must never win the initial native-channel handshake.
import assert from 'node:assert/strict';
import vm from 'node:vm';
import {readFile} from 'node:fs/promises';
const bootstrap=await readFile(new URL('../web/native-bootstrap.js',import.meta.url),'utf8');
for(const mode of ['bootstrap','fallback']) {
  const listeners=[];
  const context=vm.createContext({location:{origin:'https://nodellm.local'},setTimeout,clearTimeout,Event,
    addEventListener:(name,listener)=>{if(name==='message')listeners.push(listener);}});
  if(mode==='bootstrap')vm.runInContext(bootstrap,context);
  const source=(await readFile(new URL('../web/native.js',import.meta.url),'utf8')).replaceAll('export ','');
  vm.runInContext(source,context);
  const hostile={postMessage(){throw Error('Iframe port accepted');}};
  listeners.forEach(listener=>listener({source:{child:true},data:'nodellm:port',ports:[hostile]}));
  const sent=[],trusted={postMessage:data=>sent.push(JSON.parse(data))};
  context.portFixture=trusted;
  vm.runInContext(`globalThis.addEventListener;`,context);
  listeners.forEach(listener=>listener({source:null,data:'nodellm:port',ports:[trusted]}));
  const response=vm.runInContext("request('GET','/api/session')",context);
  await new Promise(resolve=>setImmediate(resolve));
  assert.equal(sent.length,1);assert.equal(sent[0].path,'/api/session');
  trusted.onmessage({data:JSON.stringify({id:1,status:200,body:'{}'})});
  assert.equal((await response).status,200);
}
console.log('Preview native-port checks passed: child-window handshake rejected before bootstrap/fallback, genuine native port accepted');
