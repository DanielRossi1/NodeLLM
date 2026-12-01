// The actual JS renderer and Kotlin completion preflight consume these same regression cases.
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {parse as chart} from '../web/message-chart.js';
import {parse as diagram} from '../web/message-diagram.js';
const cases=JSON.parse(readFileSync(new URL('../test-fixtures/visual-contract.json',import.meta.url),'utf8'));
for(const test of cases){
 let valid=true;try{(test.kind==='chart'?chart:diagram)(test.source??JSON.stringify(test.spec));}catch{valid=false;}
 assert.equal(valid,test.valid,test.name);
}
console.log(`Visual contract passed: ${cases.length} shared chart/diagram cases, literal units, alignment, numeric bounds and edge references`);
