import fs from 'node:fs';
import assert from 'node:assert/strict';
import {decode} from '../web/visual-json.js';
import {parse as chart} from '../web/message-chart.js';
import {parse as diagram} from '../web/message-diagram.js';
const tests=JSON.parse(fs.readFileSync('test-fixtures/visual-json-syntax.json','utf8'));
for(const test of tests){
 if(test.accepted){
  const decoded=decode(test.source);
  assert.deepEqual(decoded.value,test.value,test.id);assert.equal(decoded.recovered,test.recovered,test.id);
  if(test.kind)(test.kind==='chart'?chart:diagram)(test.source);
 }else{
  assert.throws(()=>decode(test.source),test.id);
  if(test.kind)assert.throws(()=>(test.kind==='chart'?chart:diagram)(test.source),test.id);
 }
}
console.log(`Visual JSON syntax passed: ${tests.length} shared fixtures; strict lexical parity, UTF-8/depth/repair caps, literal data`);
