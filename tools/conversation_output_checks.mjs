import fs from 'node:fs';
import vm from 'node:vm';
import assert from 'node:assert/strict';
const root=new URL('../web/',import.meta.url),cache=new Map(),context=vm.createContext({TextEncoder});
const stubs={
 './admission.js':'export async function resume(){return true}',
 './tool-history.js':'export function append(){} export function status(){return "Working"}',
 './message-markdown.js':'export function render(){}',
 './chat-recovery.js':'export function finish(){}',
 './chat-checkpoint.js':'export function checkpoint(){return {mark(){},async dispose(){}}}'
};
async function load(name){
 if(cache.has(name))return cache.get(name);
 const source=stubs[name]??fs.readFileSync(new URL(name,root),'utf8');
 const mod=new vm.SourceTextModule(source,{context,identifier:name});cache.set(name,mod);
 await mod.link(load);await mod.evaluate();return mod;
}
const {follow}=(await load('./chat-follow.js')).namespace;
const prefix='Measured result: 37 items.',partial='Preparing export',final=prefix+'\n\nExport ready.';
const cases=[
 [{state:'GENERATING',activeJob:'own',output:prefix,live:partial},true,prefix+'\n\n'+partial],
 [{state:'GENERATING',activeJob:'own',output:'',live:partial},true,partial],
 [{state:'WAITING_USER',output:prefix,live:'stale'},true,prefix],
 [{state:'COMPLETED',output:final,live:'stale'},true,final],
 [{state:'CANCELLED',output:prefix,live:'stale'},true,prefix],
 [{state:'RUNNING',output:'Ordinary partial',live:'ignored'},false,'Ordinary partial']
];
const privateText='Private reasoning';
cases.push(
 [{state:'GENERATING',activeJob:'own',output:prefix,live:'<think>'+privateText},true,prefix,false,privateText],
 [{state:'GENERATING',activeJob:'own',output:prefix,live:'<think>'+privateText+'</think>Final partial'},true,prefix+'\n\nFinal partial',false,privateText],
 [{state:'GENERATING',activeJob:'own',output:prefix,live:privateText+'</think>Final partial'},true,prefix+'\n\nFinal partial',true,privateText],
 [{state:'GENERATING',activeJob:'own',output:prefix,live:privateText},true,prefix,true,privateText],
 [{state:'GENERATING',activeJob:'own',output:prefix,live:privateText},true,prefix,null,privateText],
 [{state:'CANCELLED',output:prefix,live:'<think>'+privateText},true,prefix,false,null]
);
for(const [frame,toolRun,expected,flag=false,expectedReasoning=null] of cases){
 const answer=flag===null?{}:{toolReasoningPrefilled:flag},seen=[];
 const terminal={state:'COMPLETED',output:final};
 await follow({async follow(update){update(frame);seen.push({text:answer.text,reasoning:answer.reasoning});update(terminal);return terminal}},answer,
  {messages:[],toolRun,active:()=>true,persist:async()=>{},paint(){}});
 assert.equal(seen[0].text,expected);assert.equal(answer.text,final);
 if(expectedReasoning){assert.ok(seen[0].reasoning.includes(expectedReasoning));assert.ok(!seen[0].text.includes(privateText));}
}
const report={passed:true,actualFollowCases:cases.length,syntheticHostOnly:true,phoneActions:0};
console.log(JSON.stringify(report));
