import assert from 'node:assert/strict';
import {resolve} from 'node:path';
import {pathToFileURL} from 'node:url';
const target = process.argv[2] || new URL('../web/attachment-upload.js', import.meta.url).pathname;
const {upload} = await import(pathToFileURL(resolve(target)));
const bytes = new Uint8Array(17).fill(65);
const file = {name:'owned.txt', size:bytes.length, arrayBuffer:async()=>bytes.buffer};
const failures = [];
async function check(name, action) {
  try { await action(); console.log(`PASS ${name}`); }
  catch (error) { failures.push({name, error:error.message}); console.log(`FAIL ${name}: ${error.message}`); }
}
function fixture(mode, boundary, chunkBytes = 8) {
  globalThis.location = {origin:mode==='native'?'https://nodellm.local':'https://lan.fixture'};
  let active = true, puts = 0;
  const calls = [];
  const client = async (path, options = {}) => {
    const method = options.method || 'GET'; calls.push({path,method});
    if (path === '/api/attachments' && method === 'GET') return {limits:{fileBytes:1024}};
    if (path === '/api/attachments') {
      if (boundary === 'created') active = false;
      return {id:'owned-fixture', chunkBytes};
    }
    if (method === 'DELETE') return {};
    if (method === 'PUT') {
      puts++;
      if (boundary === 'invalid' && puts > 1) throw Error('Unexpected repeated write');
      const length = mode==='native'?Buffer.from(JSON.parse(options.body).base64,'base64').length:options.body.length;
      if (boundary === 'last-chunk' && Number(path.split('/').at(-1)) + length === bytes.length) active = false;
      return {};
    }
    if (path.endsWith('/complete')) {
      if (boundary === 'complete') active = false;
      if (boundary === 'poll-delay') {
        setTimeout(()=>{active=false;},10);
        return {id:'owned-fixture', state:'PREPARING'};
      }
      return {id:'owned-fixture', state:'READY', usable:true};
    }
    return {id:'owned-fixture', state:'READY', usable:true};
  };
  return {calls, client, active:()=>active};
}
for (const mode of ['native','lan']) {
  for (const boundary of ['created','last-chunk','poll-delay','complete']) {
    await check(`${mode} cancellation at ${boundary}`, async () => {
      const state = fixture(mode,boundary);
      await assert.rejects(()=>upload(state.client,file,()=>{},state.active),/cancelled/i);
      assert.equal(state.calls.filter(call=>call.method==='DELETE').length,1,'Clean own upload exactly once');
      const commits = state.calls.filter(call=>call.path.endsWith('/complete'));
      assert.equal(commits.length,['complete','poll-delay'].includes(boundary)?1:0,'No preparation commit after cancellation');
      if (boundary === 'poll-delay') assert.equal(state.calls.filter(call=>call.method==='GET'&&call.path.endsWith('owned-fixture')).length,0,'No stale polling after cancelled delay');
      assert.ok(state.calls.every(call=>call.path==='/api/attachments'||call.path.startsWith('/api/attachments/owned-fixture')),'Only own upload touched');
    });
  }
  await check(`${mode} success`, async () => {
    const state = fixture(mode,'success');
    assert.equal((await upload(state.client,file)).state,'READY');
    assert.equal(state.calls.filter(call=>call.path.endsWith('/complete')).length,1);
    assert.equal(state.calls.filter(call=>call.method==='DELETE').length,0);
  });
}
for (const chunkBytes of [0,-1,1.5,NaN]) await check(`LAN rejects chunk size ${chunkBytes}`,async()=>{
  const state = fixture('lan','invalid',chunkBytes);
  await assert.rejects(()=>upload(state.client,file,()=>{},state.active),/chunk/i);
  assert.equal(state.calls.filter(call=>call.method==='PUT').length,0);
  assert.equal(state.calls.filter(call=>call.method==='DELETE').length,1);
});
if (failures.length) { console.log(JSON.stringify({passed:false,failures},null,2)); process.exitCode=1; }
else console.log(JSON.stringify({passed:true,checks:14,scope:'Private JS lifecycle fixture; no server, build or device'}));
