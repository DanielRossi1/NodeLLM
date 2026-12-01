import assert from 'node:assert/strict';
const {upload}=await import('../web/attachment-upload.js');
globalThis.location={origin:'https://nodellm.local'};
let total=0,deleted=0,active=true,reads=0;
const data=new Uint8Array(110000).fill(65);
const file={name:'file.txt',size:data.length,arrayBuffer:async()=>{reads++;return data.buffer;}};
const client=async(path,options)=>{
  if(path==='/api/attachments' && !options)return {limits:{fileBytes:160000}};
  if(path==='/api/attachments')return {id:'fixture',chunkBytes:1048576};
  if(options.method==='DELETE'){deleted++;return {};}
  if(options.method==='PUT'){
    assert.ok(Buffer.byteLength(options.body)<=65536,'Base64 plus JSON must fit the real native limit');
    const bytes=Buffer.from(JSON.parse(options.body).base64,'base64');
    assert.equal(Number(path.split('/').at(-1)),total);total+=bytes.length;return {};
  }
  if(path.endsWith('/complete'))return {id:'fixture',state:'READY',usable:true};
  throw Error(path);
};
assert.equal((await upload(client,file)).state,'READY');assert.equal(total,data.length);assert.equal(reads,1);
await assert.rejects(()=>upload(client,{...file,size:200000}),/16|MiB/);assert.equal(reads,1,'Oversized file must be rejected before allocating bytes');
const cancelClient=async(path,options)=>{const result=await client(path,options);if(path.endsWith('/complete'))active=false;return result;};
total=0;await assert.rejects(()=>upload(cancelClient,file,()=>{},()=>active),/cancelled/);assert.equal(deleted,1,'Cancellation after completion must remove its file');
console.log('Attachment upload checks passed: native base64 boundary, offsets, preallocation limit, cancellation cleanup');
