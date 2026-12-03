import assert from 'node:assert/strict';
import {render} from '../web/model-runtime.js';
class Node{children=[];dataset={};append(...items){this.children.push(...items)}}
globalThis.document={createElement:()=>new Node()};
const root=new Node(),data={engineMemory:{kvBufferBytes:100,weightsBufferBytes:200,computeBufferBytes:50,cacheInitialized:true,contextSize:512,kvCache:'Q8_0'},appPssBytes:1000,ramAvailableBytes:2000};
render(root,data);const details=root.children[0],summary=details.children[0];details.open=true;
render(root,{...data,appPssBytes:2000,ramAvailableBytes:3000});
assert.equal(root.children[0],details);assert.equal(details.children[0],summary,'Polling must preserve the focused summary');assert(details.open);
assert.equal(root.children.length,1);assert.equal(details.children[1].children.length,10,'Refresh must not duplicate rows');
// the weight load mode is shown from the library payload (RESIDENT, EXPERT_MAP with its numbers, or not reported).
const mode=new Node();render(mode,{...data,active:'m1',weightLoad:{loadMode:'EXPERT_MAP',budgetBytes:2*2**30,residentBytes:302*2**20,mappedExpertBytes:3760*2**20}});
assert.equal(mode.children[0].children[1].children[7].children[1].textContent,'expert map, budget 2048.0 MiB, resident 302.0 MiB, experts mapped 3760.0 MiB');
// Parallel lanes (docs/continuous-batching.md): off with its reason, or lanes, size and aggregate tokens/s.
const lanes=new Node();render(lanes,{...data,engineMemory:{...data.engineMemory,parallelClients:3,parallelSlotContext:4096,parallelBusyLanes:2,parallelSteps:40,parallelTokensPerSecond:25.94}});
assert.equal(lanes.children[0].children[1].children[8].children[1].textContent,"3 client lanes of 4096 tokens + the phone's lane, 2 busy, 25.9 tokens/s over the last steps (all lanes)");
const off=new Node();render(off,{...data,engineMemory:{...data.engineMemory,parallelReason:'Not enough free RAM for parallel lanes; requests run one at a time.'}});
assert.equal(off.children[0].children[1].children[8].children[1].textContent,'Not enough free RAM for parallel lanes; requests run one at a time.');
assert.equal(root.children[0].children[1].children[8].children[1].textContent,'Off: one request at a time');
// Regression (23 November, phone): the held row uses the active model's credit from the library payload.
const loaded=new Node();render(loaded,{...data,active:'m1',memory:{m1:{ownCreditBytes:3*2**20}}});
const heldRow=loaded.children[0].children[1].children.at(-1);assert.equal(heldRow.children[1].textContent,'3.0 MiB');
const idle=new Node();render(idle,{...data,active:null,memory:{}});assert.equal(idle.children[0].children[1].children.at(-1).children[1].textContent,'No model loaded');
console.log('Engine memory checks passed: live values without replacing focus, expansion or rows');
